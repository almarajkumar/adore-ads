package com.adoreapps.ai.ads.nextgen.manager

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.adoreapps.ai.ads.AdCallback
import com.adoreapps.ai.ads.AdoreAdsConfig
import com.adoreapps.ai.ads.PlacementConfig
import com.adoreapps.ai.ads.event.AdAnalytics
import com.adoreapps.ai.ads.event.AdImpressionEvent
import com.adoreapps.ai.ads.event.AdType
import com.adoreapps.ai.ads.interfaces.AdFinished
import com.adoreapps.ai.ads.nextgen.wrapper.ApAdError
import com.adoreapps.ai.ads.nextgen.wrapper.ApInterstitialAd
import com.adoreapps.ai.ads.settings.AdConstants
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Interstitial ad manager (Next-Gen, AdMob-only).
 *
 * Surface mirrors the legacy `InterstitialAdManager`: load + show by placement,
 * waterfall over the placement's ad unit IDs, post-show cooldown to throttle
 * back-to-back interstitials, per-load timeout.
 *
 * Preload pool is not ported in this iteration — apps that need it can call
 * `loadAndShowByPlacement` ahead of time and accept the extra latency.
 */
object InterstitialAdManager {

    private const val TAG = "AdoreAds-NG-Inter"
    private const val PREFS_NAME = "adore_ads_nextgen_prefs"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val placements: MutableMap<String, PlacementConfig> = mutableMapOf()
    private val placementFlags: MutableMap<String, Boolean> = mutableMapOf()

    @Volatile var cooldownSeconds: Long = AdConstants.DEFAULT_INTERSTITIAL_COOLDOWN_SECONDS
    @Volatile var interstitialTimeoutMs: Long = AdConstants.DEFAULT_INTERSTITIAL_TIMEOUT_MS

    @Volatile private var useTestAdIds: Boolean = false
    @Volatile private var appContext: Context? = null

    @JvmStatic
    fun populateFromConfig(config: AdoreAdsConfig) {
        placements.clear()
        placements.putAll(config.interstitialPlacements)
        useTestAdIds = config.isUseTestAdIds
        cooldownSeconds = config.interstitialCooldownSeconds
        Log.i(TAG, "Populated ${placements.size} interstitial placement(s) " +
            "| cooldown=${cooldownSeconds}s | testIds=$useTestAdIds")
    }

    /** Optional — provides a [Context] for cooldown persistence. */
    @JvmStatic
    fun attachContext(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    @JvmStatic
    fun addPlacement(key: String, config: PlacementConfig) {
        placements[key] = config
    }

    @JvmStatic
    fun removePlacement(key: String) {
        placements.remove(key)
    }

    @JvmStatic
    fun hasPlacement(key: String): Boolean = placements.containsKey(key)

    @JvmStatic
    fun setPlacementFlag(key: String, enabled: Boolean) {
        placementFlags[key] = enabled
    }

    @JvmStatic
    @JvmOverloads
    fun getPlacementFlag(key: String, defaultValue: Boolean = true): Boolean =
        placementFlags[key] ?: defaultValue

    /**
     * Resolve placement → check cooldown → load → show. Calls back via
     * [AdFinished] when the ad closes (or fails / cooldown skips).
     */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        adFinished: AdFinished,
    ) {
        attachContext(activity)
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Placement '$placementKey' missing/disabled/empty")
            mainHandler.post { adFinished.onAdFailed() }
            return
        }
        if (!placement.isBypassCooldownCheck && isCooldownActive()) {
            Log.d(TAG, "Cooldown active — skipping '$placementKey'")
            mainHandler.post { adFinished.onAdFinished() }
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_INTERSTITIAL_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        loadWaterfall(activity, ids, 0, placementKey, adFinished, null)
    }

    /** Variant taking [AdCallback] for fine-grained event notifications. */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        callback: AdCallback,
    ) {
        attachContext(activity)
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("Placement '$placementKey' not loadable"))
                callback.onNextScreen()
            }
            return
        }
        if (!placement.isBypassCooldownCheck && isCooldownActive()) {
            Log.d(TAG, "Cooldown active — skipping '$placementKey'")
            mainHandler.post { callback.onNextScreen() }
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_INTERSTITIAL_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        loadWaterfall(activity, ids, 0, placementKey, null, callback)
    }

    private fun loadWaterfall(
        activity: Activity,
        ids: List<String>,
        index: Int,
        placementKey: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
    ) {
        if (index >= ids.size) {
            Log.w(TAG, "Interstitial waterfall exhausted for '$placementKey'")
            mainHandler.post {
                adFinished?.onAdFailed()
                callback?.onAdFailedToLoad(ApAdError.unknown("Waterfall exhausted"))
                callback?.onNextScreen()
            }
            return
        }
        val adUnitId = ids[index]
        val ctx = activity.applicationContext
        AdAnalytics.sink().onAdRequest(ctx, AdType.INTERSTITIAL, adUnitId)
        Log.d(TAG, "Loading interstitial $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")

        val responded = AtomicBoolean(false)
        val timeoutRunnable = Runnable {
            if (responded.compareAndSet(false, true)) {
                Log.w(TAG, "Interstitial load TIMEOUT for $adUnitId")
                adFinished?.onAdFailed()
                callback?.onAdFailedToLoad(ApAdError.unknown("Load timeout"))
                callback?.onNextScreen()
            }
        }
        mainHandler.postDelayed(timeoutRunnable, interstitialTimeoutMs)

        InterstitialAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    if (!responded.compareAndSet(false, true)) return
                    mainHandler.removeCallbacks(timeoutRunnable)
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.INTERSTITIAL, adUnitId)
                    mainHandler.post {
                        callback?.onAdLoaded()
                        callback?.onResultInterstitialAd(ApInterstitialAd(ad))
                        showOnMain(activity, ad, adUnitId, adFinished, callback)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    if (responded.get()) return
                    Log.w(TAG, "Interstitial load failed for $adUnitId: ${adError.message}")
                    loadWaterfall(activity, ids, index + 1, placementKey, adFinished, callback).also {
                        // The recursive call decides the final disposition; we no longer own
                        // this attempt's responded flag — but timeout is still scheduled,
                        // so cancel it here to avoid double-firing.
                        mainHandler.removeCallbacks(timeoutRunnable)
                    }
                }
            },
        )
    }

    private fun showOnMain(
        activity: Activity,
        ad: InterstitialAd,
        adUnitId: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
    ) {
        val ctx = activity.applicationContext
        // Next-gen fires adEventCallback methods on a background coroutine
        // (GMA(BG) thread). Always bounce user callbacks to the main thread —
        // app code typically calls Toast / view updates / etc.
        ad.adEventCallback = object : InterstitialAdEventCallback {
            override fun onAdShowedFullScreenContent() {
                mainHandler.post { callback?.onAdShowedFullScreenContent() }
            }

            override fun onAdDismissedFullScreenContent() {
                AdAnalytics.sink().onAdClosed(ctx, AdType.INTERSTITIAL, adUnitId)
                stampCooldown()
                mainHandler.post {
                    callback?.onAdDismissedFullScreenContent()
                    callback?.onAdClosed()
                    callback?.onNextScreen()
                    adFinished?.onAdFinished()
                }
            }

            override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                AdAnalytics.sink().onAdShowFailed(
                    ctx, AdType.INTERSTITIAL, adUnitId, error.message ?: "show failed"
                )
                mainHandler.post {
                    callback?.onAdFailedToShowFullScreenContent(ApAdError.from(error))
                    callback?.onAdClosed()
                    callback?.onNextScreen()
                    adFinished?.onAdFailed()
                }
            }

            override fun onAdImpression() {
                AdAnalytics.sink().onAdImpression(
                    ctx,
                    AdImpressionEvent.Builder()
                        .setAdType(AdType.INTERSTITIAL)
                        .setAdUnitId(adUnitId)
                        .build(),
                )
                mainHandler.post { callback?.onAdImpression() }
            }

            override fun onAdClicked() {
                AdAnalytics.sink().onAdClicked(ctx, AdType.INTERSTITIAL, adUnitId)
                mainHandler.post { callback?.onAdClicked() }
            }
        }
        if (activity.isFinishing || activity.isDestroyed) {
            Log.w(TAG, "Activity not in valid state — skipping interstitial show")
            adFinished?.onAdFailed()
            callback?.onAdClosed()
            callback?.onNextScreen()
            return
        }
        ad.show(activity)
    }

    private fun isCooldownActive(): Boolean {
        val ctx = appContext ?: return false
        val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val endAt = prefs.getLong(AdConstants.PREF_INTERSTITIAL_COOLDOWN_END, 0L)
        return System.currentTimeMillis() < endAt
    }

    private fun stampCooldown() {
        val ctx = appContext ?: return
        val endAt = System.currentTimeMillis() + cooldownSeconds * 1000L
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putLong(AdConstants.PREF_INTERSTITIAL_COOLDOWN_END, endAt)
            .apply()
    }
}
