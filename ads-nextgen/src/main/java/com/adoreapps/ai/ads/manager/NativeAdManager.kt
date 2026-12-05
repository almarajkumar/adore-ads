package com.adoreapps.ai.ads.manager

import com.adoreapps.ai.ads.core.MobileAdsInitializer

import android.app.Activity
import android.content.Context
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

        /**
         * STYLE the carousel's PINNED "Sponsored" label (shown once above the pager, so it
         * doesn't scroll with the ad pages). Style only — do NOT set text or visibility here;
         * the SDK owns the show/hide + text decision (per-placement override, else the app-wide
         * default) and calls this only when the label should be shown. Default no-op. Apps should
         * mirror whatever styling their per-page sponsored label uses so the two look identical.
         */
        fun bindCarouselSponsoredLabel(label: android.widget.TextView) {}
    }

    @Volatile private var binder: NativeAdBinder? = null

    // Per-placement preload cache (single freshest ad per placement, TTL-bounded).
    private class PreloadHolder(
        val ad: NativeAd,
        /**
         * The unit that actually FILLED this ad. With preload_waterfall the cache is often filled
         * by unit 2 after unit 1 no-fills, so assuming adUnitIds.first() at serve time credits the
         * cache hit and the show to a unit that returned nothing — while the impression, wired at
         * preload time, lands on the real one. Per-unit rows then disagree with themselves.
         */
        val unitId: String = "",
        val loadedAtMs: Long = System.currentTimeMillis(),
    ) {
        /**
         * The app-level callback to notify for impressions/clicks on this ad. Null while the ad
         * sits in the cache (no caller yet); set when it is served.
         */
        val callbackRef = java.util.concurrent.atomic.AtomicReference<AdCallback?>(null)
    }
    private val preloadCache = ConcurrentHashMap<String, PreloadHolder>()

    // The currently-rendered native per container. Used to destroy the OUTGOING ad when a new
    // one replaces it (auto-refresh / rebind) so its resources aren't leaked — the next-gen SDK
    // requires an explicit Ad.destroy(). Weak keys so a gone container doesn't pin the map.
    private val renderedAdByContainer = Collections.synchronizedMap(WeakHashMap<FrameLayout, NativeAd>())
    // Whether the native currently in a container is playing video — auto-refresh defers while true
    // so a playing video ad isn't cut off (Google guidance: let video complete before refreshing).
    private val videoPlayingByContainer = Collections.synchronizedMap(WeakHashMap<FrameLayout, Boolean>())

    /**
     * When the ad currently in each container was rendered. Auto-refresh reads this to guarantee
     * every ad a minimum time on screen: the refresh clock runs from the start of the session, so
     * without this a load that takes 15s to fill can put an ad up and have the next tick replace
     * it seconds later — a paid impression the user never had a chance to see.
     */
    private val renderedAtByContainer = Collections.synchronizedMap(WeakHashMap<FrameLayout, Long>())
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
        renderedAtByContainer.remove(container)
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

    /** Seconds a rendered native is guaranteed on screen before auto-refresh may replace it. */
    private const val DEFAULT_MIN_DISPLAY_SECONDS = 5L

    /** True when [v] is VISIBLE, shown, and at least [minFraction] of its height is on screen. */
    /**
     * Milliseconds the ad in [container] still owes its minimum display window, or 0 if it has
     * already had it (or nothing is rendered). Tunable via the `native_min_display_seconds`
     * setting; defaults to 10s.
     */
    private fun minDisplayRemainingMs(activity: Activity, container: FrameLayout): Long {
        val renderedAt = renderedAtByContainer[container] ?: return 0L
        val minMs = AdSettingsStore.getInstance(activity.applicationContext)
            .getLong("native_min_display_seconds", DEFAULT_MIN_DISPLAY_SECONDS)
            .coerceAtLeast(0L) * 1000L
        val shownFor = System.currentTimeMillis() - renderedAt
        return (minMs - shownFor).coerceAtLeast(0L)
    }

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

    // App-wide "Sponsored" label default — the app pushes the Remote Config native_ad_label value
    // here. A placement whose own config specifies sponsored_label overrides this; otherwise this
    // default decides. Both the inline and the carousel label paths resolve through it.
    @Volatile private var defaultSponsoredLabelShow: Boolean = false
    @Volatile private var defaultSponsoredLabelText: String? = null

    @JvmStatic
    fun setDefaultSponsoredLabel(show: Boolean, text: String?) {
        defaultSponsoredLabelShow = show
        if (!text.isNullOrBlank()) defaultSponsoredLabelText = text
    }

    /** Effective (show, text) for a placement: its own override if set, else the app-wide default. */
    private fun resolveSponsoredLabel(placementKey: String?): Pair<Boolean, String?> {
        val pc = placementKey?.let { placements[it] }
        val show = pc?.sponsoredLabelShow ?: defaultSponsoredLabelShow
        val text = pc?.sponsoredLabelText ?: defaultSponsoredLabelText
        return show to text
    }

    /**
     * Apply the resolved sponsored-label decision to an INLINE native's label (which the app
     * layout styles in XML). Looked up by name so it stays app-agnostic — a no-op when the layout
     * has no such view.
     */
    private fun applyInlineSponsoredLabel(inflated: View, placementKey: String?) {
        runCatching {
            val id = inflated.resources.getIdentifier(
                "native_ad_sponsored_label", "id", inflated.context.packageName)
            if (id == 0) return
            val lbl = inflated.findViewById<android.widget.TextView?>(id) ?: return
            val (show, text) = resolveSponsoredLabel(placementKey)
            if (show) {
                if (!text.isNullOrEmpty()) lbl.text = text
                lbl.visibility = View.VISIBLE
            } else {
                lbl.visibility = View.GONE
            }
        }
    }

    /**
     * Record that a filled native was destroyed without ever reaching the screen.
     *
     * Passes a null Context deliberately — these fire from cache maintenance and from callbacks
     * whose Activity may already be gone, and FirebaseAnalyticsEvents falls back to the
     * application context it was initialised with. The unit id is unknown at every one of these
     * sites (the cache holds ads, not the unit that filled them), so it is reported as null; the
     * placement is what matters for a waste report.
     */
    /** The configured house ad unit, used when reporting a default-pool ad. */
    private fun houseUnitId(): String = runCatching {
        com.adoreapps.ai.ads.AdoreAds.getInstance().getConfig()?.defaultNativeAdId ?: ""
    }.getOrDefault("")

    private fun reportWasted(placementKey: String, reason: String) {
        Log.d("AdsDebug", "[native] $placementKey WASTED — $reason (filled, never shown)")
        runCatching {
            FirebaseAnalyticsEvents.getInstance()
                .logWasted(null, placementKey, null, AdType.NATIVE, reason)
        }
    }

    private fun cachedFresh(placementKey: String): NativeAd? {
        val h = preloadCache[placementKey] ?: return null
        if (System.currentTimeMillis() - h.loadedAtMs > AdConstants.AD_EXPIRY_MS) {
            preloadCache.remove(placementKey)
            runCatching { h.ad.destroy() }   // expired + unused — release its resources
            reportWasted(placementKey, FirebaseAnalyticsEvents.WastedReason.EXPIRED)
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
        preloadCache.remove(placementKey)?.let {
            runCatching { it.ad.destroy() }
            reportWasted(placementKey, FirebaseAnalyticsEvents.WastedReason.CACHE_CLEARED)
        }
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
        val units = if (useTestAdIds) listOf(AdConstants.TEST_NATIVE_AD_ID) else placement.adUnitIds
        // Only walk past the top floor when the placement opted in via `preload_waterfall`.
        // Off by default: a preload is speculative, so falling through N units for a screen the
        // user may never reach multiplies requests that are never shown.
        val lastIndex = if (placement.isPreloadWaterfall) units.size - 1 else 0
        preloadAttempt(activity.applicationContext, placementKey, units, 0, lastIndex)
    }

    /**
     * Request [units]`[index]` into the preload cache, falling through to `index + 1` on failure
     * until [lastIndex]. Mirrors the on-demand waterfall in [loadWaterfall], except a failure at
     * the end is terminal — a preload has no caller to notify, the cache simply stays empty and
     * the show-time load does its own waterfall.
     */
    private fun preloadAttempt(
        ctx: Context,
        placementKey: String,
        units: List<String>,
        index: Int,
        lastIndex: Int,
    ) {
        if (index > lastIndex) return
        val adUnitId = units[index]
        val step = if (lastIndex > 0) " [${index + 1}/${lastIndex + 1}]" else ""
        Log.d("AdsDebug", "[preload-native] $placementKey START$step unit=$adUnitId")
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.NATIVE)
        MobileAdsInitializer.runWhenReady {
        NativeAdLoader.load(
            buildNativeRequest(adUnitId, placementKey),
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    val holder = PreloadHolder(nativeAd, adUnitId)
                    preloadCache[placementKey] = holder
                    // Reporting is attached HERE, not at serve time: the SDK fires impression and
                    // click on the ad object itself, so an ad cached without this reports nothing
                    // no matter how it is later displayed.
                    attachNativeEvents(nativeAd, ctx, placementKey, adUnitId, holder.callbackRef)
                    Log.d("AdsDebug", "[preload-native] $placementKey LOADED unit=$adUnitId")
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(ctx, placementKey, adUnitId, AdType.NATIVE, 0)
                }
                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w("AdsDebug", "[preload-native] $placementKey FAILED unit=$adUnitId: ${adError.code.name}: ${adError.message}")
                    if (index < lastIndex) {
                        // Another request may have filled the cache while this one was in flight.
                        if (cachedFresh(placementKey) != null) {
                            Log.d("AdsDebug", "[preload-native] $placementKey stop — cache filled meanwhile")
                            return
                        }
                        preloadAttempt(ctx, placementKey, units, index + 1, lastIndex)
                    }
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
            // Take the entry ONCE, before removing it — everything below needs it, and reading
            // the map again after remove() silently yields null.
            val holder = preloadCache.remove(placementKey)
            // Point the ad's already-attached reporting at this caller, so the app is told about
            // impressions and clicks on a preloaded ad exactly as it is for a freshly loaded one.
            holder?.callbackRef?.set(callback)
            // The unit that filled it, not the placement's top floor — see PreloadHolder.unitId.
            val cachedUnit = holder?.unitId?.takeIf { it.isNotEmpty() }
                ?: ids.firstOrNull() ?: ""
            FirebaseAnalyticsEvents.getInstance()
                .logCacheHit(ctx, placementKey, cachedUnit, AdType.NATIVE)
            // A cache hit is still a show — the ad is being handed to the caller to display right
            // now, exactly as on the fresh-load path below. Without this the preloaded placements
            // (splash, language, onboarding) recorded fills with no shows, so their show rate read
            // 0% while the ads were plainly on screen.
            FirebaseAnalyticsEvents.getInstance()
                .logShow(ctx, placementKey, cachedUnit, AdType.NATIVE)
            mainHandler.post {
                callback.onAdLoaded()
                callback.onNativeAds(ApAdNative(cached))
                callback.onNativeAds(ApAdNative(cached), cachedUnit)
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
                        renderInto(activity, nativeAd, container, layoutId, placementKey)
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
            // Same viewability deferral the single-native path gets: on a ViewPager (onboarding)
            // neighbouring pages exist before they're seen, and a carousel requesting from one
            // spends every unit on a slot that may never come on screen.
            runWhenViewable(container, lifecycleOwner) {
                showCarousel(activity, container, layoutId, placementKey, tag, lifecycleOwner, shimmer)
            }
            return
        }
        stopAutoRefresh(tag)
        // Start the shimmer now so it animates through the viewability wait + load.
        showShimmer(shimmer)
        runWhenViewable(container, lifecycleOwner) {
            loadAndShow(
                activity, container, shimmer, layoutId, placementKey,
                stopRefreshOnExhaustion(tag, placementKey), aspectRatio,
            )
        }

        if (!autoRefreshEnabled) return
        val intervalSec = AdSettingsStore.getInstance(activity.applicationContext)
            .getLong("native_refresh_interval", 20L)
        val session = RefreshSession(intervalSec.coerceAtLeast(10) * 1000L)
        refreshSessions[tag] = session
        val runnable = object : Runnable {
            override fun run() {
                if (session.stopped) return
                // Never cut an ad's minimum display window short — re-arm for the remainder
                // instead of skipping, so the ad is replaced as soon as it has had its time.
                val owed = minDisplayRemainingMs(activity, container)
                if (owed > 0L) {
                    Log.d("AdsDebug", "[native] refresh deferred ${owed}ms — current ad hasn't had its minimum display yet (tag=$tag)")
                    mainHandler.postDelayed(this, owed)
                    return
                }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    // Only re-request when the container is at least 50% on screen —
                    // refreshing an off-screen native burns fills with no impression.
                    if (videoPlayingByContainer[container] == true) {
                        Log.d("AdsDebug", "[native] refresh skipped — video playing (tag=$tag)")
                    } else if (isContainerViewable(container, MIN_VISIBLE_FRACTION_FOR_REQUEST)) {
                        // Re-render without the shimmer on refreshes.
                        loadAndShow(
                            activity, container, null, layoutId, placementKey,
                            stopRefreshOnExhaustion(tag, placementKey), aspectRatio,
                        )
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
            // Report the carousel's real outcome (shown / nothing available), not "shown" up front.
            if (showCallback != null) carouselShowCallbacks[tag] = showCallback
            runWhenViewable(container, lifecycleOwner) {
                showCarousel(activity, container, layoutId, placementKey, tag, lifecycleOwner, shimmer)
            }
            return
        }
        stopAutoRefresh(tag)
        // Start the shimmer now so it animates through the viewability wait + load.
        showShimmer(shimmer)
        runWhenViewable(container, lifecycleOwner) {
            load(activity, placementKey, object : AdCallback() {
                override fun onNativeAds(nativeAd: ApAdNative) {
                    mainHandler.post {
                        renderInto(activity, nativeAd, container, layoutId, placementKey)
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
                    stopRefreshOnExhaustion(tag, placementKey).onAdFailedToLoad(error)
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
                val owed = minDisplayRemainingMs(activity, container)
                if (owed > 0L) {
                    Log.d("AdsDebug", "[native] refresh deferred ${owed}ms — current ad hasn't had its minimum display yet (tag=$tag)")
                    mainHandler.postDelayed(this, owed)
                    return
                }
                if (!activity.isFinishing && !activity.isDestroyed) {
                    // Only re-request when the container is at least 50% on screen.
                    if (videoPlayingByContainer[container] == true) {
                        Log.d("AdsDebug", "[native] refresh skipped — video playing (tag=$tag)")
                    } else if (isContainerViewable(container, MIN_VISIBLE_FRACTION_FOR_REQUEST)) {
                        loadAndShow(
                            activity, container, null, layoutId, placementKey,
                            stopRefreshOnExhaustion(tag, placementKey),
                        )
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

    /**
     * Callback that shuts the auto-refresh loop down once a load has failed all the way through —
     * every ad unit in the waterfall AND the house-ad pool.
     *
     * A placement with no demand otherwise re-requests its whole waterfall every refresh interval
     * for as long as the screen is up: 2 units every 20s on a screen the user sits on for a minute
     * is 6 guaranteed no-fills that can't produce an impression, because the slot is already
     * collapsed. Refresh resumes on the next [showWithAutoRefresh] for this tag (screen re-entry),
     * which starts a fresh session — so this suppresses the dry loop without disabling refresh for
     * the placement.
     *
     * Only exhaustion reaches here; per-unit failures recurse inside [loadWaterfall] and never
     * surface as a callback.
     */
    private fun stopRefreshOnExhaustion(tag: String, placementKey: String) = object : AdCallback() {
        override fun onAdFailedToLoad(error: com.adoreapps.ai.ads.wrapper.ApAdError) {
            stop("waterfall + house pool dry")
        }

        // A house ad on screen means the waterfall was exhausted just the same — the pool merely
        // covered for it. Refreshing from here can only re-request the same dead units and, worse,
        // paint the house ad over a real ad that a previous load had rendered.
        override fun onFallbackAdServed(source: String?) {
            stop("waterfall dry, serving house ad")
        }

        private fun stop(why: String) {
            if (refreshSessions.containsKey(tag)) {
                Log.d("AdsDebug", "[native] $placementKey auto-refresh stopped (tag=$tag) — $why; will retry on screen re-entry")
                stopAutoRefresh(tag)
            }
        }
    }

    /**
     * Stop the auto-refresh loop bound to [tag] — and any carousel on the same tag.
     *
     * A tag identifies one screen's ad slot, and a caller shutting a screen down has no way to
     * know whether Remote Config made that slot a carousel today. Without this, flipping
     * `carousel: true` on a placement whose screen only calls stopAutoRefresh (and passes no
     * LifecycleOwner) would leave the slide loop posting and the ads undestroyed after the
     * activity is gone. showWithAutoRefresh returns before this call on the carousel path, so
     * nothing here can tear down a carousel that is still being set up.
     */
    @JvmStatic
    fun stopAutoRefresh(tag: String) {
        refreshSessions.remove(tag)?.let { session ->
            session.stopped = true
            session.runnable?.let { mainHandler.removeCallbacks(it) }
        }
        stopCarousel(tag)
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

        // --- progressive mode ---
        /** Next index into the placement's unit list to try for a top-up. */
        @Volatile var nextUnitIndex = 1
        /** One top-up at a time; never queue a second request behind an unfinished one. */
        @Volatile var fetchInFlight = false

        // --- auto-refresh ---
        var refreshRunnable: Runnable? = null
    }

    private val carouselSessions = ConcurrentHashMap<String, CarouselSession>()

    // Outcome callbacks for carousel placements shown through showWithAutoRefresh(…, NativeShowCallback):

    // fired once, by tag, when the carousel really shows an ad (incl. the default house ad) or gives up.

    private val carouselShowCallbacks = ConcurrentHashMap<String, NativeShowCallback>()


    private fun carouselShown(tag: String) {

        carouselShowCallbacks.remove(tag)?.let { cb -> mainHandler.post { cb.onAdShown() } }

    }


    private fun carouselUnavailable(tag: String) {

        carouselShowCallbacks.remove(tag)?.let { cb -> mainHandler.post { cb.onAdNotAvailable() } }

    }

    /**
     * Warm carousel sets, keyed by placement. Separate from [preloadCache] because that holds a
     * single ad per key; a carousel needs the whole set and must not disturb the single-ad
     * semantics every other screen depends on.
     */
    private val carouselCache = ConcurrentHashMap<String, MutableList<PreloadHolder>>()

    /**
     * The unit each carousel ad was loaded from. A carousel displays several ads from several
     * units, but the show was logged once for the whole pager against adUnitIds.first() — so the
     * other units collected impressions with no shows to divide them by, and the first collected
     * shows it never served. Weak keys: this must not keep a destroyed ad alive.
     */
    private val carouselAdUnit = Collections.synchronizedMap(WeakHashMap<NativeAd, String>())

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
            carouselUnavailable(tag)
            return
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(ctx, placementKey, AdType.NATIVE, "no_consent")
            hideShimmer(shimmer)
            container.visibility = View.GONE
            carouselUnavailable(tag)
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(ctx, placementKey, AdType.NATIVE, "no_placement")
            hideShimmer(shimmer)
            container.visibility = View.GONE
            carouselUnavailable(tag)
            return
        }
        stopCarousel(tag)
        val ids = carouselUnitIds(placement)
        Log.d("AdsDebug", "[carousel] showCarousel(key=$placementKey, tag=$tag) " +
            "units=${ids.size} circular=${placement.isCarouselCircular} " +
            "interval=${placement.carouselSlideIntervalSeconds}s testIds=$useTestAdIds " +
            "progressive=${placement.isCarouselProgressive}")

        // Warm set from preloadCarousel(): paint it immediately, no shimmer, no requests.
        val cached = takeCachedCarousel(placementKey)
        if (cached != null) {
            buildCarousel(activity, container, adLayoutId, cached, placement, placementKey, tag, lifecycleOwner, shimmer, false)
            return
        }

        // Progressive: one ad now, the rest earned by dwell. See showCarouselProgressive.
        if (placement.isCarouselProgressive) {
            showCarouselProgressive(activity, container, adLayoutId, placement, placementKey, ids, tag, lifecycleOwner, shimmer)
            return
        }

        // Default-first: show a default-pool native immediately (first position) so the slot is
        // never blank, then load the real carousel ads in the background and replace when ready.
        val defaultAd = DefaultAdPool.consumeDefaultNativeAd(activity)?.ads
        if (defaultAd != null) {
            Log.d("AdsDebug", "[carousel] $placementKey default-first — showing default native while real ads load")
            // Same accounting as the waterfall's fallback: a house ad shown here is one more ad
            // that became available to show. Without it a carousel logged two shows (the default,
            // then the upgrade) against only its real fills, and the slot read over 100%.
            FirebaseAnalyticsEvents.getInstance().logFallbackUsed(
                ctx, placementKey, houseUnitId(), AdType.NATIVE, "carousel_default_first",
            )
            // Impression / click / revenue reporting, as for every other native. Without it the
            // default-first ad was counted as shown but never reported an impression or its
            // revenue: on PicsBuddy (gallery + face swap carousels) AdMob counted ~18k impressions
            // in five days on the default unit that the backend never saw.
            attachNativeEvents(defaultAd, ctx, placementKey, houseUnitId(),
                java.util.concurrent.atomic.AtomicReference(null))
            buildCarousel(activity, container, adLayoutId, listOf(defaultAd), placement, placementKey, tag, lifecycleOwner, shimmer, true)
        } else {
            showShimmer(shimmer)
        }

        loadCarouselWithRetry(activity, container, adLayoutId, placement, placementKey, ids, tag, lifecycleOwner, shimmer, 0)
    }

    /**
     * Progressive carousel — built for short-dwell screens (onboarding, language selection).
     *
     * Page 1 comes from [load], which serves the single-ad preload cache when one is warm: on
     * onboarding that ad has already been paid for, so the carousel starts at **zero additional
     * requests**. Only if the cache is cold does it cost the usual one waterfall.
     *
     * Every later page is earned. [maybeFetchNextUnit] fires one slide interval later, and only
     * if the user is still on the screen with the slot on view — so a request is issued only
     * after the previous ad has had a full interval to be seen. A user who leaves after three
     * seconds costs one request, not N, which is the difference between this and the parallel
     * path that requests every unit up front.
     */
    private fun showCarouselProgressive(
        activity: Activity,
        container: FrameLayout,
        @LayoutRes adLayoutId: Int,
        placement: PlacementConfig,
        placementKey: String,
        ids: List<String>,
        tag: String,
        lifecycleOwner: LifecycleOwner?,
        shimmer: View?,
    ) {
        showShimmer(shimmer)
        Log.d("AdsDebug", "[carousel] $placementKey progressive START — page 1 via preload cache or waterfall")
        load(
            activity,
            placementKey,
            object : AdCallback() {
                override fun onNativeAds(nativeAd: ApAdNative) {
                    mainHandler.post {
                        if (activity.isFinishing || activity.isDestroyed) {
                            runCatching { nativeAd.getNativeAd().destroy() }
                            reportWasted(placementKey, FirebaseAnalyticsEvents.WastedReason.SCREEN_LEFT)
                            return@post
                        }
                        buildCarousel(
                            activity, container, adLayoutId, listOf(nativeAd.getNativeAd()),
                            placement, placementKey, tag, lifecycleOwner, shimmer, false,
                        )
                        // Drive top-ups from the slide loop. buildCarousel only starts the loop
                        // for >1 ad, and progressive always starts at exactly 1.
                        carouselSessions[tag]?.let { session ->
                            startProgressiveTopUps(activity, container, placement, placementKey, ids, tag, session)
                        }
                    }
                }

                override fun onAdFailedToLoad(error: com.adoreapps.ai.ads.wrapper.ApAdError) {
                    mainHandler.post {
                        hideShimmer(shimmer)
                        container.removeAllViews()
                        container.visibility = View.GONE
                        Log.w("AdsDebug", "[carousel] $placementKey progressive — page 1 failed; slot collapsed")
                        carouselUnavailable(tag)
                    }
                }
            },
        )
    }

    /**
     * Start the loop that tops a progressive carousel up, one ad per slide interval.
     * Slides and fetches share one runnable so a stopped session kills both.
     */
    private fun startProgressiveTopUps(
        activity: Activity,
        container: FrameLayout,
        placement: PlacementConfig,
        placementKey: String,
        ids: List<String>,
        tag: String,
        session: CarouselSession,
    ) {
        session.slideRunnable?.let { mainHandler.removeCallbacks(it) }
        val runnable = object : Runnable {
            override fun run() {
                if (session.stopped) return
                maybeFetchNextUnit(activity, container, placement, placementKey, ids, tag, session)
                val count = session.adapter.getAdsCount()
                if (count > 1) {
                    val next = session.pager.currentItem + 1
                    session.pager.setCurrentItem(next, true)
                }
                if (!session.stopped) mainHandler.postDelayed(this, session.intervalMs)
            }
        }
        session.slideRunnable = runnable
        mainHandler.postDelayed(runnable, session.intervalMs)
    }

    /**
     * Request the next unit for a progressive carousel, if it has been earned.
     *
     * Every guard here exists to keep a request from being spent on an ad that can't be seen:
     * the screen must still be alive, the slot at least half on view, the cap not reached, and
     * no earlier fetch still outstanding. A failure simply advances to the next unit — the
     * carousel keeps running with what it already has.
     */
    private fun maybeFetchNextUnit(
        activity: Activity,
        container: FrameLayout,
        placement: PlacementConfig,
        placementKey: String,
        ids: List<String>,
        tag: String,
        session: CarouselSession,
    ) {
        if (session.fetchInFlight) return
        if (session.nextUnitIndex >= ids.size) return
        val cap = if (placement.carouselMaxAds > 0) placement.carouselMaxAds else ids.size
        if (session.adapter.getAdsCount() >= cap) return
        if (activity.isFinishing || activity.isDestroyed) return
        if (!isContainerViewable(container, MIN_VISIBLE_FRACTION_FOR_REQUEST)) {
            Log.d("AdsDebug", "[carousel] $placementKey top-up skipped — slot <50% visible (tag=$tag)")
            return
        }
        val index = session.nextUnitIndex
        session.nextUnitIndex = index + 1
        session.fetchInFlight = true
        val adUnitId = ids[index]
        val ctx = activity.applicationContext
        Log.d("AdsDebug", "[carousel] $placementKey top-up (${index + 1}/${ids.size}) unit=$adUnitId — earned by dwell")
        AdAnalytics.sink().onAdRequest(ctx, AdType.NATIVE, adUnitId)
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.NATIVE)
        MobileAdsInitializer.runWhenReady {
        NativeAdLoader.load(
            buildNativeRequest(adUnitId, placementKey),
            object : NativeAdLoaderCallback {
                override fun onNativeAdLoaded(nativeAd: NativeAd) {
                    mainHandler.post {
                        session.fetchInFlight = false
                        // The screen may have gone while this was in flight.
                        if (session.stopped || carouselSessions[tag] !== session) {
                            runCatching { nativeAd.destroy() }
                            reportWasted(placementKey, FirebaseAnalyticsEvents.WastedReason.SCREEN_LEFT)
                            Log.d("AdsDebug", "[carousel] $placementKey top-up discarded — session gone")
                            return@post
                        }
                        val merged = session.adapter.currentAds() + nativeAd
                        session.adapter.setAds(merged)
                        if (session.adapter.isCircular() && merged.size > 1) {
                            // Keep the page the user is on; only re-anchor from the single-ad
                            // state, where the virtual range hasn't been meaningful yet.
                            if (merged.size == 2) {
                                session.pager.setCurrentItem(session.adapter.getStartPosition(), false)
                            }
                        }
                        FirebaseAnalyticsEvents.getInstance()
                            .logLoadSuccess(ctx, placementKey, adUnitId, AdType.NATIVE, 0)
                        Log.d("AdsDebug", "[carousel] $placementKey top-up LOADED unit=$adUnitId (now ${merged.size} ads)")
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    mainHandler.post { session.fetchInFlight = false }
                    Log.w("AdsDebug", "[carousel] $placementKey top-up FAILED unit=$adUnitId: ${adError.code.name}: ${adError.message}")
                }
            },
        )
        }
    }

    /**
     * One show per ad in the carousel, each against the unit that actually served it.
     *
     * A carousel puts several ads on screen, so a single show for the whole pager both undercounts
     * and misattributes: impressions arrive per ad on their own units, leaving those units with
     * impressions and no shows while the placement's first unit collected shows it never served.
     */
    private fun logCarouselShows(
        ctx: Context,
        placementKey: String,
        ads: List<NativeAd>,
        isDefault: Boolean,
    ) {
        val house = houseUnitId()
        for (ad in ads) {
            val unit = if (isDefault) house else (carouselAdUnit[ad] ?: house)
            FirebaseAnalyticsEvents.getInstance().logShow(ctx, placementKey, unit, AdType.NATIVE)
        }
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
        carouselShown(tag)
        val pagerView = LayoutInflater.from(activity)
            .inflate(R.layout.adore_native_carousel, container, false)
        val pager = pagerView.findViewById<ViewPager2>(R.id.ad_carousel_pager)
        val adapter = NativeAdCarouselAdapter(adLayoutId, binder)
        // Sponsored label lives inside each page (not pinned), so keep the AdChoices badge at the
        // card corner. Resolve the show/hide + text once for the placement and hand it to the
        // adapter, which applies it per page (the label itself is styled by the page's XML).
        val (slShow, slText) = resolveSponsoredLabel(placementKey)
        adapter.setSponsoredLabel(slShow, slText)
        adapter.setCircular(placement.isCarouselCircular)
        pager.adapter = adapter
        adapter.setAds(ads)
        if (adapter.isCircular() && ads.size > 1) {
            pager.setCurrentItem(adapter.getStartPosition(), false)
        }
        container.removeAllViews()
        container.addView(pagerView)
        container.visibility = View.VISIBLE
        logCarouselShows(ctx, placementKey, ads, isDefault)
        val intervalMs = placement.carouselSlideIntervalSeconds.coerceAtLeast(2) * 1000L
        val session = CarouselSession(pager, adapter, intervalMs)
        session.isDefault = isDefault
        carouselSessions[tag] = session
        Log.d("AdsDebug", "[carousel] populated $placementKey (size=${ads.size}, default=$isDefault) intervalMs=$intervalMs")
        if (ads.size > 1) startSliding(tag, session)
        // Never refresh over the house ad — the real ads are already on their way in.
        if (!isDefault) startCarouselRefresh(activity, container, adLayoutId, placement, placementKey, tag, lifecycleOwner, session)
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
        logCarouselShows(ctx, placementKey, ads, false)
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
                        carouselUnavailable(tag)
                    }
                }
            }
        }
    }

    /**
     * Periodically reload a carousel's whole set and swap it in place, so a user parked on a
     * long-dwell screen sees fresh creatives instead of the same two cycling for minutes.
     * Opt-in per placement via `carousel_auto_refresh_enabled`, interval from
     * `carousel_refresh_interval_seconds` (default 60s).
     *
     * Deliberately skipped for progressive placements: those live on screens the user passes
     * through in seconds, where a reload could only duplicate work the top-up loop is already
     * pacing.
     *
     * Guards mirror the single-native refresh — nothing is requested unless the slot is at least
     * half on view, no video is mid-play, and the current set has had its minimum display. A
     * reload that fills nothing leaves the existing ads alone rather than blanking the slot.
     */
    private fun startCarouselRefresh(
        activity: Activity,
        container: FrameLayout,
        @LayoutRes adLayoutId: Int,
        placement: PlacementConfig,
        placementKey: String,
        tag: String,
        lifecycleOwner: LifecycleOwner?,
        session: CarouselSession,
    ) {
        if (!autoRefreshEnabled) return
        if (!placement.isCarouselAutoRefreshEnabled) return
        if (placement.isCarouselProgressive) return
        val intervalMs = placement.carouselRefreshIntervalSeconds.coerceAtLeast(10) * 1000L
        val runnable = object : Runnable {
            override fun run() {
                if (session.stopped || carouselSessions[tag] !== session) return
                if (activity.isFinishing || activity.isDestroyed) return
                val reasonToSkip = when {
                    videoPlayingByContainer[container] == true -> "video playing"
                    !isContainerViewable(container, MIN_VISIBLE_FRACTION_FOR_REQUEST) -> "slot <50% visible"
                    System.currentTimeMillis() - session.shownAtMs < intervalMs -> "current set too new"
                    else -> null
                }
                if (reasonToSkip != null) {
                    Log.d("AdsDebug", "[carousel] $placementKey refresh skipped — $reasonToSkip (tag=$tag)")
                    mainHandler.postDelayed(this, intervalMs)
                    return
                }
                Log.d("AdsDebug", "[carousel] $placementKey refresh — reloading ${carouselUnitIds(placement).size} unit(s)")
                loadCarouselAds(activity.applicationContext, placementKey, carouselUnitIds(placement)) { loaded ->
                    mainHandler.post {
                        if (session.stopped || carouselSessions[tag] !== session) {
                            for (ad in loaded) {
                                runCatching { ad.destroy() }
                                reportWasted(placementKey, FirebaseAnalyticsEvents.WastedReason.SCREEN_LEFT)
                            }
                            return@post
                        }
                        if (loaded.isEmpty()) {
                            Log.w("AdsDebug", "[carousel] $placementKey refresh filled nothing — keeping current ads")
                            mainHandler.postDelayed(this, intervalMs)
                            return@post
                        }
                        // upgradeCarousel installs a fresh session; carry the loop onto it.
                        upgradeCarousel(activity, container, adLayoutId, loaded, placement, placementKey, tag, lifecycleOwner)
                        carouselSessions[tag]?.let { fresh ->
                            startCarouselRefresh(activity, container, adLayoutId, placement, placementKey, tag, lifecycleOwner, fresh)
                        }
                    }
                }
            }
        }
        session.refreshRunnable = runnable
        mainHandler.postDelayed(runnable, intervalMs)
        Log.d("AdsDebug", "[carousel] $placementKey auto-refresh armed every ${intervalMs / 1000}s (tag=$tag)")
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
            val carouselLoadStart = System.currentTimeMillis()
            MobileAdsInitializer.runWhenReady {
            NativeAdLoader.load(
                buildNativeRequest(adUnitId, placementKey),
                object : NativeAdLoaderCallback {
                    override fun onNativeAdLoaded(nativeAd: NativeAd) {
                        loaded.add(nativeAd)
                        // Carousel loads reported the REQUEST and then nothing at all — no fill,
                        // no failure, and no event callback — so a carousel placement could never
                        // record a fill, an impression, a click or a rupee of revenue. Its shows
                        // (default-first, then the upgrade) were divided by zero fills, which is
                        // why gallery and generate_processing read 200%.
                        AdAnalytics.sink().onAdLoaded(ctx, AdType.NATIVE, adUnitId)
                        FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                            ctx, placementKey, adUnitId, AdType.NATIVE,
                            System.currentTimeMillis() - carouselLoadStart,
                        )
                        attachNativeEvents(nativeAd, ctx, placementKey, adUnitId,
                            java.util.concurrent.atomic.AtomicReference(null))
                        carouselAdUnit[nativeAd] = adUnitId
                        Log.d("AdsDebug", "[carousel] $placementKey LOADED unit=$adUnitId (${loaded.size}/${ids.size} so far)")
                        if (remaining.decrementAndGet() == 0) onComplete(ArrayList(loaded))
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                            ctx, placementKey, adUnitId, AdType.NATIVE,
                            adError.code.ordinal, "${adError.code.name}: ${adError.message ?: "load failed"}",
                            System.currentTimeMillis() - carouselLoadStart,
                        )
                        Log.w("AdsDebug", "[carousel] $placementKey FAILED unit=$adUnitId: ${adError.code.name}: ${adError.message}")
                        if (remaining.decrementAndGet() == 0) onComplete(ArrayList(loaded))
                    }
                },
            )
            }
        }
    }

    /**
     * Take the warm carousel set for [placementKey], or null if there isn't a usable one.
     * CONSUMING: the entry is removed, because the ads are handed to an adapter that owns and
     * eventually destroys them — leaving them in the map would hand the same (destroyed) ads to
     * the next screen. Expired ads are destroyed and dropped; a set that expires below two ads is
     * discarded entirely rather than degrading a carousel into a single static ad.
     */
    private fun takeCachedCarousel(placementKey: String): List<NativeAd>? {
        val holders = carouselCache.remove(placementKey) ?: return null
        val now = System.currentTimeMillis()
        val fresh = ArrayList<NativeAd>(holders.size)
        for (h in holders) {
            if (now - h.loadedAtMs > AdConstants.AD_EXPIRY_MS) {
                runCatching { h.ad.destroy() }
                reportWasted(placementKey, FirebaseAnalyticsEvents.WastedReason.EXPIRED)
            } else fresh.add(h.ad)
        }
        if (fresh.size < 2) {
            for (ad in fresh) {
                runCatching { ad.destroy() }
                reportWasted(placementKey, FirebaseAnalyticsEvents.WastedReason.INCOMPLETE_SET)
            }
            Log.d("AdsDebug", "[carousel-preload] $placementKey cache unusable (${fresh.size} fresh) — discarded")
            return null
        }
        Log.d("AdsDebug", "[carousel-preload] $placementKey cache HIT (${fresh.size} ads)")
        return fresh
    }

    /**
     * Warm a carousel placement's whole set ahead of the show, so the screen paints real ads with
     * no shimmer and no requests. Opt-in per placement via `carousel_preload` — this costs one
     * request per unit whether or not the user ever reaches the screen, so it belongs only on
     * placements whose show point is near-certain.
     *
     * No-op when a warm set is already held, when the placement isn't a carousel, or under the
     * usual premium/consent/enabled gates.
     */
    @JvmStatic
    fun preloadCarousel(activity: Activity, placementKey: String) {
        if (carouselCache.containsKey(placementKey)) {
            Log.d("AdsDebug", "[carousel-preload] $placementKey skip — already warm"); return
        }
        if (PurchaseManager.getInstance().isPurchased) {
            Log.d("AdsDebug", "[carousel-preload] $placementKey skip — premium"); return
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            Log.d("AdsDebug", "[carousel-preload] $placementKey skip — no consent"); return
        }
        val placement = placements[placementKey] ?: run {
            Log.d("AdsDebug", "[carousel-preload] $placementKey skip — unregistered"); return
        }
        if (!placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.d("AdsDebug", "[carousel-preload] $placementKey skip — disabled/empty"); return
        }
        if (!placement.isCarousel) {
            Log.d("AdsDebug", "[carousel-preload] $placementKey skip — not a carousel placement"); return
        }
        if (!placement.isCarouselPreload) {
            Log.d("AdsDebug", "[carousel-preload] $placementKey skip — carousel_preload off"); return
        }
        val ids = carouselUnitIds(placement)
        Log.d("AdsDebug", "[carousel-preload] $placementKey START — ${ids.size} unit(s)")
        loadCarouselAds(activity.applicationContext, placementKey, ids) { loaded ->
            if (loaded.isEmpty()) {
                Log.w("AdsDebug", "[carousel-preload] $placementKey nothing filled")
                return@loadCarouselAds
            }
            // A concurrent show may have warmed it meanwhile; don't strand the loser's ads.
            val holders = loaded.mapTo(ArrayList()) { PreloadHolder(it) }
            val prev = carouselCache.putIfAbsent(placementKey, holders)
            if (prev != null) {
                for (h in holders) {
                    runCatching { h.ad.destroy() }
                    reportWasted(placementKey, FirebaseAnalyticsEvents.WastedReason.DUPLICATE)
                }
                Log.d("AdsDebug", "[carousel-preload] $placementKey discarded — cache filled meanwhile")
            } else {
                Log.d("AdsDebug", "[carousel-preload] $placementKey CACHED ${loaded.size} ad(s)")
            }
        }
    }

    /**
     * Low-memory phone (app heap limit 256 MB or less, even with largeHeap): carousels hold and
     * load one ad instead of 2–3 in parallel. Out-of-memory crashes inside ad SDKs (response
     * reads, Meta / Lottie bitmaps) cluster on these devices.
     */
    private val lowMemoryDevice: Boolean by lazy {
        Runtime.getRuntime().maxMemory() <= 256L * 1024 * 1024
    }

    /** Unit ids for a carousel, honouring test mode, the `carousel_max_ads` cap and low memory. */
    private fun carouselUnitIds(placement: PlacementConfig): List<String> {
        val ids = if (useTestAdIds) listOf(AdConstants.TEST_NATIVE_AD_ID)
                  else placement.adUnitIds.distinct()
        val cap = if (lowMemoryDevice) 1 else placement.carouselMaxAds
        return if (cap in 1 until ids.size) ids.take(cap) else ids
    }

    @JvmStatic
    fun stopCarousel(tag: String) {
        carouselSessions.remove(tag)?.let { session ->
            session.stopped = true
            session.slideRunnable?.let { mainHandler.removeCallbacks(it) }
            session.refreshRunnable?.let { mainHandler.removeCallbacks(it) }
            session.adapter.destroy()
        }
    }

    @JvmStatic
    fun stopAllCarousels() {
        for (tag in carouselSessions.keys.toList()) stopCarousel(tag)
    }

    /**
     * Wire impression / click / paid reporting onto a native.
     *
     * Every native must get this, however it was loaded. Preloaded ads previously got none of it —
     * `preloadAttempt` cached the ad without an [NativeAdEventCallback] — so the placements that
     * preload (splash, language, onboarding) reported no impressions, no clicks and no revenue at
     * all, while the identical ad loaded on demand reported all three.
     *
     * [callbackRef] carries the app-level [AdCallback] to notify. At preload time there is no
     * caller yet, so it starts null and is filled in when the ad is served from the cache; the
     * analytics side fires either way.
     */
    private fun attachNativeEvents(
        nativeAd: NativeAd,
        ctx: Context,
        placementKey: String,
        adUnitId: String,
        callbackRef: java.util.concurrent.atomic.AtomicReference<AdCallback?>,
    ) {
        // Next-gen fires adEventCallback on background threads — bounce user callbacks to main.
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
                callbackRef.get()?.let { cb -> mainHandler.post { cb.onAdImpression() } }
            }
            override fun onAdClicked() {
                AdAnalytics.sink().onAdClicked(ctx, AdType.NATIVE, adUnitId)
                FirebaseAnalyticsEvents.getInstance()
                    .logClick(ctx, placementKey, adUnitId, AdType.NATIVE)
                callbackRef.get()?.let { cb -> mainHandler.post { cb.onAdClicked() } }
            }
            override fun onAdPaid(adValue: AdValue) {
                // Impression-level ad revenue → sink (paid_ad_impression, no value: the automatic
                // ad_impression carries the revenue).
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
                FirebaseAnalyticsEvents.getInstance().logPaid(
                    ctx, placementKey, adUnitId, AdType.NATIVE,
                    adValue.valueMicros, adValue.currencyCode, adValue.precisionType.name, null,
                )
            }
        }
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
            // House-ad fallback pool before giving up. Both outcomes are logged: without them the
            // end of a waterfall is invisible in logcat, and "no ad on screen" can't be told apart
            // from "house ad served" or "pool refused to serve".
            Log.d("AdsDebug", "[native] $placementKey waterfall exhausted after ${ids.size} unit(s) — trying default pool")
            // Consuming: each slot gets its own pool ad. The shared (non-consuming) serve handed one
            // NativeAd to every slot that fell back for up to 55 minutes — the same ad in several
            // views, one impression callback for all of them, and the carousel default-first path
            // consuming that same object out from under it.
            val pooled = DefaultAdPool.consumeDefaultNativeAd(activity)
            if (pooled != null) {
                val pooledAd = pooled.ads
                Log.d("AdsDebug", "[native] $placementKey FALLBACK — serving default pool native")
                val poolCtx = activity.applicationContext
                val fbUnit: String = houseUnitId().ifEmpty { pooled.unitID ?: "" }
                // Attribute the house count to the house UNIT, not to nothing. With an empty unit
                // the per-unit breakdown showed a row with shows but no house count to explain
                // them, because the fallback tally had no unit to land on.
                FirebaseAnalyticsEvents.getInstance().logFallbackUsed(
                    poolCtx, placementKey, fbUnit, AdType.NATIVE, "default_pool",
                )
                // A house ad is still an ad the user looks at. Without these two lines the slot
                // recorded requests, no-fills and nothing else — the screen showed an ad while
                // the numbers said the placement never showed one, which is exactly how a healthy
                // fallback reads as a broken placement.
                // Report the real house ad unit so revenue reconciles against AdMob; the pool's
                // own label ("default_native") is not an ad unit id.
                val poolUnit: String = houseUnitId().ifEmpty { pooled.unitID ?: "" }
                FirebaseAnalyticsEvents.getInstance()
                    .logShow(poolCtx, placementKey, poolUnit, AdType.NATIVE)
                // Impression / click / revenue reporting for the pooled ad (consumed above, so this
                // placement is its only owner).
                attachNativeEvents(pooledAd, poolCtx, placementKey, poolUnit,
                    java.util.concurrent.atomic.AtomicReference(callback))
                mainHandler.post {
                    callback.onFallbackAdServed("default_pool")
                    callback.onAdLoaded()
                    callback.onNativeAds(ApAdNative(pooledAd))
                    callback.onNativeAds(ApAdNative(pooledAd), "")
                }
                return
            }
            Log.w("AdsDebug", "[native] $placementKey NO AD — default pool empty or not servable; container will collapse")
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
                    attachNativeEvents(nativeAd, ctx, placementKey, adUnitId,
                        java.util.concurrent.atomic.AtomicReference(callback))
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
        placementKey: String? = null,
    ) {
        val newNativeAd = ad.getNativeAd()
        // Destroy the previously rendered native for this container before replacing it, so its
        // resources aren't leaked across auto-refresh / rebind (next-gen needs explicit destroy()).
        val prev = renderedAdByContainer.put(container, newNativeAd)
        if (prev != null && prev !== newNativeAd) runCatching { prev.destroy() }
        // Start this ad's minimum-display window. Every render path lands here.
        renderedAtByContainer[container] = System.currentTimeMillis()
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
        // Sponsored label: SDK owns the show/hide + text decision (per-placement override, else the
        // app-wide default) so it is consistent everywhere. XML supplies the styling.
        applyInlineSponsoredLabel(inflated, placementKey)
        (inflated.parent as? ViewGroup)?.removeView(inflated)
        container.removeAllViews()
        container.visibility = View.VISIBLE
        container.addView(inflated)
    }
}
