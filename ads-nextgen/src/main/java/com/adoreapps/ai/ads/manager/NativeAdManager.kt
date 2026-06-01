package com.adoreapps.ai.ads.manager

import com.adoreapps.ai.ads.core.MobileAdsInitializer

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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

    // Per-tag auto-refresh sessions.
    private class RefreshSession(val intervalMs: Long) {
        @Volatile var stopped = false
        var runnable: Runnable? = null
    }
    private val refreshSessions = ConcurrentHashMap<String, RefreshSession>()

    @JvmStatic
    fun setBinder(binder: NativeAdBinder?) {
        this.binder = binder
    }

    private fun cachedFresh(placementKey: String): NativeAd? {
        val h = preloadCache[placementKey] ?: return null
        if (System.currentTimeMillis() - h.loadedAtMs > AdConstants.AD_EXPIRY_MS) {
            preloadCache.remove(placementKey)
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
        preloadCache.remove(placementKey)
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
            NativeAdRequest.Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE)).build(),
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

    /** Load a native ad and pass the wrapper back via [callback]. */
    @JvmStatic
    fun load(activity: Activity, placementKey: String, callback: AdCallback) {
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
                override fun onAdFailedToLoad(error: com.adoreapps.ai.ads.wrapper.ApAdError) {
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
    ) {
        val pc = placements[placementKey]
        Log.d("AdsDebug", "[native] showWithAutoRefresh(key=$placementKey, tag=$tag) " +
            "isCarousel=${pc?.isCarousel == true} | enabled=${pc?.isEnabled} | units=${pc?.adUnitIds?.size}")
        // Carousel placements: route to showCarousel automatically (matches legacy).
        if (pc?.isCarousel == true) {
            Log.d("AdsDebug", "[native] -> routing $placementKey to showCarousel")
            shimmer?.visibility = View.GONE
            showCarousel(activity, container, layoutId, placementKey, tag, lifecycleOwner)
            return
        }
        stopAutoRefresh(tag)
        loadAndShow(activity, container, shimmer, layoutId, placementKey)

        if (!autoRefreshEnabled) return
        val intervalSec = AdSettingsStore.getInstance(activity.applicationContext)
            .getLong("native_refresh_interval", 20L)
        val session = RefreshSession(intervalSec.coerceAtLeast(10) * 1000L)
        refreshSessions[tag] = session
        val runnable = object : Runnable {
            override fun run() {
                if (session.stopped) return
                if (!activity.isFinishing && !activity.isDestroyed) {
                    // Re-render without the shimmer on refreshes.
                    loadAndShow(activity, container, null, layoutId, placementKey)
                }
                if (!session.stopped) mainHandler.postDelayed(this, session.intervalMs)
            }
        }
        session.runnable = runnable
        mainHandler.postDelayed(runnable, session.intervalMs)

        lifecycleOwner?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                stopAutoRefresh(tag)
                owner.lifecycle.removeObserver(this)
            }
        })
    }

    /**
     * [showWithAutoRefresh] variant with a [NativeShowCallback] outcome hook:
     * `onAdShown()` fires when an ad (placement floor or default-pool fallback)
     * renders; `onAdNotAvailable()` fires when every path fails and the
     * container is hidden — letting the host swap in alternative content.
     */
    @JvmStatic
    fun showWithAutoRefresh(
        activity: Activity,
        container: FrameLayout,
        shimmer: View?,
        @LayoutRes layoutId: Int,
        placementKey: String,
        tag: String,
        lifecycleOwner: LifecycleOwner?,
        showCallback: NativeShowCallback?,
    ) {
        val pc8 = placements[placementKey]
        Log.d("AdsDebug", "[native] showWithAutoRefresh+callback(key=$placementKey, tag=$tag) " +
            "isCarousel=${pc8?.isCarousel == true} | enabled=${pc8?.isEnabled} | units=${pc8?.adUnitIds?.size}")
        // Carousel placements: route to showCarousel automatically (matches legacy).
        if (pc8?.isCarousel == true) {
            Log.d("AdsDebug", "[native] -> routing $placementKey to showCarousel (callback variant)")
            shimmer?.visibility = View.GONE
            showCarousel(activity, container, layoutId, placementKey, tag, lifecycleOwner)
            // Fire onAdShown best-effort once carousel population is in motion;
            // showCarousel itself logs ad_show on success.
            showCallback?.onAdShown()
            return
        }
        stopAutoRefresh(tag)
        load(activity, placementKey, object : AdCallback() {
            override fun onNativeAds(nativeAd: ApAdNative) {
                mainHandler.post {
                    renderInto(activity, nativeAd, container, layoutId)
                    shimmer?.visibility = View.GONE
                    showCallback?.onAdShown()
                }
            }
            override fun onAdFailedToLoad(error: com.adoreapps.ai.ads.wrapper.ApAdError) {
                mainHandler.post {
                    container.removeAllViews()
                    container.visibility = View.GONE
                    shimmer?.visibility = View.GONE
                    showCallback?.onAdNotAvailable()
                }
            }
        })

        if (!autoRefreshEnabled) return
        val intervalSec = AdSettingsStore.getInstance(activity.applicationContext)
            .getLong("native_refresh_interval", 20L)
        val session = RefreshSession(intervalSec.coerceAtLeast(10) * 1000L)
        refreshSessions[tag] = session
        val runnable = object : Runnable {
            override fun run() {
                if (session.stopped) return
                if (!activity.isFinishing && !activity.isDestroyed) {
                    loadAndShow(activity, container, null, layoutId, placementKey)
                }
                if (!session.stopped) mainHandler.postDelayed(this, session.intervalMs)
            }
        }
        session.runnable = runnable
        mainHandler.postDelayed(runnable, session.intervalMs)
        lifecycleOwner?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                stopAutoRefresh(tag)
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
    }

    private val carouselSessions = ConcurrentHashMap<String, CarouselSession>()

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
    ) {
        val ctx = activity.applicationContext
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(ctx, placementKey, AdType.NATIVE, "premium")
            container.visibility = View.GONE
            return
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(ctx, placementKey, AdType.NATIVE, "no_consent")
            container.visibility = View.GONE
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            FirebaseAnalyticsEvents.getInstance().logShowBlocked(ctx, placementKey, AdType.NATIVE, "no_placement")
            container.visibility = View.GONE
            return
        }
        stopCarousel(tag)
        val ids = if (useTestAdIds) listOf(AdConstants.TEST_NATIVE_AD_ID) else placement.adUnitIds.distinct()
        Log.d("AdsDebug", "[carousel] showCarousel(key=$placementKey, tag=$tag) " +
            "units=${ids.size} circular=${placement.isCarouselCircular} " +
            "interval=${placement.carouselSlideIntervalSeconds}s testIds=$useTestAdIds")

        loadCarouselAds(ctx, placementKey, ids) { loaded ->
            Log.d("AdsDebug", "[carousel] all loads done for $placementKey: loaded=${loaded.size}/${ids.size}")
            mainHandler.post {
                if (loaded.isEmpty()) {
                    Log.w("AdsDebug", "[carousel] $placementKey HIDING — no ads loaded")
                    container.visibility = View.GONE
                    return@post
                }
                val pagerView = LayoutInflater.from(activity)
                    .inflate(R.layout.adore_native_carousel, container, false)
                val pager = pagerView.findViewById<ViewPager2>(R.id.ad_carousel_pager)
                val adapter = NativeAdCarouselAdapter(adLayoutId, binder)
                adapter.setCircular(placement.isCarouselCircular)
                pager.adapter = adapter
                adapter.setAds(loaded)
                if (adapter.isCircular() && loaded.size > 1) {
                    pager.setCurrentItem(adapter.getStartPosition(), false)
                }
                container.removeAllViews()
                container.addView(pagerView)
                container.visibility = View.VISIBLE
                FirebaseAnalyticsEvents.getInstance().logShow(ctx, placementKey, ids.firstOrNull() ?: "", AdType.NATIVE)

                val intervalMs = placement.carouselSlideIntervalSeconds.coerceAtLeast(2) * 1000L
                val session = CarouselSession(pager, adapter, intervalMs)
                carouselSessions[tag] = session
                Log.d("AdsDebug", "[carousel] populated $placementKey adapter (size=${loaded.size}) " +
                    "circular=${adapter.isCircular()} startPos=${if (adapter.isCircular()) adapter.getStartPosition() else 0} " +
                    "intervalMs=$intervalMs")
                if (loaded.size > 1) {
                    Log.d("AdsDebug", "[carousel] starting auto-slide tag=$tag interval=${intervalMs}ms")
                    startSliding(tag, session)
                } else {
                    Log.d("AdsDebug", "[carousel] only 1 ad — no auto-slide for tag=$tag")
                }
                lifecycleOwner?.lifecycle?.addObserver(object : DefaultLifecycleObserver {
                    override fun onDestroy(owner: LifecycleOwner) {
                        stopCarousel(tag)
                        owner.lifecycle.removeObserver(this)
                    }
                })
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
                NativeAdRequest.Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE)).build(),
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
        val request = NativeAdRequest
            .Builder(adUnitId, listOf(NativeAd.NativeAdType.NATIVE))
            .build()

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
                    loadWaterfall(activity, ids, index + 1, placementKey, callback)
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
