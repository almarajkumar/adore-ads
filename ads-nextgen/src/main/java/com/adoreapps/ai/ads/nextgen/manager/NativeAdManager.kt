package com.adoreapps.ai.ads.nextgen.manager

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.LayoutRes
import androidx.lifecycle.LifecycleOwner
import com.adoreapps.ai.ads.AdCallback
import com.adoreapps.ai.ads.AdoreAdsConfig
import com.adoreapps.ai.ads.PlacementConfig
import com.adoreapps.ai.ads.event.AdAnalytics
import com.adoreapps.ai.ads.event.AdImpressionEvent
import com.adoreapps.ai.ads.event.AdType
import com.adoreapps.ai.ads.nextgen.wrapper.ApAdError
import com.adoreapps.ai.ads.nextgen.wrapper.ApAdNative
import com.adoreapps.ai.ads.settings.AdConstants
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest

/**
 * Native ad manager (Next-Gen, AdMob-only).
 *
 * Surface mirrors the legacy `NativeAdManager` for the most common methods.
 *
 * Notes for next-gen:
 *  - The next-gen SDK does **not** ship a `NativeAdView` registration view.
 *    Asset binding is the consumer's responsibility — this manager provides
 *    a [NativeAdBinder] hook so apps can plug their own binding logic.
 *  - Auto-refresh, carousel, preload pool from the legacy module are not
 *    ported in this iteration. `setAutoRefreshEnabled(true)` and
 *    `showWithAutoRefresh(...)` log a warning and fall back to a single load.
 */
object NativeAdManager {

    private const val TAG = "AdoreAds-NG-Native"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val placements: MutableMap<String, PlacementConfig> = mutableMapOf()

    @Volatile private var useTestAdIds: Boolean = false
    @Volatile var autoRefreshEnabled: Boolean = false
        private set

    /** Plug-in binder — apps that want auto-binding can install one. */
    interface NativeAdBinder {
        /** Bind `nativeAd` to `inflatedAdView` (the view from the layout). */
        fun bind(nativeAd: NativeAd, inflatedAdView: View)
    }

    @Volatile private var binder: NativeAdBinder? = null

    @JvmStatic
    fun setBinder(binder: NativeAdBinder?) {
        this.binder = binder
    }

    @JvmStatic
    fun populateFromConfig(config: AdoreAdsConfig) {
        placements.clear()
        placements.putAll(config.nativePlacements)
        useTestAdIds = config.isUseTestAdIds
        Log.i(TAG, "Populated ${placements.size} native placement(s) | testIds=$useTestAdIds")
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
    fun setAutoRefreshEnabled(enabled: Boolean) {
        autoRefreshEnabled = enabled
        if (enabled) {
            Log.w(TAG, "Auto-refresh is not yet implemented for next-gen — flag stored only.")
        }
    }

    @JvmStatic
    fun isAutoRefreshEnabled(): Boolean = autoRefreshEnabled

    /** Load a native ad and pass the wrapper back via [callback]. */
    @JvmStatic
    fun load(activity: Activity, placementKey: String, callback: AdCallback) {
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Native placement '$placementKey' missing/disabled/empty")
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("Placement '$placementKey' not loadable"))
            }
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_NATIVE_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        loadWaterfall(activity, ids, 0, placementKey, callback)
    }

    /**
     * Load + show. Inflates `layoutId` into `container`, lets the registered
     * [NativeAdBinder] (if any) bind asset views, and replaces the optional
     * loading view (`shimmer`) on success.
     */
    @JvmStatic
    @JvmOverloads
    fun loadAndShow(
        activity: Activity,
        container: FrameLayout,
        shimmer: View?,
        @LayoutRes layoutId: Int,
        placementKey: String,
        externalCallback: AdCallback? = null,
    ) {
        load(
            activity,
            placementKey,
            object : AdCallback() {
                override fun onAdFailedToLoad(error: com.adoreapps.ai.ads.nextgen.wrapper.ApAdError) {
                    mainHandler.post {
                        container.removeAllViews()
                        container.visibility = View.GONE
                        shimmer?.visibility = View.GONE
                    }
                    externalCallback?.onAdFailedToLoad(error)
                }

                override fun onNativeAds(nativeAd: ApAdNative) {
                    mainHandler.post {
                        renderInto(activity, nativeAd, container, layoutId)
                        shimmer?.visibility = View.GONE
                    }
                    externalCallback?.onNativeAds(nativeAd)
                }
            },
        )
    }

    /**
     * Same call shape as legacy. Auto-refresh is not yet implemented in
     * next-gen — falls back to a single [loadAndShow].
     */
    @JvmStatic
    @JvmOverloads
    fun showWithAutoRefresh(
        activity: Activity,
        container: FrameLayout,
        shimmer: View?,
        @LayoutRes layoutId: Int,
        placementKey: String,
        tag: String,
        lifecycleOwner: LifecycleOwner? = null,
    ) {
        Log.d(TAG, "showWithAutoRefresh('$tag') — auto-refresh disabled in next-gen v1; loading once")
        loadAndShow(activity, container, shimmer, layoutId, placementKey)
    }

    /** Bind an already-loaded ad into `container` using `layoutId`. */
    @JvmStatic
    fun showNativeAd(
        activity: Activity,
        nativeAd: ApAdNative,
        container: FrameLayout,
        @LayoutRes layoutId: Int,
    ) {
        renderInto(activity, nativeAd, container, layoutId)
    }

    /** Stop auto-refresh — no-op in v1, kept for API parity. */
    @JvmStatic
    fun stopAutoRefresh(tag: String) { /* no-op */ }

    @JvmStatic
    fun stopAllAutoRefresh() { /* no-op */ }

    private fun loadWaterfall(
        activity: Activity,
        ids: List<String>,
        index: Int,
        placementKey: String,
        callback: AdCallback,
    ) {
        if (index >= ids.size) {
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("Native waterfall exhausted"))
            }
            return
        }
        val adUnitId = ids[index]
        val ctx = activity.applicationContext
        AdAnalytics.sink().onAdRequest(ctx, AdType.NATIVE, adUnitId)
        Log.d(TAG, "Loading native $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")

        val request = NativeAdRequest
            .Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE))
            .build()

        NativeAdLoader.load(
            request,
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.NATIVE, adUnitId)
                    // Next-gen fires adEventCallback on background threads —
                    // bounce user callbacks to main.
                    nativeAd.adEventCallback = object : NativeAdEventCallback {
                        override fun onAdShowedFullScreenContent() {}
                        override fun onAdDismissedFullScreenContent() {}
                        override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                            AdAnalytics.sink().onAdShowFailed(
                                ctx, AdType.NATIVE, adUnitId, error.message ?: "show failed"
                            )
                        }
                        override fun onAdImpression() {
                            AdAnalytics.sink().onAdImpression(
                                ctx,
                                AdImpressionEvent.Builder()
                                    .setAdType(AdType.NATIVE)
                                    .setAdUnitId(adUnitId)
                                    .build(),
                            )
                            mainHandler.post { callback.onAdImpression() }
                        }
                        override fun onAdClicked() {
                            AdAnalytics.sink().onAdClicked(ctx, AdType.NATIVE, adUnitId)
                            mainHandler.post { callback.onAdClicked() }
                        }
                    }
                    mainHandler.post {
                        callback.onAdLoaded()
                        callback.onNativeAds(ApAdNative(nativeAd))
                        callback.onNativeAds(ApAdNative(nativeAd), adUnitId)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w(TAG, "Native load failed for $adUnitId: ${adError.message}")
                    loadWaterfall(activity, ids, index + 1, placementKey, callback)
                }
            },
        )
    }

    private fun renderInto(
        activity: Activity,
        ad: ApAdNative,
        container: FrameLayout,
        @LayoutRes layoutId: Int,
    ) {
        val inflated = LayoutInflater.from(activity).inflate(layoutId, container, false)
        val b = binder
        if (b != null) {
            try {
                b.bind(ad.getNativeAd(), inflated)
            } catch (t: Throwable) {
                Log.e(TAG, "NativeAdBinder.bind threw", t)
            }
        } else {
            Log.w(TAG, "No NativeAdBinder registered — view inflated but assets not bound. " +
                "Call NativeAdManager.setBinder(...) to wire app-side binding.")
        }
        (inflated.parent as? ViewGroup)?.removeView(inflated)
        container.removeAllViews()
        container.visibility = View.VISIBLE
        container.addView(inflated)
    }
}
