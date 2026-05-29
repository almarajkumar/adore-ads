package com.adoreapps.ai.ads.manager

import com.adoreapps.ai.ads.core.MobileAdsInitializer

import android.content.Context
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.common.PreloadCallback
import com.google.android.libraries.ads.mobile.sdk.common.PreloadConfiguration
import com.google.android.libraries.ads.mobile.sdk.common.ResponseInfo
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdPreloader
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAd
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAdPreloader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Preload pool for the GMA Next-Gen SDK with a two-tier strategy:
 *
 *   1. **SDK preloader (primary)** — uses Google's
 *      [InterstitialAdPreloader] / [RewardedAdPreloader] from the
 *      [ad-preloading API](https://developers.google.com/admob/android/next-gen/ad-preloading).
 *      Google manages buffer / refresh / retry. Currently wired for
 *      interstitial + rewarded; app-open / banner / native still use the
 *      manual path.
 *   2. **Manual queue (fallback)** — if `InterstitialAdPreloader.start()`
 *      returns `false` (account not allowlisted for the feature) or throws,
 *      we fall back to a from-scratch pool with TTL + exponential backoff.
 *
 *  - Each cached manual ad is wrapped in a [Holder] with a load timestamp;
 *    polled ads past their TTL are dropped (avoids invalid impressions).
 *  - Per-placement exponential backoff after a failed manual load
 *    (`min(60s, 1000 * 2^attempt)`), reset on success.
 *  - Thread-safe (ConcurrentHashMap + ConcurrentLinkedQueue + CopyOnWriteArraySet).
 *
 * TTLs follow AdMob policy: 60 min for interstitial/rewarded, 4 h for app-open.
 */
object AdPreloadManager {

    @JvmStatic
    fun getInstance(): AdPreloadManager = this

    private const val TAG = "AdoreAds-NG-Preload"

    private const val INTERSTITIAL_TTL_MS = 60L * 60 * 1000
    private const val REWARD_TTL_MS = 60L * 60 * 1000
    private const val APP_OPEN_TTL_MS = 4L * 60 * 60 * 1000

    private class Holder<T>(val ad: T) {
        val loadedAtMs = System.currentTimeMillis()
        fun isExpired(ttl: Long) = System.currentTimeMillis() - loadedAtMs > ttl
    }

    private val interstitialQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<Holder<InterstitialAd>>>()
    private val rewardQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<Holder<RewardedAd>>>()
    private val appOpenQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<Holder<AppOpenAd>>>()

    private val interstitialAdIds = ConcurrentHashMap<String, String>()
    private val rewardAdIds = ConcurrentHashMap<String, String>()
    private val appOpenAdIds = ConcurrentHashMap<String, String>()

    private val bufferSizes = ConcurrentHashMap<String, Int>()
    private val loading = ConcurrentHashMap<String, Boolean>()

    private val blockedUntilMs = ConcurrentHashMap<String, Long>()
    private val retryAttempts = ConcurrentHashMap<String, Int>()

    // Per-key flags: which path the SDK preloader accepted for that placement.
    // When SET, polling routes to the SDK preloader; the SDK manages buffer +
    // refresh internally. When UNSET, we fall back to the manual queue below.
    private val sdkInterKeys = CopyOnWriteArraySet<String>()
    private val sdkRewardKeys = CopyOnWriteArraySet<String>()

    // v1.0.16 — app-wide shared Google interstitial preloader. One ad unit;
    // every placement with PlacementConfig.preloadEnabled = true consumes
    // from this single queue (poll), falling back to DefaultAdPool on miss.
    private const val GLOBAL_INTER_KEY = "__adore_global_inter__"
    @Volatile private var globalInterRunning: Boolean = false
    @Volatile private var globalInterUnit: String? = null

    private fun backoffAllows(key: String): Boolean {
        val until = blockedUntilMs[key] ?: return true
        return System.currentTimeMillis() >= until
    }

    private fun noteFailure(key: String) {
        val attempt = (retryAttempts[key] ?: 0) + 1
        retryAttempts[key] = attempt
        val backoff = minOf(60_000L, 1000L * (1L shl minOf(6, attempt)))
        blockedUntilMs[key] = System.currentTimeMillis() + backoff
        Log.w(TAG, "Preload backoff ${backoff}ms for $key (attempt $attempt)")
    }

    private fun noteSuccess(key: String) {
        retryAttempts.remove(key)
        blockedUntilMs.remove(key)
    }

    private fun <T> dropExpired(queue: ConcurrentLinkedQueue<Holder<T>>?, ttl: Long) {
        if (queue == null) return
        while (queue.peek()?.isExpired(ttl) == true) queue.poll()
    }

    // ---------------- SHARED GLOBAL INTERSTITIAL (v1.0.16) ----------------

    /**
     * Start the single app-wide Google [InterstitialAdPreloader] for
     * [adUnitId]. Idempotent — safe to call repeatedly; subsequent calls
     * with a different ad unit are ignored (call [destroyGlobalInterstitial]
     * first to switch units).
     */
    @JvmStatic
    fun startGlobalInterstitial(context: Context, adUnitId: String, bufferSize: Int) {
        if (adUnitId.isEmpty()) {
            Log.w("AdsDebug", "[preload-inter] startGlobalInterstitial skipped — empty ad unit")
            return
        }
        if (globalInterRunning) {
            if (globalInterUnit == adUnitId) {
                Log.d("AdsDebug", "[preload-inter] global preloader already running for same unit — skip")
                return
            }
            Log.d("AdsDebug", "[preload-inter] global preloader running with different unit (${globalInterUnit}) — destroying before restart")
            runCatching { InterstitialAdPreloader.destroy(GLOBAL_INTER_KEY) }
            globalInterRunning = false
            globalInterUnit = null
        }
        Log.d("AdsDebug", "[preload-inter] startGlobalInterstitial unit=$adUnitId buf=$bufferSize")
        MobileAdsInitializer.runWhenReady {
            val accepted = try {
                val cfg = PreloadConfiguration(
                    AdRequest.Builder(adUnitId).build(),
                    bufferSize.coerceIn(1, 4),
                )
                InterstitialAdPreloader.start(GLOBAL_INTER_KEY, cfg, object : PreloadCallback {
                    override fun onAdPreloaded(key: String, responseInfo: ResponseInfo) {
                        Log.d("AdsDebug", "[preload-inter] GLOBAL onAdPreloaded cached=${InterstitialAdPreloader.getNumAdsAvailable(GLOBAL_INTER_KEY)}")
                    }
                    override fun onAdFailedToPreload(key: String, error: LoadAdError) {
                        Log.w("AdsDebug", "[preload-inter] GLOBAL onAdFailedToPreload: ${error.code.name}: ${error.message}")
                    }
                    override fun onAdsExhausted(key: String) {
                        Log.d("AdsDebug", "[preload-inter] GLOBAL onAdsExhausted — SDK will auto-refill")
                    }
                })
            } catch (t: Throwable) {
                Log.w("AdsDebug", "[preload-inter] GLOBAL preloader threw: ${t.message}")
                false
            }
            globalInterRunning = accepted
            globalInterUnit = if (accepted) adUnitId else null
            Log.i("AdsDebug", if (accepted)
                "[preload-inter] GLOBAL preloader STARTED (unit=$adUnitId, buf=$bufferSize)"
            else
                "[preload-inter] GLOBAL preloader not accepted by SDK — placements with preloadEnabled=true will use DefaultAdPool fallback"
            )
        }
    }

    /** Poll the shared global Google preloader. Null = no ad ready right now. */
    @JvmStatic
    fun pollGlobalInterstitial(): InterstitialAd? {
        if (!globalInterRunning) return null
        val ad = try { InterstitialAdPreloader.pollAd(GLOBAL_INTER_KEY) } catch (t: Throwable) { null }
        Log.d("AdsDebug", "[preload-inter] poll(GLOBAL) -> ${if (ad != null) "HIT" else "MISS"} | remaining=${runCatching { InterstitialAdPreloader.getNumAdsAvailable(GLOBAL_INTER_KEY) }.getOrDefault(-1)}")
        return ad
    }

    /** Is at least one global preloaded interstitial currently available? */
    @JvmStatic
    fun hasGlobalInterstitial(): Boolean {
        if (!globalInterRunning) return false
        return try { InterstitialAdPreloader.isAdAvailable(GLOBAL_INTER_KEY) } catch (t: Throwable) { false }
    }

    @JvmStatic
    fun destroyGlobalInterstitial() {
        if (!globalInterRunning) return
        runCatching { InterstitialAdPreloader.destroy(GLOBAL_INTER_KEY) }
        globalInterRunning = false
        globalInterUnit = null
        Log.d("AdsDebug", "[preload-inter] GLOBAL preloader destroyed")
    }

    // ---------------- INTERSTITIAL (per-placement) ----------------

    @JvmStatic
    fun startInterstitial(context: Context, placementKey: String, adUnitId: String, bufferSize: Int) {
        Log.d("AdsDebug", "[preload-inter] startInterstitial(key=$placementKey, unit=$adUnitId, buf=$bufferSize)")
        interstitialAdIds[placementKey] = adUnitId
        bufferSizes[placementKey] = bufferSize.coerceIn(1, 4)
        // Primary path: Google's SDK preloader (https://developers.google.com/admob/android/next-gen/ad-preloading).
        // Fallback: our manual queue (used if the account isn't allowlisted yet, or start() fails).
        MobileAdsInitializer.runWhenReady {
            val accepted = try {
                val cfg = PreloadConfiguration(
                    AdRequest.Builder(adUnitId).build(),
                    bufferSizes[placementKey] ?: 1,
                )
                InterstitialAdPreloader.start(placementKey, cfg, object : PreloadCallback {
                    override fun onAdPreloaded(key: String, responseInfo: ResponseInfo) {
                        Log.d("AdsDebug", "[preload-inter] SDK onAdPreloaded key=$key cached=${InterstitialAdPreloader.getNumAdsAvailable(key)}")
                    }
                    override fun onAdFailedToPreload(key: String, error: LoadAdError) {
                        Log.w("AdsDebug", "[preload-inter] SDK onAdFailedToPreload key=$key: ${error.code.name}: ${error.message}")
                    }
                    override fun onAdsExhausted(key: String) {
                        Log.d("AdsDebug", "[preload-inter] SDK onAdsExhausted key=$key — SDK will auto-refill")
                    }
                })
            } catch (t: Throwable) {
                Log.w("AdsDebug", "[preload-inter] SDK preloader threw, falling back to manual: ${t.message}")
                false
            }
            if (accepted) {
                sdkInterKeys.add(placementKey)
                Log.i("AdsDebug", "[preload-inter] $placementKey using SDK preloader (buf=$bufferSize)")
            } else {
                Log.i("AdsDebug", "[preload-inter] $placementKey SDK preloader unavailable — using manual fallback")
                replenishInterstitial(context, placementKey)
            }
        }
    }

    private fun replenishInterstitial(context: Context, placementKey: String) {
        val backoffKey = "inter_$placementKey"
        if (!backoffAllows(backoffKey)) return
        val queue = interstitialQueues.getOrPut(placementKey) { ConcurrentLinkedQueue() }
        val target = bufferSizes[placementKey] ?: 1
        dropExpired(queue, INTERSTITIAL_TTL_MS)
        if (queue.size >= target) return
        if (loading[backoffKey] == true) return
        loading[backoffKey] = true
        val adUnitId = interstitialAdIds[placementKey] ?: run { loading[backoffKey] = false; return }

        MobileAdsInitializer.runWhenReady {
        InterstitialAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    queue.offer(Holder(ad))
                    noteSuccess(backoffKey)
                    loading[backoffKey] = false
                    Log.d("AdsDebug", "[preload-inter] $placementKey LOADED unit=$adUnitId (${queue.size}/$target cached)")
                    if (queue.size < target) replenishInterstitial(context, placementKey)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    loading[backoffKey] = false
                    noteFailure(backoffKey)
                    Log.w("AdsDebug", "[preload-inter] $placementKey FAILED unit=$adUnitId: ${adError.code.name}: ${adError.message}")
                }
            },
        )
        }
    }

    @JvmStatic
    fun pollInterstitial(context: Context, placementKey: String): InterstitialAd? {
        // SDK preloader path
        if (placementKey in sdkInterKeys) {
            val sdkAd = try { InterstitialAdPreloader.pollAd(placementKey) } catch (t: Throwable) { null }
            if (sdkAd != null) {
                Log.d("AdsDebug", "[preload-inter] poll($placementKey) SDK HIT | remaining=${runCatching { InterstitialAdPreloader.getNumAdsAvailable(placementKey) }.getOrDefault(-1)}")
                return sdkAd
            }
            Log.d("AdsDebug", "[preload-inter] poll($placementKey) SDK MISS")
            // SDK has no ad ready — also peek at manual queue if anything is there
        }
        val queue = interstitialQueues[placementKey]
        dropExpired(queue, INTERSTITIAL_TTL_MS)
        val ad = queue?.poll()?.ad
        Log.d("AdsDebug", "[preload-inter] poll($placementKey) manual ${if (ad != null) "HIT" else "MISS"} | cache remaining=${queue?.size ?: 0}")
        if (placementKey !in sdkInterKeys) replenishInterstitial(context, placementKey)
        return ad
    }

    @JvmStatic
    fun hasInterstitial(placementKey: String): Boolean {
        if (placementKey in sdkInterKeys) {
            val sdkHas = try { InterstitialAdPreloader.isAdAvailable(placementKey) } catch (t: Throwable) { false }
            if (sdkHas) return true
        }
        val queue = interstitialQueues[placementKey]
        dropExpired(queue, INTERSTITIAL_TTL_MS)
        return queue != null && queue.isNotEmpty()
    }

    // ---------------- REWARD ----------------

    @JvmStatic
    fun startReward(context: Context, placementKey: String, adUnitId: String, bufferSize: Int) {
        Log.d("AdsDebug", "[preload-reward] startReward(key=$placementKey, unit=$adUnitId, buf=$bufferSize)")
        rewardAdIds[placementKey] = adUnitId
        bufferSizes[placementKey] = bufferSize.coerceIn(1, 4)
        MobileAdsInitializer.runWhenReady {
            val accepted = try {
                val cfg = PreloadConfiguration(
                    AdRequest.Builder(adUnitId).build(),
                    bufferSizes[placementKey] ?: 1,
                )
                RewardedAdPreloader.start(placementKey, cfg, object : PreloadCallback {
                    override fun onAdPreloaded(key: String, responseInfo: ResponseInfo) {
                        Log.d("AdsDebug", "[preload-reward] SDK onAdPreloaded key=$key cached=${RewardedAdPreloader.getNumAdsAvailable(key)}")
                    }
                    override fun onAdFailedToPreload(key: String, error: LoadAdError) {
                        Log.w("AdsDebug", "[preload-reward] SDK onAdFailedToPreload key=$key: ${error.code.name}: ${error.message}")
                    }
                    override fun onAdsExhausted(key: String) {
                        Log.d("AdsDebug", "[preload-reward] SDK onAdsExhausted key=$key — SDK will auto-refill")
                    }
                })
            } catch (t: Throwable) {
                Log.w("AdsDebug", "[preload-reward] SDK preloader threw, falling back to manual: ${t.message}")
                false
            }
            if (accepted) {
                sdkRewardKeys.add(placementKey)
                Log.i("AdsDebug", "[preload-reward] $placementKey using SDK preloader (buf=$bufferSize)")
            } else {
                Log.i("AdsDebug", "[preload-reward] $placementKey SDK preloader unavailable — using manual fallback")
                replenishReward(context, placementKey)
            }
        }
    }

    private fun replenishReward(context: Context, placementKey: String) {
        val backoffKey = "reward_$placementKey"
        if (!backoffAllows(backoffKey)) return
        val queue = rewardQueues.getOrPut(placementKey) { ConcurrentLinkedQueue() }
        val target = bufferSizes[placementKey] ?: 1
        dropExpired(queue, REWARD_TTL_MS)
        if (queue.size >= target) return
        if (loading[backoffKey] == true) return
        loading[backoffKey] = true
        val adUnitId = rewardAdIds[placementKey] ?: run { loading[backoffKey] = false; return }

        MobileAdsInitializer.runWhenReady {
        RewardedAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<RewardedAd> {
                override fun onAdLoaded(ad: RewardedAd) {
                    queue.offer(Holder(ad))
                    noteSuccess(backoffKey)
                    loading[backoffKey] = false
                    Log.d("AdsDebug", "[preload-reward] $placementKey LOADED unit=$adUnitId (${queue.size}/$target cached)")
                    if (queue.size < target) replenishReward(context, placementKey)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    loading[backoffKey] = false
                    noteFailure(backoffKey)
                    Log.w("AdsDebug", "[preload-reward] $placementKey FAILED unit=$adUnitId: ${adError.code.name}: ${adError.message}")
                }
            },
        )
        }
    }

    @JvmStatic
    fun pollReward(context: Context, placementKey: String): RewardedAd? {
        if (placementKey in sdkRewardKeys) {
            val sdkAd = try { RewardedAdPreloader.pollAd(placementKey) } catch (t: Throwable) { null }
            if (sdkAd != null) {
                Log.d("AdsDebug", "[preload-reward] poll($placementKey) SDK HIT | remaining=${runCatching { RewardedAdPreloader.getNumAdsAvailable(placementKey) }.getOrDefault(-1)}")
                return sdkAd
            }
            Log.d("AdsDebug", "[preload-reward] poll($placementKey) SDK MISS")
        }
        val queue = rewardQueues[placementKey]
        dropExpired(queue, REWARD_TTL_MS)
        val ad = queue?.poll()?.ad
        Log.d("AdsDebug", "[preload-reward] poll($placementKey) manual ${if (ad != null) "HIT" else "MISS"} | cache remaining=${queue?.size ?: 0}")
        if (placementKey !in sdkRewardKeys) replenishReward(context, placementKey)
        return ad
    }

    @JvmStatic
    fun hasReward(placementKey: String): Boolean {
        if (placementKey in sdkRewardKeys) {
            val sdkHas = try { RewardedAdPreloader.isAdAvailable(placementKey) } catch (t: Throwable) { false }
            if (sdkHas) return true
        }
        val queue = rewardQueues[placementKey]
        dropExpired(queue, REWARD_TTL_MS)
        return queue != null && queue.isNotEmpty()
    }

    // ---------------- APP OPEN ----------------

    @JvmStatic
    fun startAppOpen(context: Context, placementKey: String, adUnitId: String, bufferSize: Int) {
        Log.d("AdsDebug", "[preload-appopen] startAppOpen(key=$placementKey, unit=$adUnitId, buf=$bufferSize)")
        appOpenAdIds[placementKey] = adUnitId
        bufferSizes[placementKey] = bufferSize.coerceIn(1, 4)
        replenishAppOpen(context, placementKey)
    }

    private fun replenishAppOpen(context: Context, placementKey: String) {
        val backoffKey = "appopen_$placementKey"
        if (!backoffAllows(backoffKey)) return
        val queue = appOpenQueues.getOrPut(placementKey) { ConcurrentLinkedQueue() }
        val target = bufferSizes[placementKey] ?: 1
        dropExpired(queue, APP_OPEN_TTL_MS)
        if (queue.size >= target) return
        if (loading[backoffKey] == true) return
        loading[backoffKey] = true
        val adUnitId = appOpenAdIds[placementKey] ?: run { loading[backoffKey] = false; return }

        MobileAdsInitializer.runWhenReady {
        AppOpenAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    queue.offer(Holder(ad))
                    noteSuccess(backoffKey)
                    loading[backoffKey] = false
                    Log.d("AdsDebug", "[preload-appopen] $placementKey LOADED unit=$adUnitId (${queue.size}/$target cached)")
                    if (queue.size < target) replenishAppOpen(context, placementKey)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    loading[backoffKey] = false
                    noteFailure(backoffKey)
                    Log.w("AdsDebug", "[preload-appopen] $placementKey FAILED unit=$adUnitId: ${adError.code.name}: ${adError.message}")
                }
            },
        )
        }
    }

    @JvmStatic
    fun pollAppOpen(context: Context, placementKey: String): AppOpenAd? {
        val queue = appOpenQueues[placementKey]
        dropExpired(queue, APP_OPEN_TTL_MS)
        val ad = queue?.poll()?.ad
        replenishAppOpen(context, placementKey)
        return ad
    }

    // ---------------- LIFECYCLE ----------------

    @JvmStatic
    fun destroyAll() {
        // Tear down the SDK preloader entries first so it stops auto-refilling.
        for (k in sdkInterKeys) runCatching { InterstitialAdPreloader.destroy(k) }
        for (k in sdkRewardKeys) runCatching { RewardedAdPreloader.destroy(k) }
        destroyGlobalInterstitial()
        sdkInterKeys.clear()
        sdkRewardKeys.clear()
        interstitialQueues.clear()
        rewardQueues.clear()
        appOpenQueues.clear()
        loading.clear()
        blockedUntilMs.clear()
        retryAttempts.clear()
    }
}
