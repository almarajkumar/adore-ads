package com.adoreapps.ai.ads.manager

import com.adoreapps.ai.ads.core.MobileAdsInitializer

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
import com.adoreapps.ai.ads.billing.PurchaseManager
import com.adoreapps.ai.ads.consent.ConsentManager
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents
import com.adoreapps.ai.ads.wrapper.ApAdError
import com.adoreapps.ai.ads.wrapper.ApInterstitialAd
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
 * back-to-back interstitials, per-load timeout, premium/consent gating, and
 * placement-aware Firebase funnel analytics.
 */
object InterstitialAdManager {

    @JvmStatic
    fun getInstance(): InterstitialAdManager = this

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

    /**
     * Register or replace a placement at runtime. Mirrors into the source
     * [AdoreAdsConfig.interstitialPlacements] map so subsequent [populateFromConfig]
     * calls don't silently revert the override.
     */
    @JvmStatic
    fun addPlacement(key: String, config: PlacementConfig) {
        placements[key] = config
        try {
            val src = com.adoreapps.ai.ads.AdoreAds.getInstance().getConfig()?.interstitialPlacements
            if (src is MutableMap<*, *>) {
                @Suppress("UNCHECKED_CAST")
                (src as MutableMap<String, PlacementConfig>)[key] = config
            }
        } catch (t: Throwable) {
            Log.w(TAG, "addPlacement source-config mirror failed for $key", t)
        }
    }

    @JvmStatic
    fun removePlacement(key: String) {
        placements.remove(key)
    }

    @JvmStatic
    fun hasPlacement(key: String): Boolean = placements.containsKey(key)

    @JvmStatic
    fun getPlacementConfig(key: String): PlacementConfig? = placements[key]

    // Note: cooldownSeconds / interstitialTimeoutMs are public `var`s — Kotlin
    // generates getCooldownSeconds()/setCooldownSeconds() etc. for Java callers.

    @JvmStatic
    fun setPlacementFlag(key: String, enabled: Boolean) {
        placementFlags[key] = enabled
    }

    @JvmStatic
    @JvmOverloads
    fun getPlacementFlag(key: String, defaultValue: Boolean = true): Boolean =
        placementFlags[key] ?: defaultValue

    /**
     * Resolve placement → premium/consent gate → cooldown → load → show.
     * Calls back via [AdFinished] when the ad closes (or fails / is skipped).
     */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        adFinished: AdFinished,
    ) {
        attachContext(activity)
        // Premium gate — paid users proceed without an ad.
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "premium")
            mainHandler.post { adFinished.onAdFinished() }
            return
        }
        // Consent gate — no UMP consent means no ad request.
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "no_consent")
            mainHandler.post { adFinished.onAdFinished() }
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Placement '$placementKey' missing/disabled/empty")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "no_placement")
            mainHandler.post { adFinished.onAdFailed() }
            return
        }
        if (!placement.isBypassCooldownCheck && isCooldownActive()) {
            Log.d(TAG, "Cooldown active — skipping '$placementKey'")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "cooldown")
            mainHandler.post { adFinished.onAdFinished() }
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_INTERSTITIAL_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        val ctx = activity.applicationContext
        // v1.0.16 — placements opted into the shared global preloader consume
        // from one app-wide queue (single ad unit), then fall back to the
        // default ad pool. Placements not opted in keep the on-demand waterfall.
        if (placement.isPreloadEnabled) {
            Log.d("AdsDebug", "[inter] $placementKey preloadEnabled — trying global preloader")
            AdPreloadManager.pollGlobalInterstitial()?.let { preloaded ->
                FirebaseAnalyticsEvents.getInstance().logCacheHit(ctx, placementKey, "global", AdType.INTERSTITIAL)
                mainHandler.post { showOnMain(activity, preloaded, placementKey, "global", adFinished, null) }
                return
            }
            // Global miss -> default pool fallback
            DefaultAdPool.consumeDefaultInterstitialAd(activity)?.let { pooled ->
                Log.d("AdsDebug", "[inter] $placementKey global MISS — using DefaultAdPool")
                FirebaseAnalyticsEvents.getInstance().logFallbackUsed(ctx, placementKey, "", AdType.INTERSTITIAL, "default_pool")
                mainHandler.post { showOnMain(activity, pooled, placementKey, "", adFinished, null) }
                return
            }
            Log.w("AdsDebug", "[inter] $placementKey preloadEnabled but no ad anywhere (global MISS + pool empty)")
            mainHandler.post { adFinished.onAdFailed() }
            return
        }
        // preloadEnabled=false → existing per-placement preload poll + waterfall.
        AdPreloadManager.pollInterstitial(ctx, placementKey)?.let { preloaded ->
            FirebaseAnalyticsEvents.getInstance()
                .logCacheHit(ctx, placementKey, ids.firstOrNull() ?: "", AdType.INTERSTITIAL)
            mainHandler.post {
                showOnMain(activity, preloaded, placementKey, ids.firstOrNull() ?: "", adFinished, null)
            }
            return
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
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "premium")
            mainHandler.post { callback.onNextScreen() }
            return
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "no_consent")
            mainHandler.post { callback.onNextScreen() }
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "no_placement")
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("Placement '$placementKey' not loadable"))
                callback.onNextScreen()
            }
            return
        }
        if (!placement.isBypassCooldownCheck && isCooldownActive()) {
            Log.d(TAG, "Cooldown active — skipping '$placementKey'")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "cooldown")
            mainHandler.post { callback.onNextScreen() }
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_INTERSTITIAL_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        val ctx = activity.applicationContext
        if (placement.isPreloadEnabled) {
            Log.d("AdsDebug", "[inter] $placementKey preloadEnabled — trying global preloader (callback variant)")
            AdPreloadManager.pollGlobalInterstitial()?.let { preloaded ->
                FirebaseAnalyticsEvents.getInstance().logCacheHit(ctx, placementKey, "global", AdType.INTERSTITIAL)
                mainHandler.post {
                    callback.onResultInterstitialAd(ApInterstitialAd(preloaded))
                    showOnMain(activity, preloaded, placementKey, "global", null, callback)
                }
                return
            }
            DefaultAdPool.consumeDefaultInterstitialAd(activity)?.let { pooled ->
                Log.d("AdsDebug", "[inter] $placementKey global MISS — using DefaultAdPool (callback variant)")
                FirebaseAnalyticsEvents.getInstance().logFallbackUsed(ctx, placementKey, "", AdType.INTERSTITIAL, "default_pool")
                mainHandler.post {
                    callback.onResultInterstitialAd(ApInterstitialAd(pooled))
                    showOnMain(activity, pooled, placementKey, "", null, callback)
                }
                return
            }
            Log.w("AdsDebug", "[inter] $placementKey preloadEnabled but no ad anywhere (callback variant)")
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("no ad available"))
                callback.onNextScreen()
            }
            return
        }
        AdPreloadManager.pollInterstitial(ctx, placementKey)?.let { preloaded ->
            FirebaseAnalyticsEvents.getInstance()
                .logCacheHit(ctx, placementKey, ids.firstOrNull() ?: "", AdType.INTERSTITIAL)
            mainHandler.post {
                callback.onResultInterstitialAd(ApInterstitialAd(preloaded))
                showOnMain(activity, preloaded, placementKey, ids.firstOrNull() ?: "", null, callback)
            }
            return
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
            // House-ad fallback pool before giving up.
            val pooled = DefaultAdPool.consumeDefaultInterstitialAd(activity)
            if (pooled != null) {
                FirebaseAnalyticsEvents.getInstance()
                    .logFallbackUsed(activity.applicationContext, placementKey, "", AdType.INTERSTITIAL, "default_pool")
                mainHandler.post { showOnMain(activity, pooled, placementKey, "", adFinished, callback) }
                return
            }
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
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.INTERSTITIAL)
        Log.d(TAG, "Loading interstitial $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")

        val loadStart = System.currentTimeMillis()
        val responded = AtomicBoolean(false)
        val timeoutRunnable = Runnable {
            if (responded.compareAndSet(false, true)) {
                Log.w(TAG, "Interstitial load TIMEOUT for $adUnitId")
                FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                    ctx, placementKey, adUnitId, AdType.INTERSTITIAL, -1, "load_timeout",
                    System.currentTimeMillis() - loadStart,
                )
                adFinished?.onAdFailed()
                callback?.onAdFailedToLoad(ApAdError.unknown("Load timeout"))
                callback?.onNextScreen()
            }
        }
        mainHandler.postDelayed(timeoutRunnable, interstitialTimeoutMs)

        MobileAdsInitializer.runWhenReady {
        InterstitialAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    if (!responded.compareAndSet(false, true)) return
                    mainHandler.removeCallbacks(timeoutRunnable)
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.INTERSTITIAL, adUnitId)
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                        ctx, placementKey, adUnitId, AdType.INTERSTITIAL,
                        System.currentTimeMillis() - loadStart,
                    )
                    mainHandler.post {
                        callback?.onAdLoaded()
                        callback?.onResultInterstitialAd(ApInterstitialAd(ad))
                        showOnMain(activity, ad, placementKey, adUnitId, adFinished, callback)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    if (responded.get()) return
                    Log.w(TAG, "Interstitial load failed for $adUnitId: ${adError.message}")
                    FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                        ctx, placementKey, adUnitId, AdType.INTERSTITIAL,
                        -1, "${adError.code.name}: ${adError.message ?: "load failed"}",
                        System.currentTimeMillis() - loadStart,
                    )
                    loadWaterfall(activity, ids, index + 1, placementKey, adFinished, callback).also {
                        mainHandler.removeCallbacks(timeoutRunnable)
                    }
                }
            },
        )
        }
    }

    private fun showOnMain(
        activity: Activity,
        ad: InterstitialAd,
        placementKey: String,
        adUnitId: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
    ) {
        val ctx = activity.applicationContext
        ad.adEventCallback = object : InterstitialAdEventCallback {
            override fun onAdShowedFullScreenContent() {
                FirebaseAnalyticsEvents.getInstance().logShow(ctx, placementKey, adUnitId, AdType.INTERSTITIAL)
                mainHandler.post { callback?.onAdShowedFullScreenContent() }
            }

            override fun onAdDismissedFullScreenContent() {
                AdAnalytics.sink().onAdClosed(ctx, AdType.INTERSTITIAL, adUnitId)
                FirebaseAnalyticsEvents.getInstance().logDismissed(ctx, placementKey, adUnitId, AdType.INTERSTITIAL)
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
                FirebaseAnalyticsEvents.getInstance().logShowFailed(
                    ctx, placementKey, adUnitId, AdType.INTERSTITIAL,
                    -1, "${error.code.name}: ${error.message ?: "show failed"}",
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
                FirebaseAnalyticsEvents.getInstance().logImpression(ctx, placementKey, adUnitId, AdType.INTERSTITIAL)
                mainHandler.post { callback?.onAdImpression() }
            }

            override fun onAdClicked() {
                AdAnalytics.sink().onAdClicked(ctx, AdType.INTERSTITIAL, adUnitId)
                FirebaseAnalyticsEvents.getInstance().logClick(ctx, placementKey, adUnitId, AdType.INTERSTITIAL)
                mainHandler.post { callback?.onAdClicked() }
            }
        }
        if (activity.isFinishing || activity.isDestroyed) {
            Log.w(TAG, "Activity not in valid state — skipping interstitial show")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(ctx, placementKey, AdType.INTERSTITIAL, "activity_destroyed")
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
