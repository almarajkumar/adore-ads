package com.google.android.ads.googlebannerrefresh

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.AttributeSet
import android.util.Log
import android.widget.FrameLayout
import com.adoreapps.ai.ads.core.MobileAdsInitializer
import com.google.android.libraries.ads.mobile.sdk.banner.AdSize
import com.google.android.libraries.ads.mobile.sdk.banner.AdView
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAd
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.banner.BannerAdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.common.ResponseInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Next-Gen (ads-mobile-sdk) port of Google's GoogleBannerRefresh plugin.
 *
 * Preloads a buffer of banners via the one-shot [BannerAd.load] (these do NOT auto-refresh,
 * unlike the auto-refreshing [AdView.loadAd] path), then rotates them into a single [AdView]
 * on a per-ad-source, client-side timer. The displayed ad's served ad-source id
 * ([ResponseInfo.getLoadedAdSourceResponseInfo]) picks the next refresh rate from
 * [BannerRefreshConfiguration]. Manual impressions are enabled so each swapped-in ad records
 * its impression at display time, not at load time.
 *
 * Public surface mirrors the legacy plugin: set [adUnitId], [setAdSize], [setConfiguration],
 * then [load]. Call [pause]/[resume] with the host lifecycle and [destroy] in onDestroy.
 */
class BannerRefreshView
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    var adUnitId: String? = null

    private var adSize: AdSize? = null
    private var configuration: BannerRefreshConfiguration = BannerRefreshConfiguration.Builder().build()

    private val adView = AdView(context)
    private val buffer = ArrayDeque<BannerAd>()
    private var current: BannerAd? = null
    private var inFlight = 0

    private var started = false
    private var paused = false
    private var destroyed = false
    private var firstDisplayed = false
    private var backoffSeconds = INITIAL_BACKOFF_SECONDS

    /** Invoked once, when the first ad is displayed (e.g. to hide a shimmer placeholder). */
    var onFirstDisplay: (() -> Unit)? = null

    /**
     * Ad lifecycle events for analytics — the same funnel the regular (AdView) banner path
     * reports: request → loaded / failed → impression → click → paid, plus buffered ads that
     * were thrown away without ever being shown. Without it a smart-refresh banner is invisible
     * to every reporting sink (no request, impression or revenue events at all).
     *
     * Callbacks may arrive off the main thread (the SDK's ad event callbacks do); a listener
     * that throws is caught and logged so it can never break ad delivery.
     */
    interface Listener {
        fun onAdRequested(adUnitId: String) {}
        fun onAdLoaded(adUnitId: String, ad: BannerAd, latencyMs: Long) {}
        fun onAdFailedToLoad(adUnitId: String, error: LoadAdError, latencyMs: Long) {}
        fun onAdImpression(adUnitId: String, ad: BannerAd) {}
        fun onAdClicked(adUnitId: String, ad: BannerAd) {}
        fun onAdPaid(adUnitId: String, ad: BannerAd, value: AdValue) {}
        /** A loaded ad destroyed without being displayed; [reason] is [WASTED_SCREEN_LEFT]. */
        fun onAdWasted(adUnitId: String, ad: BannerAd, reason: String) {}
    }

    var listener: Listener? = null

    private inline fun report(block: Listener.() -> Unit) {
        val l = listener ?: return
        try {
            l.block()
        } catch (t: Throwable) {
            Log.w(TAG, "listener threw", t)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var refreshJob: Job? = null

    /** The [ResponseInfo] of the ad currently on screen, or null before the first ad shows. */
    val responseInfo: ResponseInfo?
        get() = current?.getResponseInfo()

    init {
        addView(adView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun setAdSize(size: AdSize) {
        adSize = size
    }

    fun setConfiguration(config: BannerRefreshConfiguration) {
        configuration = config
    }

    /** Fill the buffer, display the first ad, and begin the refresh cycle. Call once. */
    fun load() {
        if (destroyed || started) return
        if (adUnitId.isNullOrEmpty() || adSize == null) {
            Log.w(TAG, "load() requires adUnitId and adSize to be set first")
            return
        }
        started = true
        fillBuffer()
    }

    // ---- buffer ----------------------------------------------------------------------------

    private fun slotsInUse(): Int = buffer.size + inFlight + if (current != null) 1 else 0

    private fun fillBuffer() {
        if (destroyed) return
        while (slotsInUse() < configuration.adsBufferSize) loadOne()
    }

    private fun loadOne() {
        val unit = adUnitId ?: return
        val size = adSize ?: return
        inFlight++
        val request =
            BannerAdRequest.Builder(unit, size)
                .setManualImpressionEnabled(true)
                .build()
        MobileAdsInitializer.runWhenReady {
            val loadStart = System.currentTimeMillis()
            report { onAdRequested(unit) }
            BannerAd.load(
                request,
                object : AdLoadCallback<BannerAd> {
                    override fun onAdLoaded(ad: BannerAd) {
                        val latency = System.currentTimeMillis() - loadStart
                        report { onAdLoaded(unit, ad, latency) }
                        // Impression / click / revenue for this ad — set at load, so they fire
                        // whenever it is swapped in (manual impression) and clicked later.
                        ad.adEventCallback = object : BannerAdEventCallback {
                            override fun onAdImpression() {
                                report { onAdImpression(unit, ad) }
                            }

                            override fun onAdClicked() {
                                report { onAdClicked(unit, ad) }
                            }

                            override fun onAdPaid(adValue: AdValue) {
                                report { onAdPaid(unit, ad, adValue) }
                            }

                            override fun onAdShowedFullScreenContent() {}

                            override fun onAdDismissedFullScreenContent() {}

                            override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {}
                        }
                        onMain {
                            inFlight--
                            if (destroyed) {
                                report { onAdWasted(unit, ad, WASTED_SCREEN_LEFT) }
                                runCatching { ad.destroy() }
                                return@onMain
                            }
                            backoffSeconds = INITIAL_BACKOFF_SECONDS
                            buffer.addLast(ad)
                            // First ad in → show it immediately and start rotating.
                            if (current == null && !paused) rotate()
                        }
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        val latency = System.currentTimeMillis() - loadStart
                        report { onAdFailedToLoad(unit, error, latency) }
                        onMain {
                            inFlight--
                            if (destroyed) return@onMain
                            Log.w(TAG, "banner load failed: ${error.message}")
                            scheduleBackoffRefill()
                        }
                    }
                },
            )
        }
    }

    // ---- rotation --------------------------------------------------------------------------

    private fun rotate() {
        if (destroyed || paused) return
        val next = buffer.removeFirstOrNull()
        if (next == null) {
            // Nothing buffered yet; make sure more are loading.
            fillBuffer()
            return
        }
        val activity = activity()
        if (activity == null) {
            // registerBannerAd needs an Activity; retry shortly (e.g. view not attached yet).
            buffer.addFirst(next)
            refreshJob?.cancel()
            refreshJob = scope.launch {
                delay(1000L)
                rotate()
            }
            return
        }
        val previous = current
        runCatching {
            adView.unregisterBannerAd()
            adView.registerBannerAd(next, activity)
            next.recordManualImpression()
            adView.resize(next.getAdSize())
        }.onFailure { Log.w(TAG, "display failed", it) }
        current = next
        previous?.let { old -> runCatching { old.destroy() } }
        if (!firstDisplayed) {
            firstDisplayed = true
            runCatching { onFirstDisplay?.invoke() }
        }
        fillBuffer()
        scheduleNextRefresh(next)
    }

    private fun scheduleNextRefresh(ad: BannerAd) {
        val sourceId = runCatching { ad.getResponseInfo()?.loadedAdSourceResponseInfo?.id }.getOrNull()
        val rate =
            sourceId?.let { configuration.adSourceRefreshRatesInSeconds[it] }
                ?: configuration.defaultRefreshRateInSeconds
        Log.d(TAG, "next refresh in ${rate}s (adSourceId=${sourceId ?: "?"})")
        refreshJob?.cancel()
        refreshJob =
            scope.launch {
                delay(rate * 1000L)
                rotate()
            }
    }

    private fun scheduleBackoffRefill() {
        val wait = backoffSeconds
        backoffSeconds = (backoffSeconds * 2).coerceAtMost(MAX_BACKOFF_SECONDS)
        scope.launch {
            delay(wait * 1000L)
            if (!destroyed) fillBuffer()
        }
    }

    // ---- lifecycle -------------------------------------------------------------------------

    /** Pause refreshing (call from the host's onPause). */
    fun pause() {
        paused = true
        refreshJob?.cancel()
    }

    /** Resume refreshing (call from the host's onResume). */
    fun resume() {
        if (destroyed) return
        paused = false
        val shown = current
        if (shown == null) {
            if (buffer.isNotEmpty()) rotate() else fillBuffer()
        } else {
            scheduleNextRefresh(shown)
        }
    }

    /** Release everything. Call from onDestroy; also runs automatically on detach. */
    fun destroy() {
        if (destroyed) return
        destroyed = true
        refreshJob?.cancel()
        // Buffered ads that never made it on screen: report them as wasted, then release.
        val unit = adUnitId.orEmpty()
        buffer.forEach { ad ->
            report { onAdWasted(unit, ad, WASTED_SCREEN_LEFT) }
            runCatching { ad.destroy() }
        }
        buffer.clear()
        current?.let { runCatching { it.destroy() } }
        current = null
        runCatching { adView.destroy() }
        scope.cancel()
    }

    override fun onDetachedFromWindow() {
        destroy()
        super.onDetachedFromWindow()
    }

    // ---- helpers ---------------------------------------------------------------------------

    private fun onMain(block: () -> Unit) {
        post { block() }
    }

    private fun activity(): Activity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    companion object {
        /** [Listener.onAdWasted] reason: the view was destroyed while the ad sat in the buffer. */
        const val WASTED_SCREEN_LEFT = "screen_left"

        private const val TAG = "NGBannerRefresh"
        const val INITIAL_BACKOFF_SECONDS = 2L
        const val MAX_BACKOFF_SECONDS = 60L
    }
}
