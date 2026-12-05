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
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Interstitial ad manager (Next-Gen, AdMob-only).
 *
 * On-demand model (no continuous Google preloading):
 *   1. Gates — premium / consent / placement / cooldown (cooldown bypassable per placement).
 *   2. **Salvage-first** — reuse any interstitial that was loaded earlier but never shown
 *      (late fill after budget, or activity gone at show time). Cross-placement, capped, TTL'd.
 *   3. Optional JIT preload poll — only hits if [AdPreloadManager.startInterstitial] was armed
 *      for this placement (off by default; the manual/JIT preload path is opt-in).
 *   4. **Overall budget** — one deadline ([interstitialTimeoutMs], default 60s) for the whole
 *      waterfall. Priority-1 → priority-2 (…) load on demand; first fill within the window is
 *      shown. A fill that lands *after* the deadline is salvaged, not discarded.
 *   5. **Give up** — on budget expiry or an exhausted waterfall, show a cached default-pool ad
 *      if one is ready (never waits for a default load); otherwise navigate.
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
    /**
     * Overall budget (ms) for a single placement request to produce a shown ad. The whole
     * waterfall runs inside this window; when it elapses the request gives up (default pool
     * or navigate) and any later fill is salvaged. Default 60s — a ceiling, not a typical
     * wait: real bidding loads resolve in seconds and a no-fill returns fast. RC-tunable via
     * the generated `setInterstitialTimeoutMs(...)`.
     */
    @Volatile var interstitialTimeoutMs: Long = AdConstants.DEFAULT_INTERSTITIAL_TIMEOUT_MS

    /**
     * Default hold (ms) applied between an ad becoming ready and [InterstitialAd.show]. It exists
     * so a caller showing a "loading ad" dialog can present it as a short, deliberate beat that
     * appears only once an ad is actually in hand — never over the load itself. The load stays
     * silent; the beat starts at fill. `onAdLoaded` fires the instant the ad is ready (before the
     * hold), so the caller shows its dialog then; the ad appears after the hold. Default 0 (off).
     * Callers pass a per-request value via the delay-carrying [loadAndShowByPlacement] overload.
     */
    @Volatile var interstitialPreShowDelayMs: Long = 0L

    @Volatile private var useTestAdIds: Boolean = false
    @Volatile private var appContext: Context? = null

    @JvmStatic
    fun populateFromConfig(config: AdoreAdsConfig) {
        placements.clear()
        placements.putAll(config.interstitialPlacements)
        useTestAdIds = config.isUseTestAdIds
        cooldownSeconds = config.interstitialCooldownSeconds
        Log.i(TAG, "Populated ${placements.size} interstitial placement(s) " +
            "| cooldown=${cooldownSeconds}s | budget=${interstitialTimeoutMs}ms | testIds=$useTestAdIds")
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
     * Resolve placement → premium/consent gate → cooldown → salvage/waterfall → show.
     * Calls back via [AdFinished] when the ad closes (or fails / is skipped).
     */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        adFinished: AdFinished,
    ) = startRequest(activity, placementKey, adFinished, null, interstitialPreShowDelayMs)

    /** Variant taking [AdCallback] for fine-grained event notifications. */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        callback: AdCallback,
    ) = startRequest(activity, placementKey, null, callback, interstitialPreShowDelayMs)

    /**
     * As above, but with a per-request pre-show hold. Pass 0 to show the instant the ad is ready
     * (default behaviour); pass e.g. 2500 to hold the ready ad ~2.5s so a caller can present a
     * brief "loading ad" beat — shown from [AdCallback.onAdLoaded] — over the hold, not the load.
     */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        callback: AdCallback,
        preShowDelayMs: Long,
    ) = startRequest(activity, placementKey, null, callback, preShowDelayMs)

    /**
     * Unified request path for both callback surfaces. Exactly one of [adFinished] / [callback]
     * is non-null; every terminal helper is null-safe so the two surfaces map cleanly:
     * "proceed without an ad" → [proceed]; "no ad, treat as failure" → [failNoAd].
     */
    private fun startRequest(
        activity: Activity,
        placementKey: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
        preShowDelayMs: Long,
    ) {
        attachContext(activity)
        val ctx = activity.applicationContext

        // Premium gate — paid users proceed without an ad.
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "premium")
            proceed(adFinished, callback)
            return
        }
        // Consent gate — no UMP consent means no ad request.
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "no_consent")
            proceed(adFinished, callback)
            return
        }
        // Another ad system's full-screen ad (e.g. an AutoAds app-open) is on screen: never stack —
        // proceed as if this one closed.
        if (com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.isShowingOtherThan(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_INTERSTITIAL)) {
            Log.d(TAG, "Another full-screen ad is on screen — skipping '$placementKey'")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "other_ad_showing")
            proceed(adFinished, callback)
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Placement '$placementKey' missing/disabled/empty")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "no_placement")
            failNoAd(adFinished, callback, "Placement '$placementKey' not loadable")
            return
        }
        if (!placement.isBypassCooldownCheck && isCooldownActive()) {
            Log.d(TAG, "Cooldown active — skipping '$placementKey'")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "cooldown")
            proceed(adFinished, callback)
            return
        }

        // (Opt-in) shared global preloader path — unchanged. Dead unless a placement sets
        // preloadEnabled=true AND the shared Google preloader was started. Left intact for
        // apps that opt in; the on-demand path below is the default.
        if (placement.isPreloadEnabled) {
            AdPreloadManager.pollGlobalInterstitial()?.let { preloaded ->
                FirebaseAnalyticsEvents.getInstance().logCacheHit(ctx, placementKey, "global", AdType.INTERSTITIAL)
                mainHandler.post {
                    callback?.onResultInterstitialAd(ApInterstitialAd(preloaded))
                    showOnMain(activity, preloaded, placementKey, "global", adFinished, callback, preShowDelayMs)
                }
                return
            }
            onGiveUp(activity, placementKey, adFinished, callback, preShowDelayMs)
            return
        }

        // 1) Salvage-first — reuse a loaded-but-unshown ad from any earlier placement.
        SalvageCache.poll()?.let { salvaged ->
            Log.d("AdsDebug", "[inter] $placementKey salvage HIT")
            FirebaseAnalyticsEvents.getInstance().logCacheHit(ctx, placementKey, "salvage", AdType.INTERSTITIAL)
            mainHandler.post {
                callback?.onResultInterstitialAd(ApInterstitialAd(salvaged))
                showOnMain(activity, salvaged, placementKey, "salvage", adFinished, callback, preShowDelayMs)
            }
            return
        }

        // 2) JIT preload poll — only hits if this placement was explicitly warmed (opt-in).
        AdPreloadManager.pollInterstitial(ctx, placementKey)?.let { preloaded ->
            FirebaseAnalyticsEvents.getInstance()
                .logCacheHit(ctx, placementKey, placement.adUnitIds.firstOrNull() ?: "", AdType.INTERSTITIAL)
            mainHandler.post {
                callback?.onResultInterstitialAd(ApInterstitialAd(preloaded))
                showOnMain(activity, preloaded, placementKey, placement.adUnitIds.firstOrNull() ?: "", adFinished, callback, preShowDelayMs)
            }
            return
        }

        // 3) On-demand waterfall inside one overall budget window.
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_INTERSTITIAL_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        val budgetMs = interstitialTimeoutMs
        val deadlineAt = System.currentTimeMillis() + budgetMs
        val done = AtomicBoolean(false)
        val giveUp = Runnable {
            if (done.compareAndSet(false, true)) {
                Log.d("AdsDebug", "[inter] $placementKey budget elapsed (${budgetMs}ms) — giving up")
                onGiveUp(activity, placementKey, adFinished, callback, preShowDelayMs)
            }
        }
        mainHandler.postDelayed(giveUp, budgetMs)
        loadWaterfall(activity, ids, 0, placementKey, deadlineAt, done, giveUp, adFinished, callback, preShowDelayMs)
    }

    private fun loadWaterfall(
        activity: Activity,
        ids: List<String>,
        index: Int,
        placementKey: String,
        deadlineAt: Long,
        done: AtomicBoolean,
        giveUp: Runnable,
        adFinished: AdFinished?,
        callback: AdCallback?,
        preShowDelayMs: Long,
    ) {
        if (done.get()) return
        val ctx = activity.applicationContext
        if (index >= ids.size) {
            // Waterfall exhausted before the budget elapsed — give up now.
            if (done.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(giveUp)
                Log.w(TAG, "Interstitial waterfall exhausted for '$placementKey'")
                onGiveUp(activity, placementKey, adFinished, callback, preShowDelayMs)
            }
            return
        }
        if (System.currentTimeMillis() >= deadlineAt) {
            // Out of time — the scheduled giveUp will fire; don't start another load.
            return
        }
        val adUnitId = ids[index]
        AdAnalytics.sink().onAdRequest(ctx, AdType.INTERSTITIAL, adUnitId)
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.INTERSTITIAL)
        Log.d(TAG, "Loading interstitial $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")

        val loadStart = System.currentTimeMillis()
        MobileAdsInitializer.runWhenReady {
        InterstitialAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    // Budget already elapsed (or another attempt won) — salvage, don't show.
                    if (done.get() || !done.compareAndSet(false, true)) {
                        Log.d("AdsDebug", "[inter] $placementKey late fill on $adUnitId — salvaged")
                        SalvageCache.offer(ad)
                        return
                    }
                    mainHandler.removeCallbacks(giveUp)
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.INTERSTITIAL, adUnitId)
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                        ctx, placementKey, adUnitId, AdType.INTERSTITIAL,
                        System.currentTimeMillis() - loadStart,
                    )
                    mainHandler.post {
                        callback?.onResultInterstitialAd(ApInterstitialAd(ad))
                        showOnMain(activity, ad, placementKey, adUnitId, adFinished, callback, preShowDelayMs)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    if (done.get()) return
                    Log.w(TAG, "Interstitial load failed for $adUnitId: ${adError.message}")
                    FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                        ctx, placementKey, adUnitId, AdType.INTERSTITIAL,
                        -1, "${adError.code.name}: ${adError.message ?: "load failed"}",
                        System.currentTimeMillis() - loadStart,
                    )
                    // Try the next priority within the same budget window.
                    loadWaterfall(activity, ids, index + 1, placementKey, deadlineAt, done, giveUp, adFinished, callback, preShowDelayMs)
                }
            },
        )
        }
    }

    /**
     * Give-up path: show a cached default-pool ad if one is ready (never blocks on a default
     * load), else proceed to the next screen. Refills the pool in the background either way.
     */
    private fun onGiveUp(
        activity: Activity,
        placementKey: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
        preShowDelayMs: Long,
    ) {
        val ctx = activity.applicationContext
        val pooled = DefaultAdPool.consumeDefaultInterstitialAd(activity)
        if (pooled != null) {
            Log.d("AdsDebug", "[inter] $placementKey give-up — using DefaultAdPool")
            // Report the pool's real ad unit: with "" its show, impression and revenue landed on no
            // unit at all and could not be matched to AdMob's default_interstitial unit.
            val poolUnit = com.adoreapps.ai.ads.AdoreAds.getInstance().getConfig()
                ?.defaultInterstitialAdId.orEmpty()
            FirebaseAnalyticsEvents.getInstance()
                .logFallbackUsed(ctx, placementKey, poolUnit, AdType.INTERSTITIAL, "default_pool")
            mainHandler.post {
                callback?.onResultInterstitialAd(ApInterstitialAd(pooled))
                showOnMain(activity, pooled, placementKey, poolUnit, adFinished, callback, preShowDelayMs)
            }
            return
        }
        Log.d("AdsDebug", "[inter] $placementKey give-up — no ad available, navigating")
        mainHandler.post { failNoAd(adFinished, callback, "No fill within budget") }
    }

    private fun showOnMain(
        activity: Activity,
        ad: InterstitialAd,
        placementKey: String,
        adUnitId: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
        preShowDelayMs: Long,
    ) {
        val ctx = activity.applicationContext
        if (activity.isFinishing || activity.isDestroyed) {
            // Host gone before we could show — the ad is still fresh, so keep it for reuse
            // instead of wasting the fill.
            Log.w(TAG, "Activity not in valid state — salvaging interstitial for reuse")
            SalvageCache.offer(ad)
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(ctx, placementKey, AdType.INTERSTITIAL, "activity_destroyed")
            mainHandler.post {
                adFinished?.onAdFailed()
                callback?.onAdClosed()
                callback?.onNextScreen()
            }
            return
        }
        ad.adEventCallback = object : InterstitialAdEventCallback {
            override fun onAdShowedFullScreenContent() {
                FirebaseAnalyticsEvents.getInstance().logShow(ctx, placementKey, adUnitId, AdType.INTERSTITIAL)
                mainHandler.post { callback?.onAdShowedFullScreenContent() }
            }

            override fun onAdDismissedFullScreenContent() {
                AdAnalytics.sink().onAdClosed(ctx, AdType.INTERSTITIAL, adUnitId)
                FirebaseAnalyticsEvents.getInstance().logDismissed(ctx, placementKey, adUnitId, AdType.INTERSTITIAL)
                com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markClosed(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_INTERSTITIAL)
                stampCooldown()
                mainHandler.post {
                    callback?.onAdDismissedFullScreenContent()
                    callback?.onAdClosed()
                    callback?.onNextScreen()
                    adFinished?.onAdFinished()
                }
            }

            override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                // show() was called — the ad is spent and cannot be reshown, so do NOT salvage.
                com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.cancelShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_INTERSTITIAL)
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

            override fun onAdPaid(adValue: AdValue) {
                // Impression-level ad revenue → sink (paid_ad_impression, no value: the automatic ad_impression carries the revenue).
                AdAnalytics.sink().onAdPaid(
                    ctx,
                    AdImpressionEvent.Builder()
                        .setAdType(AdType.INTERSTITIAL)
                        .setAdUnitId(adUnitId)
                        .setValueMicros(adValue.valueMicros)
                        .setCurrencyCode(adValue.currencyCode)
                        .setPrecision(adValue.precisionType.name)
                        .build(),
                )
                FirebaseAnalyticsEvents.getInstance().logPaid(
                    ctx, placementKey, adUnitId, AdType.INTERSTITIAL,
                    adValue.valueMicros, adValue.currencyCode, adValue.precisionType.name, null,
                )
            }
        }

        // Signal "ad is in hand" now — a caller (e.g. a loading-ad dialog) hooks onAdLoaded to
        // start its pre-show beat here, then the ad appears after the hold below. Fired for every
        // path (fresh fill, cache hit, salvage, default pool) so the beat timing is consistent.
        mainHandler.post { callback?.onAdLoaded() }

        val delay = preShowDelayMs.coerceAtLeast(0L)
        if (delay == 0L) {
            showCoordinated(activity, ad, placementKey, adFinished, callback)
            return
        }
        // Hold the ready ad briefly so the caller's beat is visible, then show. If the host went
        // away during the hold, salvage the still-fresh ad instead of showing into a dead window.
        mainHandler.postDelayed({
            if (activity.isFinishing || activity.isDestroyed) {
                Log.w(TAG, "Host gone during pre-show hold — salvaging interstitial for reuse")
                SalvageCache.offer(ad)
                FirebaseAnalyticsEvents.getInstance()
                    .logShowBlocked(ctx, placementKey, AdType.INTERSTITIAL, "activity_destroyed")
                adFinished?.onAdFailed()
                callback?.onAdClosed()
                callback?.onNextScreen()
            } else {
                showCoordinated(activity, ad, placementKey, adFinished, callback)
            }
        }, delay)
    }

    /**
     * Show through the shared full-screen ad record: if another system's ad came up meanwhile, keep
     * this one for later (salvage) and proceed; otherwise mark it as on screen BEFORE show(), so the
     * other system sees it at once (some mediation networks report "shown" late, after their own ad
     * screen opened — which AutoAds could otherwise take for a navigation).
     */
    private fun showCoordinated(
        activity: Activity,
        ad: InterstitialAd,
        placementKey: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
    ) {
        if (com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.isShowingOtherThan(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_INTERSTITIAL)) {
            Log.d(TAG, "Another full-screen ad came up — keeping '$placementKey' for later")
            SalvageCache.offer(ad)
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.INTERSTITIAL, "other_ad_showing")
            proceed(adFinished, callback)
            return
        }
        com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_INTERSTITIAL)
        try {
            ad.show(activity)
        } catch (t: Throwable) {
            com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.cancelShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_INTERSTITIAL)
            throw t
        }
    }

    /** Terminal: no ad shown, but proceed to the next screen (not a failure). */
    private fun proceed(adFinished: AdFinished?, callback: AdCallback?) {
        mainHandler.post {
            adFinished?.onAdFinished()
            callback?.onNextScreen()
        }
    }

    /** Terminal: no ad available — surface as a load failure, then proceed. */
    private fun failNoAd(adFinished: AdFinished?, callback: AdCallback?, reason: String) {
        adFinished?.onAdFailed()
        callback?.onAdFailedToLoad(ApAdError.unknown(reason))
        callback?.onNextScreen()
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

    /**
     * Cross-placement pool of interstitials that were loaded but never shown — a late fill
     * that arrived after the budget elapsed, or an ad whose host activity was gone at show
     * time. The next placement request consumes from here first (salvage-first), so a paid
     * fill is never wasted. Capped small with a TTL so stale ads are dropped.
     */
    private object SalvageCache {
        private const val MAX = 2
        private val deque = ConcurrentLinkedDeque<Pair<InterstitialAd, Long>>()

        fun offer(ad: InterstitialAd) {
            dropExpired()
            while (deque.size >= MAX) deque.pollFirst()   // drop oldest to make room
            deque.offerLast(ad to System.currentTimeMillis())
            Log.d("AdsDebug", "[salvage] offer -> size=${deque.size}")
        }

        fun poll(): InterstitialAd? {
            dropExpired()
            val entry = deque.pollFirst()
            Log.d("AdsDebug", "[salvage] poll -> ${if (entry != null) "HIT" else "MISS"} | remaining=${deque.size}")
            return entry?.first
        }

        private fun dropExpired() {
            val now = System.currentTimeMillis()
            val it = deque.iterator()
            while (it.hasNext()) {
                if (now - it.next().second > AdConstants.AD_EXPIRY_MS) it.remove()
            }
        }
    }
}
