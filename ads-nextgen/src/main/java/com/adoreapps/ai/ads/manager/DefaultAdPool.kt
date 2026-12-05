package com.adoreapps.ai.ads.manager

import com.adoreapps.ai.ads.core.MobileAdsInitializer

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.adoreapps.ai.ads.AdoreAds
import com.adoreapps.ai.ads.billing.PurchaseManager
import com.adoreapps.ai.ads.consent.ConsentManager
import com.adoreapps.ai.ads.core.NetworkUtils
import com.adoreapps.ai.ads.event.AdType
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents
import com.adoreapps.ai.ads.settings.AdConstants
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAd
import java.lang.ref.WeakReference

/**
 * Global house-ad fallback pool (Next-Gen). Preloads up to
 * [AdConstants.POOL_MAX_CACHE_SIZE] default-ad-unit ads per format at startup.
 * When a placement's own waterfall is exhausted, managers can pull a shared
 * default ad from here. Auto-replenishes with exponential retry backoff.
 *
 * Default ad unit IDs + enable toggles come from [AdoreAdsConfig]
 * (`defaultNativeAdId` / `enableDefaultNativePool`, etc.). The legacy
 * banner sub-pool is intentionally omitted — next-gen banners are AdView
 * instances and the per-placement banner waterfall already covers fallback.
 */
object DefaultAdPool {

    @JvmStatic
    fun getInstance(): DefaultAdPool = this

    private const val TAG = "AdoreAds-NG-Pool"

    private val cachedNative = ArrayList<Holder<NativeAd>>()
    private val cachedInterstitial = ArrayList<Holder<InterstitialAd>>()
    private val cachedReward = ArrayList<Holder<RewardedAd>>()

    @Volatile private var nativeLoading = false
    @Volatile private var interstitialLoading = false
    @Volatile private var rewardLoading = false
    private var nativeRetry = 0
    private var interstitialRetry = 0
    private var rewardRetry = 0

    private var activityRef: WeakReference<Activity>? = null
    private val retryHandler = Handler(Looper.getMainLooper())

    private class Holder<T>(val ad: T, val loadedAtMs: Long = System.currentTimeMillis())

    // ---------------- INIT ----------------

    @JvmStatic
    fun init(activity: Activity) {
        if (PurchaseManager.getInstance().isPurchased) {
            Log.d("AdsDebug", "[pool] DefaultAdPool.init skipped — premium")
            return
        }
        activityRef = WeakReference(activity)
        val cfg = AdoreAds.getInstance().getConfig() ?: run {
            Log.w("AdsDebug", "[pool] DefaultAdPool.init aborted — config null"); return
        }
        Log.d("AdsDebug", "[pool] DefaultAdPool.init enable native=${cfg.isEnableDefaultNativePool} " +
            "inter=${cfg.isEnableDefaultInterstitialPool} reward=${cfg.isEnableDefaultRewardPool}")
        if (cfg.isEnableDefaultNativePool && !cfg.defaultNativeAdId.isNullOrEmpty()) preloadNative(activity)
        if (cfg.isEnableDefaultInterstitialPool && !cfg.defaultInterstitialAdId.isNullOrEmpty()) preloadInterstitial(activity)
        if (cfg.isEnableDefaultRewardPool && !cfg.defaultRewardAdId.isNullOrEmpty()) preloadReward(activity)
    }

    // ---------------- GATES ----------------

    private fun canServe(activity: Activity?): Boolean {
        if (activity == null || activity.isFinishing || activity.isDestroyed) return false
        if (PurchaseManager.getInstance().isPurchased) return false
        if (!ConsentManager.getInstance(activity).canRequestAds()) return false
        return true
    }

    private fun canLoad(activity: Activity?): Boolean =
        canServe(activity) && activity != null && NetworkUtils.isNetworkAvailable(activity)

    private fun expired(loadedAtMs: Long): Boolean =
        loadedAtMs == 0L || System.currentTimeMillis() - loadedAtMs > AdConstants.AD_EXPIRY_MS

    private fun <T> cleanExpired(list: MutableList<Holder<T>>) {
        val it = list.iterator()
        while (it.hasNext()) if (expired(it.next().loadedAtMs)) it.remove()
    }

    private fun retryDelay(retry: Int): Long =
        AdConstants.POOL_RETRY_BASE_DELAY_MS * (1L shl minOf(retry, AdConstants.POOL_MAX_RETRY_ATTEMPTS - 1))

    private fun scheduleRetry(retry: Int, action: () -> Unit) {
        if (retry >= AdConstants.POOL_MAX_RETRY_ATTEMPTS) {
            Log.w(TAG, "Max pool retries reached; giving up")
            return
        }
        retryHandler.postDelayed(action, retryDelay(retry))
    }

    private fun activity(): Activity? = activityRef?.get()

    // ---------------- REPORTING ----------------
    // Pool loads are logged under their own placement key, so the pool's requests and fills show up
    // next to the placements it backs. Before, they were logged nowhere: AdMob showed ~39k requests
    // on PicsBuddy's default native unit in five days while the per-placement data showed ~5.6k.

    /** Placement key the pool's own loads are logged under. */
    const val POOL_PLACEMENT = "default_pool"

    private fun logPoolRequest(activity: Activity, adId: String, type: AdType) = runCatching {
        FirebaseAnalyticsEvents.getInstance().logRequest(activity.applicationContext, POOL_PLACEMENT, adId, type)
    }

    private fun logPoolLoaded(activity: Activity, adId: String, type: AdType, startMs: Long) = runCatching {
        FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
            activity.applicationContext, POOL_PLACEMENT, adId, type, System.currentTimeMillis() - startMs,
        )
    }

    private fun logPoolFailed(activity: Activity, adId: String, type: AdType, error: LoadAdError, startMs: Long) = runCatching {
        FirebaseAnalyticsEvents.getInstance().logLoadFailed(
            activity.applicationContext, POOL_PLACEMENT, adId, type,
            -1, "${error.code.name}: ${error.message ?: "load failed"}",
            System.currentTimeMillis() - startMs,
        )
    }

    private fun resolveId(realId: String?, testId: String): String {
        val cfg = AdoreAds.getInstance().getConfig()
        return if (cfg != null && cfg.isUseTestAdIds) testId else (realId ?: "")
    }

    // ---------------- NATIVE ----------------

    @JvmStatic
    @Synchronized
    fun preloadNative(activity: Activity) {
        if (nativeLoading) { Log.d("AdsDebug", "[pool-native] skip — already loading"); return }
        cleanExpired(cachedNative)
        if (cachedNative.size >= AdConstants.POOL_MAX_CACHE_SIZE) {
            Log.d("AdsDebug", "[pool-native] skip — cache full ${cachedNative.size}/${AdConstants.POOL_MAX_CACHE_SIZE}"); return
        }
        if (!canLoad(activity)) { Log.d("AdsDebug", "[pool-native] skip — canLoad=false"); return }
        val cfg = AdoreAds.getInstance().getConfig() ?: return
        val adId = resolveId(cfg.defaultNativeAdId, AdConstants.TEST_NATIVE_AD_ID)
        if (adId.isEmpty()) { Log.w("AdsDebug", "[pool-native] skip — no default ad id"); return }
        nativeLoading = true
        Log.d("AdsDebug", "[pool-native] START unit=$adId (cache ${cachedNative.size}/${AdConstants.POOL_MAX_CACHE_SIZE})")
        val loadStartMs = System.currentTimeMillis()
        logPoolRequest(activity, adId, AdType.NATIVE)

        MobileAdsInitializer.runWhenReady {
        NativeAdLoader.load(
            NativeAdRequest.Builder(adId, listOf(NativeAd.NativeAdType.NATIVE)).build(),
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    logPoolLoaded(activity, adId, AdType.NATIVE, loadStartMs)
                    synchronized(DefaultAdPool) {
                        cachedNative.add(Holder(nativeAd))
                        nativeLoading = false
                        nativeRetry = 0
                    }
                    Log.d("AdsDebug", "[pool-native] LOADED unit=$adId (cache ${cachedNative.size}/${AdConstants.POOL_MAX_CACHE_SIZE})")
                    if (cachedNative.size < AdConstants.POOL_MAX_CACHE_SIZE) preloadNative(activity)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    logPoolFailed(activity, adId, AdType.NATIVE, adError, loadStartMs)
                    synchronized(DefaultAdPool) { nativeLoading = false }
                    Log.w("AdsDebug", "[pool-native] FAILED unit=$adId: ${adError.code.name}: ${adError.message}")
                    scheduleRetry(nativeRetry++) { activity()?.let { preloadNative(it) } }
                }
            },
        )
        }
    }

    @JvmStatic
    @Synchronized
    fun hasDefaultNative(): Boolean {
        cleanExpired(cachedNative)
        return cachedNative.isNotEmpty()
    }

    /** Shared (non-consuming) default native ad; triggers a background top-up. */
    @JvmStatic
    @Synchronized
    fun getDefaultNativeAd(activity: Activity): com.adoreapps.ai.ads.model.AdsResponse<NativeAd>? {
        // Both refusals are logged: this is the last stop before a native slot goes blank, and a
        // silent null here is indistinguishable from a pool that was never asked.
        if (!canServe(activity)) {
            Log.d("AdsDebug", "[pool-native] serve refused — canServe=false (finishing/premium/no consent)")
            return null
        }
        cleanExpired(cachedNative)
        if (cachedNative.isEmpty()) {
            Log.d("AdsDebug", "[pool-native] serve MISS — cache empty (expired or never filled); topping up")
            preloadNative(activity)
            return null
        }
        preloadNative(activity)
        return com.adoreapps.ai.ads.model.AdsResponse(cachedNative[0].ad, "default_native")
    }

    /** Exclusive (consuming) default native ad. */
    @JvmStatic
    @Synchronized
    fun consumeDefaultNativeAd(activity: Activity): com.adoreapps.ai.ads.model.AdsResponse<NativeAd>? {
        if (!canServe(activity)) return null
        cleanExpired(cachedNative)
        if (cachedNative.isEmpty()) {
            preloadNative(activity)
            return null
        }
        val ad = cachedNative.removeAt(0).ad
        preloadNative(activity)
        return com.adoreapps.ai.ads.model.AdsResponse(ad, "default_native")
    }

    // ---------------- INTERSTITIAL ----------------

    @JvmStatic
    @Synchronized
    fun preloadInterstitial(activity: Activity) {
        if (interstitialLoading) { Log.d("AdsDebug", "[pool-inter] skip — loading"); return }
        cleanExpired(cachedInterstitial)
        if (cachedInterstitial.size >= AdConstants.POOL_MAX_CACHE_SIZE) {
            Log.d("AdsDebug", "[pool-inter] skip — cache full ${cachedInterstitial.size}/${AdConstants.POOL_MAX_CACHE_SIZE}"); return
        }
        if (!canLoad(activity)) { Log.d("AdsDebug", "[pool-inter] skip — canLoad=false"); return }
        val cfg = AdoreAds.getInstance().getConfig() ?: return
        val adId = resolveId(cfg.defaultInterstitialAdId, AdConstants.TEST_INTERSTITIAL_AD_ID)
        if (adId.isEmpty()) { Log.w("AdsDebug", "[pool-inter] skip — no default ad id"); return }
        interstitialLoading = true
        Log.d("AdsDebug", "[pool-inter] START unit=$adId (cache ${cachedInterstitial.size}/${AdConstants.POOL_MAX_CACHE_SIZE})")
        val loadStartMs = System.currentTimeMillis()
        logPoolRequest(activity, adId, AdType.INTERSTITIAL)

        MobileAdsInitializer.runWhenReady {
        InterstitialAd.load(
            AdRequest.Builder(adId).build(),
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    logPoolLoaded(activity, adId, AdType.INTERSTITIAL, loadStartMs)
                    synchronized(DefaultAdPool) {
                        cachedInterstitial.add(Holder(ad))
                        interstitialLoading = false
                        interstitialRetry = 0
                    }
                    Log.d("AdsDebug", "[pool-inter] LOADED unit=$adId (cache ${cachedInterstitial.size}/${AdConstants.POOL_MAX_CACHE_SIZE})")
                    if (cachedInterstitial.size < AdConstants.POOL_MAX_CACHE_SIZE) preloadInterstitial(activity)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    logPoolFailed(activity, adId, AdType.INTERSTITIAL, adError, loadStartMs)
                    synchronized(DefaultAdPool) { interstitialLoading = false }
                    Log.w("AdsDebug", "[pool-inter] FAILED unit=$adId: ${adError.code.name}: ${adError.message}")
                    scheduleRetry(interstitialRetry++) { activity()?.let { preloadInterstitial(it) } }
                }
            },
        )
        }
    }

    @JvmStatic
    @Synchronized
    fun hasDefaultInterstitial(): Boolean {
        cleanExpired(cachedInterstitial)
        return cachedInterstitial.isNotEmpty()
    }

    @JvmStatic
    @Synchronized
    fun consumeDefaultInterstitialAd(activity: Activity): InterstitialAd? {
        if (!canServe(activity)) return null
        cleanExpired(cachedInterstitial)
        if (cachedInterstitial.isEmpty()) {
            preloadInterstitial(activity)
            return null
        }
        val ad = cachedInterstitial.removeAt(0).ad
        preloadInterstitial(activity)
        return ad
    }

    // ---------------- REWARD ----------------

    @JvmStatic
    @Synchronized
    fun preloadReward(activity: Activity) {
        if (rewardLoading) { Log.d("AdsDebug", "[pool-reward] skip — loading"); return }
        cleanExpired(cachedReward)
        if (cachedReward.size >= AdConstants.POOL_MAX_CACHE_SIZE) {
            Log.d("AdsDebug", "[pool-reward] skip — cache full ${cachedReward.size}/${AdConstants.POOL_MAX_CACHE_SIZE}"); return
        }
        if (!canLoad(activity)) { Log.d("AdsDebug", "[pool-reward] skip — canLoad=false"); return }
        val cfg = AdoreAds.getInstance().getConfig() ?: return
        val adId = resolveId(cfg.defaultRewardAdId, AdConstants.TEST_REWARD_AD_ID)
        if (adId.isEmpty()) { Log.w("AdsDebug", "[pool-reward] skip — no default ad id"); return }
        rewardLoading = true
        Log.d("AdsDebug", "[pool-reward] START unit=$adId (cache ${cachedReward.size}/${AdConstants.POOL_MAX_CACHE_SIZE})")
        val loadStartMs = System.currentTimeMillis()
        logPoolRequest(activity, adId, AdType.REWARDED)

        MobileAdsInitializer.runWhenReady {
        RewardedAd.load(
            AdRequest.Builder(adId).build(),
            object : AdLoadCallback<RewardedAd> {
                override fun onAdLoaded(ad: RewardedAd) {
                    logPoolLoaded(activity, adId, AdType.REWARDED, loadStartMs)
                    synchronized(DefaultAdPool) {
                        cachedReward.add(Holder(ad))
                        rewardLoading = false
                        rewardRetry = 0
                    }
                    Log.d("AdsDebug", "[pool-reward] LOADED unit=$adId (cache ${cachedReward.size}/${AdConstants.POOL_MAX_CACHE_SIZE})")
                    if (cachedReward.size < AdConstants.POOL_MAX_CACHE_SIZE) preloadReward(activity)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    logPoolFailed(activity, adId, AdType.REWARDED, adError, loadStartMs)
                    synchronized(DefaultAdPool) { rewardLoading = false }
                    Log.w("AdsDebug", "[pool-reward] FAILED unit=$adId: ${adError.code.name}: ${adError.message}")
                    scheduleRetry(rewardRetry++) { activity()?.let { preloadReward(it) } }
                }
            },
        )
        }
    }

    @JvmStatic
    @Synchronized
    fun hasDefaultReward(): Boolean {
        cleanExpired(cachedReward)
        return cachedReward.isNotEmpty()
    }

    @JvmStatic
    @Synchronized
    fun consumeDefaultRewardAd(activity: Activity): RewardedAd? {
        if (!canServe(activity)) return null
        cleanExpired(cachedReward)
        if (cachedReward.isEmpty()) {
            preloadReward(activity)
            return null
        }
        val ad = cachedReward.removeAt(0).ad
        preloadReward(activity)
        return ad
    }

    @JvmStatic
    @Synchronized
    fun destroyAll() {
        cachedNative.clear()
        cachedInterstitial.clear()
        cachedReward.clear()
    }
}
