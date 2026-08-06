package com.adoreapps.ai.ads.manager

import com.adoreapps.ai.ads.core.MobileAdsInitializer

import android.app.Activity
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.annotation.LayoutRes
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.viewpager2.widget.ViewPager2
import com.adoreapps.ai.ads.AdCallback
import com.adoreapps.ai.ads.R
import java.util.concurrent.ConcurrentHashMap
import com.adoreapps.ai.ads.AdoreAdsConfig
import com.adoreapps.ai.ads.PlacementConfig
import com.adoreapps.ai.ads.event.AdAnalytics
import com.adoreapps.ai.ads.event.AdImpressionEvent
import com.adoreapps.ai.ads.event.AdType
import com.adoreapps.ai.ads.billing.PurchaseManager
import com.adoreapps.ai.ads.consent.ConsentManager
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents
import com.adoreapps.ai.ads.interfaces.NativeShowCallback
import com.adoreapps.ai.ads.settings.AdSettingsStore
import com.adoreapps.ai.ads.wrapper.ApAdError
import com.adoreapps.ai.ads.wrapper.ApAdNative
import com.adoreapps.ai.ads.settings.AdConstants
import com.adoreapps.ai.ads.settings.AdUnitsConfig
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoader
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdLoaderCallback
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.VideoOptions
import com.google.android.libraries.ads.mobile.sdk.common.VideoController
import com.facebook.shimmer.ShimmerFrameLayout
import java.util.Collections
import java.util.WeakHashMap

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

    @JvmStatic
    fun getInstance(): NativeAdManager = this

    const val NATIVE_SPLASH = "ad_native_splash_config"
    const val NATIVE_SPLASH_FULL = "ad_native_splash_full_config"
    const val LANGUAGE_ONE_NATIVE_AD = "ad_native_lfo1_config"
    const val LANGUAGE_TWO_NATIVE_AD = "ad_native_lfo2_config"
    const val OB_ONE_NATIVE_AD = "ad_native_ob1_config"
    const val OB_TWO_NATIVE_AD = "ad_native_ob2_config"
    const val OB_THREE_NATIVE_AD = "ad_native_ob3_config"
    const val OB_FOUR_NATIVE_AD = "ad_native_ob4_config"
    const val NATIVE_ASK = "ad_native_ask_config"
    const val NATIVE_OLD_ONB1 = "ad_native_old_onb1_config"
    const val NATIVE_HOME = "ad_native_home_config"
    const val NATIVE_CATEGORY = "ad_native_category_config"
    const val NATIVE_STORE = "ad_native_store_config"
    const val NATIVE_FACE_SWAP = "ad_native_face_swap_config"
    const val NATIVE_FILTER = "ad_native_filter_config"
    const val NATIVE_TEMPLATE = "ad_native_template_config"
    const val NATIVE_GALLERY = "ad_native_gallery_config"
    const val NATIVE_SHARE = "ad_native_share_config"
    const val NATIVE_EXIT = "ad_native_exit_config"
    const val NATIVE_EDIT = "ad_native_edit_config"
    const val NATIVE_CROP = "ad_native_crop_config"
    const val NATIVE_POPUP_BACK_EDIT = "ad_native_popup_back_edit_config"
    const val NATIVE_POPUP_BACK_SHARE = "ad_native_popup_back_share_config"
    const val NATIVE_GENERATE_CROP = "ad_native_generate_crop_config"
    const val NATIVE_GENERATE_PROCESSING = "ad_native_generate_processing_config"
    const val NATIVE_GENERATE_BACK = "ad_native_generate_back_config"
    const val NATIVE_REASON_UNINSTALL = "ad_native_reason_uninstall_config"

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

    // Per-placement preload cache (single freshest ad per placement, TTL-bounded).
    private class PreloadHolder(val ad: NativeAd, val loadedAtMs: Long = System.currentTimeMillis())
    private val preloadCache = ConcurrentHashMap<String, PreloadHolder>()

    // The currently-rendered native per container. Used to destroy the OUTGOING ad when a new
    // one replaces it (auto-refresh / rebind) so its resources aren't leaked — the next-gen SDK
    // requires an explicit Ad.destroy(). Weak keys so a gone container doesn't pin the map.
    private val renderedAdByContainer = Collections.synchronizedMap(WeakHashMap<FrameLayout, NativeAd>())
    // Whether the native currently in a container is playing video — auto-refresh defers while true
    // so a playing video ad isn't cut off (Google guidance: let video complete before refreshing).
    private val videoPlayingByContainer = Collections.synchronizedMap(WeakHashMap<FrameLayout, Boolean>())
    // Applied to every native request so video creatives start muted (policy + UX).
    private val nativeVideoOptions = VideoOptions.Builder().setStartMuted(true).build()

    /**
     * Builds the native request for [placementKey], applying that placement's media aspect
     * ratio when it opts in via `is_set_aspect_ratio`.
     *
     * <p>Every native load goes through here so the three call sites (preload, carousel,
     * waterfall) can't drift apart — before this, each built its own [NativeAdRequest] inline
     * and a new option had to be added in three places.
     *
     * <p>Off by default, and deliberately so: constraining the ratio tells the auction to
     * exclude creatives that don't match, which costs fill. Only worth it where the slot's
     * shape would otherwise letterbox badly.
     */
    private fun buildNativeRequest(
        adUnitId: String,
        placementKey: String,
        overrideRatio: String? = null,
    ): NativeAdRequest {
        val builder = NativeAdRequest.Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE))
            .setVideoOptions(nativeVideoOptions)
        // Per-call override wins over the placement setting. The caller knows which layout it is
        // about to render into; the placement only knows what was configured at startup, which
        // cannot track a layout chosen at runtime.
        val placement = placements[placementKey]
        val token = when {
            !overrideRatio.isNullOrBlank() -> overrideRatio
            placement != null && placement.isSetAspectRatio -> placement.mediaAspectRatio
            else -> null
        }
        val ratio = mediaAspectRatioOf(token)
        // ANY is the SDK default, so only call the setter when something narrower was asked for.
        if (ratio != NativeAd.NativeMediaAspectRatio.ANY) {
            builder.setMediaAspectRatio(ratio)
            Log.d("AdsDebug", "[native-request] $placementKey aspectRatio=$ratio unit=$adUnitId")
        }
        return builder.build()
    }

    /** Maps a PlacementConfig token to the SDK enum; anything unrecognised means no constraint. */
    private fun mediaAspectRatioOf(token: String?): NativeAd.NativeMediaAspectRatio =
        when (token?.trim()?.lowercase()) {
            PlacementConfig.MEDIA_ASPECT_LANDSCAPE -> NativeAd.NativeMediaAspectRatio.LANDSCAPE
            PlacementConfig.MEDIA_ASPECT_PORTRAIT -> NativeAd.NativeMediaAspectRatio.PORTRAIT
            PlacementConfig.MEDIA_ASPECT_SQUARE -> NativeAd.NativeMediaAspectRatio.SQUARE
            else -> NativeAd.NativeMediaAspectRatio.ANY
        }

    /** Destroy + forget the native rendered into [container] (on teardown). */
    private fun destroyRenderedAd(container: FrameLayout) {
        renderedAdByContainer.remove(container)?.let { runCatching { it.destroy() } }
        videoPlayingByContainer.remove(container)
    }

    // Per-tag auto-refresh sessions.
    private class RefreshSession(val intervalMs: Long) {
        @Volatile var stopped = false
        var runnable: Runnable? = null
    }
    private val refreshSessions = ConcurrentHashMap<String, RefreshSession>()

    /**
     * Minimum on-screen fraction of a native container required before we (re)request
     * an ad for it. AdMob only counts an impression once an ad is >=50% visible for
     * >=1s, so requesting/refreshing an off-screen native (below the fold, on a
     * non-current pager page, or in a hidden tab) just burns fills with no impression
     * and drags the show-rate down.
     */
    private const val MIN_VISIBLE_FRACTION_FOR_REQUEST = 0.5f

    /** True when [v] is VISIBLE, shown, and at least [minFraction] of its height is on screen. */
    private fun isContainerViewable(v: View, minFraction: Float): Boolean {
        if (v.visibility != View.VISIBLE || !v.isShown) return false
        val h = v.height
        if (h <= 0) return false
        val r = Rect()
        if (!v.getLocalVisibleRect(r)) return false
        return (r.height().toFloat() / h.toFloat()) >= minFraction
    }

    /**
     * Run [action] once [container] is at least 50% on screen.
     *
     * - If it's already viewable, runs immediately.
     * - If it isn't yet laid out (height 0) we also run immediately — visibility can't
     *   be judged pre-layout, and this preserves the historical immediate-load behaviour
     *   for ordinary always-visible containers (no regression).
     * - Otherwise (laid out but off-screen — e.g. a preloaded ViewPager page) the request
     *   is deferred behind a self-removing viewability watcher, so the ad is only requested
     *   when the container actually scrolls/animates on screen. The watcher also detaches
     *   on [lifecycleOwner] destroy to avoid leaks.
     */
    private fun runWhenViewable(
        container: FrameLayout,
        lifecycleOwner: LifecycleOwner?,
        action: () -> Unit,
    ) {
        val laidOut = container.isAttachedToWindow && container.height > 0
        if (!laidOut || isContainerViewable(container, MIN_VISIBLE_FRACTION_FOR_REQUEST)) {
            action(); return
        }
        val vto = container.viewTreeObserver
        var fired = false
        var scroll: ViewTreeObserver.OnScrollChangedListener? = null
        var layout: ViewTreeObserver.OnGlobalLayoutListener? = null
        fun detach() {
            val o = if (container.viewTreeObserver.isAlive) container.viewTreeObserver else vto
            if (o.isAlive) {
                scroll?.let { o.removeOnScrollChangedListener(it) }
                layout?.let { o.removeOnGlobalLayoutListener(it) }
            }
        }
        fun maybeFire() {
            if (fired) return
            if (isContainerViewable(container, MIN_VISIBLE_FRACTION_FOR_REQUEST)) {
                fired = true
                detach()
                action()
            }
        }
        scroll = ViewTreeObserver.OnScrollChangedListener { maybeFire() }
        layout = ViewTreeObserver.OnGlobalLayoutListener { maybeFire() }
        vto.addOnScrollChangedListener(scroll)
        vto.addOnGlobalLayoutListener(layout)
        lifecycleOwner?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                if (!fired) detach()
                owner.lifecycle.removeObserver(this)
            }
        })
    }

    @JvmStatic
    fun setBinder(binder: NativeAdBinder?) {
        this.binder = binder
    }

    private fun cachedFresh(placementKey: String): NativeAd? {
        val h = preloadCache[placementKey] ?: return null
        if (System.currentTimeMillis() - h.loadedAtMs > AdConstants.AD_EXPIRY_MS) {
            preloadCache.remove(placementKey)
            runCatching { h.ad.destroy() }   // expired + unused — release its resources
            return null
        }
        return h.ad
    }

    @JvmStatic
    fun populateFromConfig(config: AdoreAdsConfig) {
        placements.clear()
        placements.putAll(config.nativePlacements)
        useTestAdIds = config.isUseTestAdIds
        Log.i(TAG, "Populated ${placements.size} native placement(s) | testIds=$useTestAdIds")
    }

    /**
     * Register or replace a placement at runtime.
     *
     * Also mirrors into the source [AdoreAdsConfig.nativePlacements] map so subsequent
     * [populateFromConfig] calls (e.g. after [com.adoreapps.ai.ads.AdoreAds.applyRemoteConfig])
     * don't silently revert the override back to the bundled-JSON value.
     */
    @JvmStatic
    fun addPlacement(key: String, config: PlacementConfig) {
        placements[key] = config
        mirrorIntoSourceConfig(key, config)
    }

    private fun mirrorIntoSourceConfig(key: String, config: PlacementConfig) {
        try {
            val src = com.adoreapps.ai.ads.AdoreAds.getInstance().getConfig()?.nativePlacements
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

    /** Legacy-compatible: resolve a placement to its ad-unit list as [AdUnitsConfig]. */
    @JvmStatic
    fun getNativeAdConfig(placementKey: String): AdUnitsConfig? {
        val pc = placements[placementKey] ?: return null
        return AdUnitsConfig(ArrayList(pc.adUnitIds), pc.viewEventName, pc.clickEventName)
    }

    /** Low-level waterfall over explicit ad unit IDs (used by AdsMobileAdsManager shim). */
    @JvmStatic
    fun loadByAdUnitIds(activity: Activity, ids: List<String>, callback: AdCallback) =
        loadWaterfall(activity, ids, 0, "NATIVE_DIRECT", callback)

    /** Render a raw next-gen [NativeAd] into [container] via the registered binder. */
    @JvmStatic
    fun showNativeAd(activity: Activity, nativeAd: NativeAd, container: FrameLayout, @LayoutRes layoutId: Int) =
        renderInto(activity, ApAdNative(nativeAd), container, layoutId)

    /** Alias for [load] — mirrors the legacy `reload(...)` entry point. */
    @JvmStatic
    fun reload(activity: Activity, placementKey: String, callback: AdCallback) =
        load(activity, placementKey, callback)

    @JvmStatic
    fun setAutoRefreshEnabled(enabled: Boolean) {
        autoRefreshEnabled = enabled
    }

    @JvmStatic
    fun isAutoRefreshEnabled(): Boolean = autoRefreshEnabled

    // =========================================================
    // PRELOAD CACHE
    // =========================================================

    /** Preload one native ad for each placement key into the cache. */
    @JvmStatic
    fun preloadMultiple(activity: Activity, placementKeys: List<String>) {
        Log.d("AdsDebug", "[preload-native] preloadMultiple(${placementKeys.size}) keys=$placementKeys")
        for (key in placementKeys) preloadOne(activity, key)
    }

    /** Same as [preloadMultiple] but spaces requests out by [delayMs] each. */
    @JvmStatic
    fun preloadMultipleStaggered(activity: Activity, placementKeys: List<String>, delayMs: Long) {
        Log.d("AdsDebug", "[preload-native] preloadMultipleStaggered(${placementKeys.size} keys, stagger=${delayMs}ms) keys=$placementKeys")
        var i = 0L
        for (key in placementKeys) {
            mainHandler.postDelayed({ preloadOne(activity, key) }, i * delayMs)
            i++
        }
    }

    /** Drop any cached ad for [placementKey]. */
    @JvmStatic
    fun clear(placementKey: String) {
        preloadCache.remove(placementKey)?.let { runCatching { it.ad.destroy() } }
    }

    private fun preloadOne(activity: Activity, placementKey: String) {
        if (cachedFresh(placementKey) != null) {
            Log.d("AdsDebug", "[preload-native] $placementKey skip — fresh in cache")
            return
        }
        if (PurchaseManager.getInstance().isPurchased) {
            Log.d("AdsDebug", "[preload-native] $placementKey skip — premium"); return
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            Log.d("AdsDebug", "[preload-native] $placementKey skip — no consent"); return
        }
        val placement = placements[placementKey] ?: run {
            Log.d("AdsDebug", "[preload-native] $placementKey skip — unregistered"); return
        }
        if (!placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.d("AdsDebug", "[preload-native] $placementKey skip — disabled/empty"); return
        }
        val adUnitId = if (useTestAdIds) AdConstants.TEST_NATIVE_AD_ID else placement.adUnitIds.first()
        Log.d("AdsDebug", "[preload-native] $placementKey START unit=$adUnitId")
        val ctx = activity.applicationContext
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.NATIVE)
        MobileAdsInitializer.runWhenReady {
        NativeAdLoader.load(
            buildNativeRequest(adUnitId, placementKey),
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    preloadCache[placementKey] = PreloadHolder(nativeAd)
                    Log.d("AdsDebug", "[preload-native] $placementKey LOADED unit=$adUnitId")
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(ctx, placementKey, adUnitId, AdType.NATIVE, 0)
                }
                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w("AdsDebug", "[preload-native] $placementKey FAILED unit=$adUnitId: ${adError.code.name}: ${adError.message}")
                }
            },
        )
        }
    }

    /**
     * Load a native ad and pass the wrapper back via [callback].
     *
     * @param aspectRatio optional media aspect ratio for THIS request —
     *   `any` / `landscape` / `portrait` / `square` (see `PlacementConfig.MEDIA_ASPECT_*`).
     *   Null (the default) falls back to the placement's own setting, then to unconstrained.
     *   Pass it when the caller picks its ad layout at runtime, since the placement config is
     *   fixed at startup and cannot know which layout will be rendered.
     */
    @JvmStatic
    @JvmOverloads
    fun load(
        activity: Activity,
        placementKey: String,
        callback: AdCallback,
        aspectRatio: String? = null,
    ) {
        val ctx = activity.applicationContext
        // Premium gate — paid users get no native ad.
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(ctx, placementKey, AdType.NATIVE, "premium")
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("premium"))
            }
            return
        }
        // Consent gate — no UMP consent means no request.
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(ctx, placementKey, AdType.NATIVE, "no_consent")
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("no_consent"))
            }
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Native placement '$placementKey' missing/disabled/empty")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(ctx, placementKey, AdType.NATIVE, "no_placement")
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
        // Serve from preload cache if a fresh ad is available (consume + re-warm).
        cachedFresh(placementKey)?.let { cached ->
            preloadCache.remove(placementKey)
            FirebaseAnalyticsEvents.getInstance()
                .logCacheHit(ctx, placementKey, ids.firstOrNull() ?: "", AdType.NATIVE)
            mainHandler.post {
                callback.onAdLoaded()
                callback.onNativeAds(ApAdNative(cached))
                callback.onNativeAds(ApAdNative(cached), ids.firstOrNull() ?: "")
            }
            preloadOne(activity, placementKey) // background re-warm
            return
        }
        loadWaterfall(activity, ids, 0, placementKey, callback, aspectRatio)
    }

    /**
     * Show + start the shimmer placeholder. The SDK owns show/hide + start/stop so every
     * placement animates consistently regardless of the layout's `shimmer_auto_start` or
     * any app-side visibility toggling. [shimmer] is a `View?` — usually a [ShimmerFrameLayout].
     */
    private fun showShimmer(shimmer: View?) {
        if (shimmer == null) return
        shimmer.visibility = View.VISIBLE
        (shimmer as? ShimmerFrameLayout)?.startShimmer()
    }

    /** Stop + hide the shimmer placeholder (once the ad is available or the load failed). */
    private fun hideShimmer(shimmer: View?) {
        if (shimmer == null) return
        (shimmer as? ShimmerFrameLayout)?.stopShimmer()
        shimmer.visibility = View.GONE
    }

    /**
     * Load + show. Inflates `layoutId` into `container`, lets the registered
     * [NativeAdBinder] (if any) bind asset views. Shows the shimmer while loading and
     * hides it once the ad is available (or the load fails). The auto-refresh path passes
     * `shimmer = null` so the current ad stays on screen until the refreshed one lands.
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
        aspectRatio: String? = null,
    ) {
        showShimmer(shimmer)
        load(
            activity,
            placementKey,
            object : AdCallback() {
                override fun onAdFailedToLoad(error: com.adoreapps.ai.ads.wrapper.ApAdError) {
                    mainHandler.post {
                        container.removeAllViews()
                        container.visibility = View.GONE
                        hideShimmer(shimmer)
                    }
                    externalCallback?.onAdFailedToLoad(error)
                }

                override fun onNativeAds(nativeAd: ApAdNative) {
                    mainHandler.post {
                        renderInto(activity, nativeAd, container, layoutId)
                        hideShimmer(shimmer)
                    }
                    externalCallback?.onNativeAds(nativeAd)
                }
            },
            aspectRatio,
        )
    }

    /**
     * Load + show, then periodically reload + re-render at the configured
     * native refresh interval (`AdSettingsStore "native_refresh_interval"`,
     * seconds; default 20). Refreshing only runs while [autoRefreshEnabled] is
     * true. Tied to [tag]; cancel via [stopAutoRefresh]. If a [lifecycleOwner]
     * is supplied, refresh stops automatically on its destroy.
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
        aspectRatio: String? = null,
    ) {
        val pc = placements[placementKey]
        Log.d("AdsDebug", "[native] showWithAutoRefresh(key=$placementKey, tag=$tag) " +
            "isCarousel=${pc?.isCarousel == true} | enabled=${pc?.isEnabled} | units=${pc?.adUnitIds?.size}")
        // Carousel placements: route to showCarousel automatically (matches legacy).
        if (pc?.isCarousel == true) {
            Log.d("AdsDebug", "[native] -> routing $placementKey to showCarousel")
            // Keep the shimmer up while the carousel does its parallel load; showCarousel
            // hides it once the pager is populated (or on empty / failure).
            showShimmer(shimmer)
            showCarousel(activity, container, layoutId, placementKey, tag, lifecycleOwner, shimmer)
            return
        }
        stopAutoRefresh(tag)
        // Start the shimmer now so it animates through the viewability wait + load.
        showShimmer(shimmer)
        runWhenViewable(container, lifecycleOwner) {
            loadAndShow(activity, container, shimmer, layoutId, placementKey, null, aspectRatio)
        }

        if (!autoRefreshEnabled) return
        val intervalSec = AdSettingsStore.getInstance(activity.applicationContext)
            .getLong("native_refresh_interval", 20L)
        val session = RefreshSession(intervalSec.coerceAtLeast(10) * 1000L)
        refreshSessions[tag] = session
        val runnable = object : Runnable {
            override fun run() {
                if (session.stopped) return
                if (!activity.isFinishing && !activity.isDestroyed) {
                    // Only re-request when the container is at least 50% on screen —
                    // refreshing an off-screen native burns fills with no impression.
                    if (videoPlayingByContainer[container] == true) {
                        Log.d("AdsDebug", "[native] refresh skipped — video playing (tag=$tag)")
                    } else if (isContainerViewable(container, MIN_VISIBLE_FRACTION_FOR_REQUEST)) {
                        // Re-render without the shimmer on refreshes.
                        loadAndShow(activity, container, null, layoutId, placementKey, null, aspectRatio)
                    } else {
                        Log.d("AdsDebug", "[native] refresh skipped — container <50% visible (tag=$tag)")
                    }
                }
                if (!session.stopped) mainHandler.postDelayed(this, session.intervalMs)
            }
        }
        session.runnable = runnable
        mainHandler.postDelayed(runnable, session.intervalMs)

        lifecycleOwner?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                stopAutoRefresh(tag)
                destroyRenderedAd(container)
                owner.lifecycle.removeObserver(this)
            }
        })
    }

    /**
     * [showWithAutoRefresh] variant with a [NativeShowCallback] outcome hook:
     * `onAdShown()` fires when an ad (placement floor or default-pool fallback)
     * renders; `onAdNotAvailable()` fires when every path fails and the
     * container is hidden — letting the host swap in alternative content.
     *
     * NOTE @JvmOverloads is required here, not optional. Without it Java only sees the full
     * 9-arg form, and an existing 8-arg call ending in a NativeShowCallback binds instead to the
     * OTHER overload's generated 8-arg form (…, LifecycleOwner, String aspectRatio) and fails to
     * compile. With it, both 8-arg forms exist and Java resolves them by the last argument type.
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
        lifecycleOwner: LifecycleOwner?,
        showCallback: NativeShowCallback?,
        aspectRatio: String? = null,
    ) {
        val pc8 = placements[placementKey]
        Log.d("AdsDebug", "[native] showWithAutoRefresh+callback(key=$placementKey, tag=$tag) " +
            "isCarousel=${pc8?.isCarousel == true} | enabled=${pc8?.isEnabled} | units=${pc8?.adUnitIds?.size}")
        // Carousel placements: route to showCarousel automatically (matches legacy).
        if (pc8?.isCarousel == true) {
            Log.d("AdsDebug", "[native] -> routing $placementKey to showCarousel (callback variant)")
            // Keep the shimmer up while the carousel loads; showCarousel hides it when done.
            showShimmer(shimmer)
            showCarousel(activity, container, layoutId, placementKey, tag, lifecycleOwner, shimmer)
            // Fire onAdShown best-effort once carousel population is in motion;
            // showCarousel itself logs ad_show on success.
            showCallback?.onAdShown()
            return
        }
        stopAutoRefresh(tag)
        // Start the shimmer now so it animates through the viewability wait + load.
        showShimmer(shimmer)
        runWhenViewable(container, lifecycleOwner) {
            load(activity, placementKey, object : AdCallback() {
                override fun onNativeAds(nativeAd: ApAdNative) {
                    mainHandler.post {
                        renderInto(activity, nativeAd, container, layoutId)
                        hideShimmer(shimmer)
                        showCallback?.onAdShown()
                    }
                }
                override fun onAdFailedToLoad(error: com.adoreapps.ai.ads.wrapper.ApAdError) {
                    mainHandler.post {
                        container.removeAllViews()
                        container.visibility = View.GONE
                        hideShimmer(shimmer)
                        showCallback?.onAdNotAvailable()
                    }
                }
            }, aspectRatio)
        }

        if (!autoRefreshEnabled) return
        val intervalSec = AdSettingsStore.getInstance(activity.applicationContext)
            .getLong("native_refresh_interval", 20L)
        val session = RefreshSession(intervalSec.coerceAtLeast(10) * 1000L)
        refreshSessions[tag] = session
        val runnable = object : Runnable {
            override fun run() {
                if (session.stopped) return
                if (!activity.isFinishing && !activity.isDestroyed) {
                    // Only re-request when the container is at least 50% on screen.
                    if (videoPlayingByContainer[container] == true) {
                        Log.d("AdsDebug", "[native] refresh skipped — video playing (tag=$tag)")
                    } else if (isContainerViewable(container, MIN_VISIBLE_FRACTION_FOR_REQUEST)) {
                        loadAndShow(activity, container, null, layoutId, placementKey)
                    } else {
                        Log.d("AdsDebug", "[native] refresh skipped — container <50% visible (tag=$tag)")
                    }
                }
                if (!session.stopped) mainHandler.postDelayed(this, session.intervalMs)
            }
        }
        session.runnable = runnable
        mainHandler.postDelayed(runnable, session.intervalMs)
        lifecycleOwner?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                stopAutoRefresh(tag)
                destroyRenderedAd(container)
                owner.lifecycle.removeObserver(this)
            }
        })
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

    /** Stop the auto-refresh loop bound to [tag]. */
    @JvmStatic
    fun stopAutoRefresh(tag: String) {
        refreshSessions.remove(tag)?.let { session ->
            session.stopped = true
            session.runnable?.let { mainHandler.removeCallbacks(it) }
        }
    }

    @JvmStatic
    fun stopAllAutoRefresh() {
        for (tag in refreshSessions.keys.toList()) stopAutoRefresh(tag)
    }

    // =========================================================
    // CAROUSEL
    // =========================================================

    private class CarouselSession(
        val pager: ViewPager2,
        val adapter: NativeAdCarouselAdapter,
        val intervalMs: Long,
    ) {
        @Volatile var stopped = false
        var slideRunnable: Runnable? = null
        @Volatile var isDefault = false                    // true while the default-pool ad is showing
        val shownAtMs: Long = System.currentTimeMillis()   // when this content went on screen
    }

    private val carouselSessions = ConcurrentHashMap<String, CarouselSession>()

    // Carousel: if ALL real ad units fail, retry the whole load with backoff before giving up.
    private const val CAROUSEL_MAX_RETRIES = 2
    private const val CAROUSEL_RETRY_BASE_MS = 4000L   // 4s, then 8s
    // Hold the default ad on screen at least this long before the real ads replace it, so a fast
    // real-ad load still lets the default register a valid (viewable) impression.
    private const val MIN_DEFAULT_DISPLAY_MS = 1200L

    /**
     * Load the placement's native ad units and display them as an auto-sliding
     * (optionally circular) carousel inside [container]. Requires a registered
     * [NativeAdBinder] to bind asset views. Premium/consent gated.
     */
    @JvmStatic
    @JvmOverloads
    fun showCarousel(
        activity: Activity,
        container: FrameLayout,
        @LayoutRes adLayoutId: Int,
        placementKey: String,
        tag: String,
        lifecycleOwner: LifecycleOwner? = null,
        shimmer: View? = null,
    ) {
        val ctx = activity.applicationContext
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(ctx, placementKey, AdType.NATIVE, "premium")
            hideShimmer(shimmer)
            container.visibility = View.GONE
            return
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(ctx, placementKey, AdType.NATIVE, "no_consent")
            hideShimmer(shimmer)
            container.visibility = View.GONE
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(ctx, placementKey, AdType.NATIVE, "no_placement")
            hideShimmer(shimmer)
            container.visibility = View.GONE
            return
        }
        stopCarousel(tag)
        val ids = if (useTestAdIds) listOf(AdConstants.TEST_NATIVE_AD_ID) else placement.adUnitIds.distinct()
        Log.d("AdsDebug", "[carousel] showCarousel(key=$placementKey, tag=$tag) " +
            "units=${ids.size} circular=${placement.isCarouselCircular} " +
            "interval=${placement.carouselSlideIntervalSeconds}s testIds=$useTestAdIds")

        // Default-first: show a default-pool native immediately (first position) so the slot is
        // never blank, then load the real carousel ads in the background and replace when ready.
        val defaultAd = DefaultAdPool.consumeDefaultNativeAd(activity)?.ads
        if (defaultAd != null) {
            Log.d("AdsDebug", "[carousel] $placementKey default-first — showing default native while real ads load")
            buildCarousel(activity, container, adLayoutId, listOf(defaultAd), placement, placementKey, tag, lifecycleOwner, shimmer, true)
        } else {
            showShimmer(shimmer)
        }

        loadCarouselWithRetry(activity, container, adLayoutId, placement, placementKey, ids, tag, lifecycleOwner, shimmer, 0)
    }

    /** Build (or rebuild) the carousel pager for [ads] and start auto-slide. Destroys any prior. */
    private fun buildCarousel(
        activity: Activity,
        container: FrameLayout,
        @LayoutRes adLayoutId: Int,
        ads: List<NativeAd>,
        placement: PlacementConfig,
        placementKey: String,
        tag: String,
        lifecycleOwner: LifecycleOwner?,
        shimmer: View?,
        isDefault: Boolean,
    ) {
        val ctx = activity.applicationContext
        stopCarousel(tag)   // tears down + destroys any previous carousel ads (e.g. the default)
        hideShimmer(shimmer)
        val pagerView = LayoutInflater.from(activity)
            .inflate(R.layout.adore_native_carousel, container, false)
        val pager = pagerView.findViewById<ViewPager2>(R.id.ad_carousel_pager)
        val adapter = NativeAdCarouselAdapter(adLayoutId, binder)
        adapter.setCircular(placement.isCarouselCircular)
        pager.adapter = adapter
        adapter.setAds(ads)
        if (adapter.isCircular() && ads.size > 1) {
            pager.setCurrentItem(adapter.getStartPosition(), false)
        }
        container.removeAllViews()
        container.addView(pagerView)
        container.visibility = View.VISIBLE
        FirebaseAnalyticsEvents.getInstance()
            .logShow(ctx, placementKey, placement.adUnitIds.firstOrNull() ?: "", AdType.NATIVE)
        val intervalMs = placement.carouselSlideIntervalSeconds.coerceAtLeast(2) * 1000L
        val session = CarouselSession(pager, adapter, intervalMs)
        session.isDefault = isDefault
        carouselSessions[tag] = session
        Log.d("AdsDebug", "[carousel] populated $placementKey (size=${ads.size}, default=$isDefault) intervalMs=$intervalMs")
        if (ads.size > 1) startSliding(tag, session)
        lifecycleOwner?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                stopCarousel(tag)
                owner.lifecycle.removeObserver(this)
            }
        })
    }

    /**
     * Smoothly swap the default carousel ad for the real ads IN PLACE — reuses the existing
     * ViewPager2 + adapter with a quick fade instead of tearing down and rebuilding the view.
     * The default ad is destroyed by [NativeAdCarouselAdapter.setAds]. Falls back to a fresh build
     * if the session is gone (e.g. screen left).
     */
    private fun upgradeCarousel(
        activity: Activity,
        container: FrameLayout,
        @LayoutRes adLayoutId: Int,
        ads: List<NativeAd>,
        placement: PlacementConfig,
        placementKey: String,
        tag: String,
        lifecycleOwner: LifecycleOwner?,
    ) {
        val old = carouselSessions[tag]
        if (old == null) {
            buildCarousel(activity, container, adLayoutId, ads, placement, placementKey, tag, lifecycleOwner, null, false)
            return
        }
        val ctx = activity.applicationContext
        // Stop the default's slider (if any) before swapping.
        old.stopped = true
        old.slideRunnable?.let { mainHandler.removeCallbacks(it) }
        val pager = old.pager
        val adapter = old.adapter
        // Swap the data in place (destroys the default ad), then fade the real content in.
        pager.animate().cancel()
        adapter.setAds(ads)
        if (adapter.isCircular() && ads.size > 1) {
            pager.setCurrentItem(adapter.getStartPosition(), false)
        }
        pager.alpha = 0f
        pager.animate().alpha(1f).setDuration(250).start()
        FirebaseAnalyticsEvents.getInstance()
            .logShow(ctx, placementKey, placement.adUnitIds.firstOrNull() ?: "", AdType.NATIVE)
        // Fresh session (isDefault=false) so the real ads get their own slider.
        val session = CarouselSession(pager, adapter, old.intervalMs)
        carouselSessions[tag] = session
        Log.d("AdsDebug", "[carousel] $placementKey upgraded default -> ${ads.size} real ad(s)")
        if (ads.size > 1) startSliding(tag, session)
    }

    /**
     * Load the real carousel ads; replace the default/shimmer when they arrive. If ALL units fail,
     * retry the whole load with backoff up to [CAROUSEL_MAX_RETRIES]. On final failure, keep the
     * default ad if one is showing, otherwise hide the slot.
     */
    private fun loadCarouselWithRetry(
        activity: Activity,
        container: FrameLayout,
        @LayoutRes adLayoutId: Int,
        placement: PlacementConfig,
        placementKey: String,
        ids: List<String>,
        tag: String,
        lifecycleOwner: LifecycleOwner?,
        shimmer: View?,
        attempt: Int,
    ) {
        loadCarouselAds(activity.applicationContext, placementKey, ids) { loaded ->
            mainHandler.post {
                if (activity.isFinishing || activity.isDestroyed) {
                    for (ad in loaded) runCatching { ad.destroy() }   // screen gone — release fills
                    return@post
                }
                if (loaded.isNotEmpty()) {
                    Log.d("AdsDebug", "[carousel] $placementKey real ads ready (${loaded.size})")
                    val existing = carouselSessions[tag]
                    if (existing != null && existing.isDefault) {
                        // A default is showing — upgrade it in place, but not before it has had its
                        // minimum on-screen time (so a fast load still gives it a valid impression).
                        val remaining = MIN_DEFAULT_DISPLAY_MS - (System.currentTimeMillis() - existing.shownAtMs)
                        if (remaining > 0) {
                            Log.d("AdsDebug", "[carousel] $placementKey holding default ${remaining}ms before upgrade")
                            mainHandler.postDelayed({
                                if (activity.isFinishing || activity.isDestroyed) {
                                    for (ad in loaded) runCatching { ad.destroy() }
                                } else {
                                    upgradeCarousel(activity, container, adLayoutId, loaded, placement, placementKey, tag, lifecycleOwner)
                                }
                            }, remaining)
                        } else {
                            upgradeCarousel(activity, container, adLayoutId, loaded, placement, placementKey, tag, lifecycleOwner)
                        }
                    } else {
                        // No default was shown (shimmer path) — build fresh.
                        buildCarousel(activity, container, adLayoutId, loaded, placement, placementKey, tag, lifecycleOwner, shimmer, false)
                    }
                } else if (attempt < CAROUSEL_MAX_RETRIES) {
                    val delayMs = CAROUSEL_RETRY_BASE_MS shl attempt   // 4s, then 8s
                    Log.w("AdsDebug", "[carousel] $placementKey all failed — retry ${attempt + 1}/$CAROUSEL_MAX_RETRIES in ${delayMs}ms")
                    mainHandler.postDelayed({
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            loadCarouselWithRetry(activity, container, adLayoutId, placement, placementKey, ids, tag, lifecycleOwner, shimmer, attempt + 1)
                        }
                    }, delayMs)
                } else {
                    Log.w("AdsDebug", "[carousel] $placementKey all failed after retries")
                    // Keep the default ad if one is showing; otherwise hide the empty slot.
                    if (carouselSessions[tag] == null) {
                        hideShimmer(shimmer)
                        container.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun startSliding(tag: String, session: CarouselSession) {
        val runnable = object : Runnable {
            override fun run() {
                if (session.stopped) return
                val count = session.adapter.getAdsCount()
                if (count > 1) {
                    val next = session.pager.currentItem + 1
                    Log.d("AdsDebug", "[carousel] tag=$tag slide -> page=$next (real=${next % count})")
                    session.pager.setCurrentItem(next, true)
                }
                if (!session.stopped) mainHandler.postDelayed(this, session.intervalMs)
            }
        }
        session.slideRunnable = runnable
        mainHandler.postDelayed(runnable, session.intervalMs)
    }

    /** Load each ad unit id once; invoke [onComplete] with all successes. */
    private fun loadCarouselAds(
        ctx: android.content.Context,
        placementKey: String,
        ids: List<String>,
        onComplete: (List<NativeAd>) -> Unit,
    ) {
        val loaded = java.util.Collections.synchronizedList(ArrayList<NativeAd>())
        val remaining = java.util.concurrent.atomic.AtomicInteger(ids.size)
        Log.d("AdsDebug", "[carousel] loadCarouselAds($placementKey) START — issuing ${ids.size} parallel loads")
        for ((idx, adUnitId) in ids.withIndex()) {
            AdAnalytics.sink().onAdRequest(ctx, AdType.NATIVE, adUnitId)
            FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.NATIVE)
            Log.d("AdsDebug", "[carousel] $placementKey load (${idx + 1}/${ids.size}) unit=$adUnitId")
            MobileAdsInitializer.runWhenReady {
            NativeAdLoader.load(
                buildNativeRequest(adUnitId, placementKey),
                object : NativeAdLoaderCallback {
                    override fun onNativeAdLoaded(nativeAd: NativeAd) {
                        loaded.add(nativeAd)
                        Log.d("AdsDebug", "[carousel] $placementKey LOADED unit=$adUnitId (${loaded.size}/${ids.size} so far)")
                        if (remaining.decrementAndGet() == 0) onComplete(ArrayList(loaded))
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        Log.w("AdsDebug", "[carousel] $placementKey FAILED unit=$adUnitId: ${adError.code.name}: ${adError.message}")
                        if (remaining.decrementAndGet() == 0) onComplete(ArrayList(loaded))
                    }
                },
            )
            }
        }
    }

    @JvmStatic
    fun stopCarousel(tag: String) {
        carouselSessions.remove(tag)?.let { session ->
            session.stopped = true
            session.slideRunnable?.let { mainHandler.removeCallbacks(it) }
            session.adapter.destroy()
        }
    }

    @JvmStatic
    fun stopAllCarousels() {
        for (tag in carouselSessions.keys.toList()) stopCarousel(tag)
    }

    private fun loadWaterfall(
        activity: Activity,
        ids: List<String>,
        index: Int,
        placementKey: String,
        callback: AdCallback,
        aspectRatio: String? = null,
    ) {
        if (index >= ids.size) {
            // House-ad fallback pool before giving up.
            val pooled = DefaultAdPool.getDefaultNativeAd(activity)
            if (pooled != null) {
                val pooledAd = pooled.ads
                FirebaseAnalyticsEvents.getInstance().logFallbackUsed(
                    activity.applicationContext, placementKey, "", AdType.NATIVE, "default_pool",
                )
                mainHandler.post {
                    callback.onAdLoaded()
                    callback.onNativeAds(ApAdNative(pooledAd))
                    callback.onNativeAds(ApAdNative(pooledAd), "")
                }
                return
            }
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("Native waterfall exhausted"))
            }
            return
        }
        val adUnitId = ids[index]
        val ctx = activity.applicationContext
        AdAnalytics.sink().onAdRequest(ctx, AdType.NATIVE, adUnitId)
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.NATIVE)
        Log.d(TAG, "Loading native $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")

        val loadStart = System.currentTimeMillis()
        val request = buildNativeRequest(adUnitId, placementKey, aspectRatio)

        MobileAdsInitializer.runWhenReady {
        NativeAdLoader.load(
            request,
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.NATIVE, adUnitId)
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                        ctx, placementKey, adUnitId, AdType.NATIVE,
                        System.currentTimeMillis() - loadStart,
                    )
                    FirebaseAnalyticsEvents.getInstance().logShow(ctx, placementKey, adUnitId, AdType.NATIVE)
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
                            FirebaseAnalyticsEvents.getInstance()
                                .logImpression(ctx, placementKey, adUnitId, AdType.NATIVE)
                            mainHandler.post { callback.onAdImpression() }
                        }
                        override fun onAdClicked() {
                            AdAnalytics.sink().onAdClicked(ctx, AdType.NATIVE, adUnitId)
                            FirebaseAnalyticsEvents.getInstance()
                                .logClick(ctx, placementKey, adUnitId, AdType.NATIVE)
                            mainHandler.post { callback.onAdClicked() }
                        }
                        override fun onAdPaid(adValue: AdValue) {
                            // Impression-level ad revenue — powers Firebase ad_impression value
                            // + ad-revenue attribution downstream via the sink.
                            AdAnalytics.sink().onAdPaid(
                                ctx,
                                AdImpressionEvent.Builder()
                                    .setAdType(AdType.NATIVE)
                                    .setAdUnitId(adUnitId)
                                    .setValueMicros(adValue.valueMicros)
                                    .setCurrencyCode(adValue.currencyCode)
                                    .setPrecision(adValue.precisionType.name)
                                    .build(),
                            )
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
                    FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                        ctx, placementKey, adUnitId, AdType.NATIVE,
                        -1, "${adError.code.name}: ${adError.message ?: "load failed"}",
                        System.currentTimeMillis() - loadStart,
                    )
                    loadWaterfall(activity, ids, index + 1, placementKey, callback, aspectRatio)
                }
            },
        )
        }
    }

    private fun renderInto(
        activity: Activity,
        ad: ApAdNative,
        container: FrameLayout,
        @LayoutRes layoutId: Int,
    ) {
        val newNativeAd = ad.getNativeAd()
        // Destroy the previously rendered native for this container before replacing it, so its
        // resources aren't leaked across auto-refresh / rebind (next-gen needs explicit destroy()).
        val prev = renderedAdByContainer.put(container, newNativeAd)
        if (prev != null && prev !== newNativeAd) runCatching { prev.destroy() }
        // Track video playback (start-muted is set at request time). Auto-refresh reads this to
        // defer while a video is playing so it isn't cut off mid-play.
        videoPlayingByContainer.remove(container)
        val media = newNativeAd.mediaContent
        if (media != null && media.hasVideoContent) {
            val vc = media.videoController
            if (vc != null) {
                vc.videoLifecycleCallbacks = object : VideoController.VideoLifecycleCallbacks {
                    override fun onVideoStart() { videoPlayingByContainer[container] = true }
                    override fun onVideoPlay() { videoPlayingByContainer[container] = true }
                    override fun onVideoPause() { videoPlayingByContainer[container] = false }
                    override fun onVideoEnd() { videoPlayingByContainer[container] = false }
                }
            }
        }
        val inflated = LayoutInflater.from(activity).inflate(layoutId, container, false)
        val b = binder
        if (b != null) {
            try {
                b.bind(newNativeAd, inflated)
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
