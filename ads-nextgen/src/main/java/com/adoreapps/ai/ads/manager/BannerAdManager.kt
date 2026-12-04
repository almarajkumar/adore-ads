package com.adoreapps.ai.ads.manager

import com.adoreapps.ai.ads.core.MobileAdsInitializer

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.adoreapps.ai.ads.AdoreAdsConfig
import com.adoreapps.ai.ads.PlacementConfig
import com.adoreapps.ai.ads.event.AdAnalytics
import com.adoreapps.ai.ads.event.AdType
import com.adoreapps.ai.ads.billing.PurchaseManager
import com.adoreapps.ai.ads.consent.ConsentManager
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents
import com.adoreapps.ai.ads.wrapper.ApAdError
import com.adoreapps.ai.ads.settings.AdConstants
import com.adoreapps.ai.ads.settings.BannerSize
import com.adoreapps.ai.ads.settings.CollapsibleAnchor
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRefreshCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.ads.googlebannerrefresh.BannerRefreshView
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError

/**
 * Banner ad manager (Next-Gen, AdMob-only).
 *
 * Surface mirrors the legacy `BannerAdManager`. Collapsible-banner extras are
 * recorded on the placement but **not yet applied** to next-gen requests —
 * follow-up once the next-gen SDK exposes a stable collapsible API.
 */
object BannerAdManager {

    @JvmStatic
    fun getInstance(): BannerAdManager = this

    const val BANNER_SPLASH = "ad_banner_splash_config"
    const val BANNER_EDIT = "ad_banner_edit_config"
    const val BANNER_SETTING = "ad_banner_setting_config"

    private const val TAG = "AdoreAds-NG-Banner"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val placements: MutableMap<String, PlacementConfig> = mutableMapOf()

    /** Per-placement size override; falls back to [defaultBannerSize]. */
    private val placementSizes: MutableMap<String, BannerSize> = mutableMapOf()

    /** Active AdView per container — used for pause/resume/destroy and lifecycle binds. */
    private val activeViews: MutableMap<FrameLayout, AdView> = mutableMapOf()

    /** Container -> smart-refresh view, for placements with smart_refresh=true. */
    private val activeRefreshViews: MutableMap<FrameLayout, BannerRefreshView> = mutableMapOf()

    @Volatile var defaultBannerSize: BannerSize = BannerSize.ADAPTIVE_LARGE

    @Volatile private var useTestAdIds: Boolean = false

    @JvmStatic
    fun populateFromConfig(config: AdoreAdsConfig) {
        placements.clear()
        placements.putAll(config.bannerPlacements)
        useTestAdIds = config.isUseTestAdIds
        Log.i(TAG, "Populated ${placements.size} banner placement(s) | testIds=$useTestAdIds")
    }

    /**
     * Register or replace a placement at runtime. Mirrors into the source
     * [AdoreAdsConfig.bannerPlacements] map so subsequent [populateFromConfig]
     * calls don't silently revert the override.
     */
    @JvmStatic
    fun addPlacement(key: String, config: PlacementConfig) {
        placements[key] = config
        try {
            val src = com.adoreapps.ai.ads.AdoreAds.getInstance().getConfig()?.bannerPlacements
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

    // Smart-refresh config (legacy parity). Next-gen AdView auto-refreshes, so
    // this is retained best-effort for source compatibility.
    @Volatile
    private var smartRefreshConfig: com.google.android.ads.googlebannerrefresh.BannerRefreshConfiguration? = null

    @JvmStatic
    fun setSmartRefreshConfiguration(config: com.google.android.ads.googlebannerrefresh.BannerRefreshConfiguration?) {
        smartRefreshConfig = config
    }

    @JvmStatic
    fun getSmartRefreshConfiguration(): com.google.android.ads.googlebannerrefresh.BannerRefreshConfiguration? =
        smartRefreshConfig

    @JvmStatic
    fun setBannerSize(placementKey: String, size: BannerSize) {
        placementSizes[placementKey] = size
    }

    @JvmStatic
    fun getBannerSize(placementKey: String): BannerSize =
        placementSizes[placementKey] ?: defaultBannerSize

    @JvmStatic
    fun setCollapsibleAnchor(placementKey: String, anchor: CollapsibleAnchor) {
        placements[placementKey]?.collapsibleAnchor = anchor
    }

    @JvmStatic
    fun getCollapsibleAnchor(placementKey: String): CollapsibleAnchor =
        placements[placementKey]?.collapsibleAnchor ?: CollapsibleAnchor.NONE

    /**
     * Load + show a banner. Waterfalls through the placement's ad unit IDs.
     * If [size] is null, uses the per-placement size override or [defaultBannerSize].
     *
     * **Collapsible note (ads-mobile-sdk:1.0.1):** placements configured with
     * a non-`NONE` [CollapsibleAnchor] still send the documented
     * `setGoogleExtrasBundle({"collapsible": ...})` extras, but AdMob's
     * serving stack currently returns flat banners for next-gen requests
     * even on test inventory that returns collapsible MRECs to the legacy
     * SDK on the same device / ad unit. There is no client-side workaround
     * that doesn't re-introduce duplicate-class conflicts with
     * `ads-mobile-sdk`'s bundled copies of legacy classes. Apps that
     * require collapsible behaviour today should stay on the legacy
     * `:ads` module for those placements until next-gen lands a fix.
     */
    @JvmStatic
    @JvmOverloads
    fun loadAndShowBannerAd(
        activity: Activity,
        placementKey: String,
        container: FrameLayout,
        size: BannerSize? = null,
    ) {
        val appCtx = activity.applicationContext
        // Premium gate — paid users get no banner; just hide the container.
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(appCtx, placementKey, AdType.BANNER, "premium")
            container.removeAllViews()
            container.visibility = View.GONE
            return
        }
        // Consent gate — no UMP consent means no ad request.
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(appCtx, placementKey, AdType.BANNER, "no_consent")
            container.removeAllViews()
            container.visibility = View.GONE
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Banner placement '$placementKey' missing/disabled/empty")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(appCtx, placementKey, AdType.BANNER, "no_ad_units")
            container.removeAllViews()
            container.visibility = View.GONE
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_BANNER_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        val adSize = mapToAdSize(activity, size ?: getBannerSize(placementKey))
        // smart_refresh placements use the buffered BannerRefreshView (per-ad-source refresh).
        if (placement.isSmartRefresh) {
            showSmartRefreshBanner(activity, placementKey, container, ids.first(), adSize, null)
            return
        }
        val collapsible = placement.collapsibleAnchor.value() // "top", "bottom", or null
        if (collapsible != null) {
            Log.w(
                TAG,
                "Placement '$placementKey' requested collapsible='$collapsible' but " +
                    "ads-mobile-sdk:1.0.1 currently returns flat banners for collapsible " +
                    "requests. Use the legacy :ads module for collapsible placements.",
            )
        }
        loadWaterfall(activity, ids, 0, placementKey, container, adSize, collapsible, null)
    }

    /**
     * Variant with an [com.adoreapps.ai.ads.AdCallback] outcome hook. The
     * callback fires `onAdLoaded()` on the first successful floor and
     * `onAdFailedToLoad(error)` when the waterfall (and any gating) fails —
     * letting hosts hide shimmer placeholders on either path.
     */
    @JvmStatic
    fun loadAndShowBannerAd(
        activity: Activity,
        placementKey: String,
        container: FrameLayout,
        size: BannerSize,
        callback: com.adoreapps.ai.ads.AdCallback,
    ) {
        val appCtx = activity.applicationContext
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(appCtx, placementKey, AdType.BANNER, "premium")
            container.removeAllViews(); container.visibility = View.GONE
            mainHandler.post { callback.onAdFailedToLoad(ApAdError.unknown("premium")) }
            return
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(appCtx, placementKey, AdType.BANNER, "no_consent")
            container.removeAllViews(); container.visibility = View.GONE
            mainHandler.post { callback.onAdFailedToLoad(ApAdError.unknown("no_consent")) }
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(appCtx, placementKey, AdType.BANNER, "no_ad_units")
            container.removeAllViews(); container.visibility = View.GONE
            mainHandler.post { callback.onAdFailedToLoad(ApAdError.unknown("no_ad_units")) }
            return
        }
        val ids = if (useTestAdIds) listOf(AdConstants.TEST_BANNER_AD_ID) else placement.adUnitIds.distinct()
        val adSize = mapToAdSize(activity, size)
        if (placement.isSmartRefresh) {
            showSmartRefreshBanner(activity, placementKey, container, ids.first(), adSize, callback)
            return
        }
        val collapsible = placement.collapsibleAnchor.value()
        loadWaterfall(activity, ids, 0, placementKey, container, adSize, collapsible, callback)
    }

    private fun loadWaterfall(
        activity: Activity,
        ids: List<String>,
        index: Int,
        placementKey: String,
        container: FrameLayout,
        adSize: AdSize,
        collapsible: String?,
        callback: com.adoreapps.ai.ads.AdCallback?,
    ) {
        if (index >= ids.size) {
            Log.w(TAG, "Banner waterfall exhausted for '$placementKey'")
            mainHandler.post {
                container.removeAllViews()
                container.visibility = View.GONE
                callback?.onAdFailedToLoad(ApAdError.unknown("Banner waterfall exhausted"))
            }
            return
        }
        val adUnitId = ids[index]
        val ctx = activity.applicationContext
        AdAnalytics.sink().onAdRequest(ctx, AdType.BANNER, adUnitId)
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.BANNER)
        Log.d(TAG, "Loading banner $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")
        val loadStart = System.currentTimeMillis()

        // Mirror the legacy `:ads` AdView-driven load. The static
        // BannerAd.load(...) path I tried earlier doesn't render inside an
        // AdView host without manual stitching, and AdMob's collapsible
        // serving stack appears to prefer the AdView path anyway —
        // legacy ships collapsible reliably with adView.loadAd(...).
        val adView = AdView(activity)
        val request = BannerAdRequest.Builder(adUnitId, adSize)
            .apply {
                if (collapsible != null) {
                    setGoogleExtrasBundle(
                        Bundle().apply { putString("collapsible", collapsible) },
                    )
                    Log.i(TAG, "Collapsible bundle applied: \"$collapsible\" for $adUnitId")
                }
            }
            .build()

        MobileAdsInitializer.runWhenReady {
        adView.loadAd(
            request,
            object : AdLoadCallback<BannerAd> {
                override fun onAdLoaded(ad: BannerAd) {
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.BANNER, adUnitId)
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                        ctx, placementKey, adUnitId, AdType.BANNER,
                        System.currentTimeMillis() - loadStart,
                    )
                    mainHandler.post { callback?.onAdLoaded() }
                    val isCollapsible = runCatching { ad.isCollapsible() }.getOrDefault(false)
                    val loadedSize = ad.getAdSize()
                    Log.i(
                        TAG,
                        "Banner loaded $adUnitId | isCollapsible=$isCollapsible " +
                            "| requested=${adSize.width}x${adSize.height} " +
                            "| served=${loadedSize.width}x${loadedSize.height}",
                    )
                    // adEventCallback fires off the main thread — analytics
                    // sinks are typically thread-safe so we let them through
                    // inline; banner has no user-supplied AdCallback today,
                    // but keep this consistent with the other managers.
                    ad.adEventCallback = object : BannerAdEventCallback {
                        override fun onAdImpression() {
                            AdAnalytics.sink().onAdImpression(
                                ctx,
                                com.adoreapps.ai.ads.event.AdImpressionEvent.Builder()
                                    .setAdType(AdType.BANNER)
                                    .setAdUnitId(adUnitId)
                                    .build(),
                            )
                            FirebaseAnalyticsEvents.getInstance()
                                .logImpression(ctx, placementKey, adUnitId, AdType.BANNER)
                            FirebaseAnalyticsEvents.getInstance()
                                .logShow(ctx, placementKey, adUnitId, AdType.BANNER)
                        }

                        override fun onAdClicked() {
                            AdAnalytics.sink().onAdClicked(ctx, AdType.BANNER, adUnitId)
                            FirebaseAnalyticsEvents.getInstance()
                                .logClick(ctx, placementKey, adUnitId, AdType.BANNER)
                        }

                        override fun onAdPaid(adValue: AdValue) {
                            // Impression-level ad revenue → sink (paid_ad_impression, no value: the automatic ad_impression carries the revenue).
                            AdAnalytics.sink().onAdPaid(
                                ctx,
                                com.adoreapps.ai.ads.event.AdImpressionEvent.Builder()
                                    .setAdType(AdType.BANNER)
                                    .setAdUnitId(adUnitId)
                                    .setValueMicros(adValue.valueMicros)
                                    .setCurrencyCode(adValue.currencyCode)
                                    .setPrecision(adValue.precisionType.name)
                                    .build(),
                            )
                            FirebaseAnalyticsEvents.getInstance().logPaid(
                                ctx, placementKey, adUnitId, AdType.BANNER,
                                adValue.valueMicros, adValue.currencyCode, adValue.precisionType.name, null,
                            )
                        }

                        override fun onAdShowedFullScreenContent() {}

                        override fun onAdDismissedFullScreenContent() {}

                        override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                            AdAnalytics.sink().onAdShowFailed(
                                ctx, AdType.BANNER, adUnitId, error.message ?: "show failed"
                            )
                            FirebaseAnalyticsEvents.getInstance().logShowFailed(
                                ctx, placementKey, adUnitId, AdType.BANNER,
                                -1, "${error.code.name}: ${error.message ?: "show failed"}",
                            )
                        }
                    }
                    // After the initial collapsible expansion, AdMob refreshes the
                    // banner internally and the size shrinks back. Catch the refresh
                    // and resize the AdView so the layout collapses with it. View
                    // ops MUST run on the main thread.
                    ad.bannerAdRefreshCallback = object : BannerAdRefreshCallback {
                        override fun onAdRefreshed() {
                            val refreshedSize = ad.getAdSize()
                            Log.d(TAG, "Banner refreshed | size=${refreshedSize.width}x${refreshedSize.height}")
                            mainHandler.post {
                                runCatching { adView.resize(refreshedSize) }
                                    .onFailure { Log.w(TAG, "AdView.resize on refresh failed", it) }
                            }
                        }

                        override fun onAdFailedToRefresh(error: LoadAdError) {
                            Log.w(TAG, "Banner refresh failed: ${error.message}")
                        }
                    }
                    mainHandler.post {
                        // Replace any prior banner in the container.
                        activeViews.remove(container)?.destroy()
                        container.removeAllViews()
                        container.visibility = View.VISIBLE
                        container.addView(adView)
                        activeViews[container] = adView

                        // Resize unconditionally to whatever size AdMob actually
                        // served. Legacy SDK auto-resized; next-gen requires the
                        // explicit call. resize() is a View op — main thread only.
                        runCatching { adView.resize(loadedSize) }
                            .onFailure { Log.w(TAG, "AdView.resize failed", it) }
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w(TAG, "Banner load failed for $adUnitId: ${adError.message}")
                    FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                        ctx, placementKey, adUnitId, AdType.BANNER,
                        -1, "${adError.code.name}: ${adError.message ?: "load failed"}",
                        System.currentTimeMillis() - loadStart,
                    )
                    loadWaterfall(activity, ids, index + 1, placementKey, container, adSize, collapsible, callback)
                }
            },
        )
        }
    }

    /**
     * Bind the banner in `container` to `owner`'s lifecycle:
     * destroyed when [LifecycleOwner] is destroyed.
     *
     * Loading / refreshing the banner is still the caller's responsibility —
     * call [loadAndShowBannerAd] separately. This helper just hooks teardown.
     */
    @JvmStatic
    /**
     * smart_refresh banner: a buffered [BannerRefreshView] that preloads ads and swaps them in
     * on a per-ad-source timer (driven by [smartRefreshConfig] / the ad_banner_refresh_config RC).
     */
    private fun showSmartRefreshBanner(
        activity: Activity,
        placementKey: String,
        container: FrameLayout,
        adUnitId: String,
        adSize: AdSize,
        callback: com.adoreapps.ai.ads.AdCallback?,
    ) {
        // Replace whatever the container holds (a prior AdView or refresh view).
        activeViews.remove(container)?.let { runCatching { it.destroy() } }
        activeRefreshViews.remove(container)?.let { runCatching { it.destroy() } }
        container.removeAllViews()

        val view = BannerRefreshView(activity)
        view.adUnitId = adUnitId
        view.setAdSize(adSize)
        smartRefreshConfig?.let { view.setConfiguration(it) }
        if (callback != null) {
            view.onFirstDisplay = { mainHandler.post { callback.onAdLoaded() } }
        }
        view.listener = analyticsListener(activity.applicationContext, placementKey)
        container.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        container.visibility = View.VISIBLE
        activeRefreshViews[container] = view
        view.load()
        Log.i(TAG, "smart-refresh banner started for '$placementKey' ($adUnitId)")
    }

    /**
     * Reports a smart-refresh banner's funnel to the same sinks, with the same events, as the
     * regular AdView path in [loadWaterfall]: request, load success / failure, impression
     * (+ show), click and impression-level revenue — plus buffered ads destroyed unshown as
     * wasted. Before 1.0.71 these banners reported nothing, so they were missing from the
     * host app's placement telemetry and from Firebase ad revenue.
     */
    private fun analyticsListener(ctx: android.content.Context, placementKey: String) =
        object : BannerRefreshView.Listener {
            private val events get() = FirebaseAnalyticsEvents.getInstance()

            override fun onAdRequested(adUnitId: String) {
                AdAnalytics.sink().onAdRequest(ctx, AdType.BANNER, adUnitId)
                events.logRequest(ctx, placementKey, adUnitId, AdType.BANNER)
            }

            override fun onAdLoaded(adUnitId: String, ad: BannerAd, latencyMs: Long) {
                AdAnalytics.sink().onAdLoaded(ctx, AdType.BANNER, adUnitId)
                events.logLoadSuccess(ctx, placementKey, adUnitId, AdType.BANNER, latencyMs)
            }

            override fun onAdFailedToLoad(adUnitId: String, error: LoadAdError, latencyMs: Long) {
                events.logLoadFailed(
                    ctx, placementKey, adUnitId, AdType.BANNER,
                    -1, "${error.code.name}: ${error.message ?: "load failed"}", latencyMs,
                )
            }

            override fun onAdImpression(adUnitId: String, ad: BannerAd) {
                AdAnalytics.sink().onAdImpression(
                    ctx,
                    com.adoreapps.ai.ads.event.AdImpressionEvent.Builder()
                        .setAdType(AdType.BANNER)
                        .setAdUnitId(adUnitId)
                        .build(),
                )
                events.logImpression(ctx, placementKey, adUnitId, AdType.BANNER)
                events.logShow(ctx, placementKey, adUnitId, AdType.BANNER)
            }

            override fun onAdClicked(adUnitId: String, ad: BannerAd) {
                AdAnalytics.sink().onAdClicked(ctx, AdType.BANNER, adUnitId)
                events.logClick(ctx, placementKey, adUnitId, AdType.BANNER)
            }

            override fun onAdPaid(adUnitId: String, ad: BannerAd, value: AdValue) {
                AdAnalytics.sink().onAdPaid(
                    ctx,
                    com.adoreapps.ai.ads.event.AdImpressionEvent.Builder()
                        .setAdType(AdType.BANNER)
                        .setAdUnitId(adUnitId)
                        .setValueMicros(value.valueMicros)
                        .setCurrencyCode(value.currencyCode)
                        .setPrecision(value.precisionType.name)
                        .build(),
                )
                events.logPaid(
                    ctx, placementKey, adUnitId, AdType.BANNER,
                    value.valueMicros, value.currencyCode, value.precisionType.name, null,
                )
            }

            override fun onAdWasted(adUnitId: String, ad: BannerAd, reason: String) {
                events.logWasted(
                    ctx, placementKey, adUnitId, AdType.BANNER,
                    if (reason == BannerRefreshView.WASTED_SCREEN_LEFT) FirebaseAnalyticsEvents.WastedReason.SCREEN_LEFT
                    else reason,
                )
            }
        }

    fun bindLifecycle(owner: LifecycleOwner, placementKey: String, container: FrameLayout) {
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onPause(owner: LifecycleOwner) {
                activeRefreshViews[container]?.pause()
            }

            override fun onResume(owner: LifecycleOwner) {
                activeRefreshViews[container]?.resume()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                activeRefreshViews.remove(container)?.let { runCatching { it.destroy() } }
                activeViews.remove(container)?.let { adView ->
                    (adView.parent as? ViewGroup)?.removeView(adView)
                    runCatching { adView.destroy() }
                        .onFailure { Log.w(TAG, "AdView.destroy failed", it) }
                }
                owner.lifecycle.removeObserver(this)
            }
        })
    }

    @JvmStatic
    fun pauseAll() {
        // Next-Gen AdView may not expose pause/resume yet; left as a hook
        // so the public surface matches legacy. No-op for now.
        Log.d(TAG, "pauseAll() — no-op on next-gen (no pause API exposed)")
    }

    @JvmStatic
    fun resumeAll() {
        Log.d(TAG, "resumeAll() — no-op on next-gen (no resume API exposed)")
    }

    @JvmStatic
    fun destroyAll() {
        activeViews.values.forEach { adView ->
            (adView.parent as? ViewGroup)?.removeView(adView)
            runCatching { adView.destroy() }
                .onFailure { Log.w(TAG, "AdView.destroy failed", it) }
        }
        activeViews.clear()
        activeRefreshViews.values.forEach { runCatching { it.destroy() } }
        activeRefreshViews.clear()
    }

    private fun mapToAdSize(activity: Activity, size: BannerSize): AdSize {
        val widthDp = adWidthDp(activity)
        return when (size) {
            BannerSize.BANNER -> AdSize.BANNER
            BannerSize.LARGE_BANNER -> AdSize.LARGE_BANNER
            BannerSize.MEDIUM_RECTANGLE -> AdSize.MEDIUM_RECTANGLE
            BannerSize.FULL_BANNER -> AdSize.FULL_BANNER
            BannerSize.LEADERBOARD -> AdSize.LEADERBOARD
            BannerSize.ADAPTIVE ->
                AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(activity, widthDp)
            BannerSize.INLINE_ADAPTIVE ->
                AdSize.getCurrentOrientationInlineAdaptiveBannerAdSize(activity, widthDp)
            BannerSize.ADAPTIVE_LARGE ->
                AdSize.getLargeAnchoredAdaptiveBannerAdSize(activity, widthDp)
        }
    }

    private fun adWidthDp(activity: Activity): Int {
        val dm: DisplayMetrics = activity.resources.displayMetrics
        return (dm.widthPixels / dm.density).toInt()
    }
}
