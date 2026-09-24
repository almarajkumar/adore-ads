package com.adoreapps.ai.ads.manager

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.util.Log
import java.lang.ref.WeakReference

import com.adoreapps.ai.ads.billing.PurchaseManager
import com.adoreapps.ai.ads.consent.ConsentManager
import com.adoreapps.ai.ads.core.MobileAdsInitializer
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents
import com.adoreapps.ai.ads.wrapper.ApPictureInPictureAd

import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.pip.PictureInPictureAd
import com.google.android.libraries.ads.mobile.sdk.pip.PictureInPictureAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.pip.PictureInPictureAdOptions
import com.google.android.libraries.ads.mobile.sdk.pip.PictureInPictureAdPosition
import com.google.android.libraries.ads.mobile.sdk.pip.PictureInPictureAdPresentationScope
import com.google.android.libraries.ads.mobile.sdk.pip.PictureInPictureAdRequest

/**
 * Picture-in-Picture ad manager (GMA Next-Gen SDK 1.4.0+, AdMob-only).
 *
 * PiP is a floating, movable ad window that stays on top of app content while the user keeps
 * interacting. This manager mirrors [com.adoreapps.ai.ads.core.AppOpenAdManager]: a singleton that
 * tracks the foreground [Activity] via [Application.ActivityLifecycleCallbacks], gates on
 * premium/consent, and reports view/click via [FirebaseAnalyticsEvents].
 *
 * <h3>Scope</h3>
 * Chosen per placement (config), see [configure]:
 * - **SCREEN** — the ad is tied to the [Activity] it was shown from and auto-dismisses when that
 *   activity is destroyed. The show/hide activity lists are ignored.
 * - **APPLICATION** — the ad persists across screen transitions. Its visibility per screen is then
 *   governed by two lists (matched against the activity's *simple* class name):
 *   - `showActivities` (allowlist): if non-empty, the ad is visible ONLY on those activities.
 *   - `hideActivities` (denylist): used only when the allowlist is empty — visible everywhere
 *     EXCEPT those activities.
 *   - both empty → visible on every activity.
 *   The allowlist takes precedence over the denylist.
 *
 * <p>The host screen calls [loadAndShow]. For APPLICATION scope the lifecycle callback then
 * hides/re-shows the ad as the user navigates. All the PiP SDK types below follow the official
 * GMA Next-Gen 1.4.0 Picture-in-Picture API.
 */
@OptIn(com.google.android.libraries.ads.mobile.sdk.common.ExperimentalApi::class)
object PipAdManager : Application.ActivityLifecycleCallbacks {

    @JvmStatic
    fun getInstance(): PipAdManager = this

    private const val TAG = "AdoreAds-NG-PiP"

    @Volatile private var application: Application? = null
    @Volatile private var initialized: Boolean = false

    // ---- Config (set by the app from ads_placements.json / Remote Config via configure()) ----
    @Volatile private var enabled: Boolean = false
    private var adUnitIds: List<String> = emptyList()
    /** true = APPLICATION scope, false = SCREEN scope. */
    @Volatile private var applicationScope: Boolean = false
    @Volatile private var position: String = "default"
    private var showActivities: Set<String> = emptySet()
    private var hideActivities: Set<String> = emptySet()
    @Volatile private var viewEvent: String? = null
    @Volatile private var clickEvent: String? = null

    // ---- State ----
    @Volatile private var currentActivity: Activity? = null
    /** SCREEN scope only: the activity the ad was shown from, so we can destroy on its teardown. */
    private var hostActivityRef: WeakReference<Activity>? = null
    @Volatile private var ad: ApPictureInPictureAd? = null
    @Volatile private var loading: Boolean = false
    @Volatile private var visible: Boolean = false

    /** Register the lifecycle callbacks. Safe to call repeatedly; only the first call binds. */
    @JvmStatic
    fun init(application: Application) {
        if (initialized) return
        this.application = application
        application.registerActivityLifecycleCallbacks(this)
        initialized = true
        Log.i(TAG, "PipAdManager initialized")
    }

    @JvmStatic
    fun isInitialized(): Boolean = initialized

    /**
     * Apply the placement config. The app parses these from `ad_pip_config` (bundled + RC) and
     * passes plain values so ads-core stays untouched. Activity names are SIMPLE class names.
     */
    @JvmStatic
    fun configure(
        adUnitIds: List<String>,
        enabled: Boolean,
        applicationScope: Boolean,
        position: String?,
        showActivities: Collection<String>?,
        hideActivities: Collection<String>?,
        viewEvent: String?,
        clickEvent: String?,
    ) {
        this.adUnitIds = adUnitIds.filter { it.isNotBlank() }
        this.enabled = enabled && this.adUnitIds.isNotEmpty()
        this.applicationScope = applicationScope
        this.position = position?.takeIf { it.isNotBlank() } ?: "default"
        this.showActivities = showActivities?.filter { it.isNotBlank() }?.toHashSet() ?: emptySet()
        this.hideActivities = hideActivities?.filter { it.isNotBlank() }?.toHashSet() ?: emptySet()
        this.viewEvent = viewEvent
        this.clickEvent = clickEvent
        Log.d(TAG, "configured enabled=$enabled scope=${if (applicationScope) "APPLICATION" else "SCREEN"} " +
            "units=${this.adUnitIds.size} show=${this.showActivities} hide=${this.hideActivities}")
    }

    /**
     * Host-screen entry point: load (if needed) and show the PiP ad. For SCREEN scope the ad lives
     * with [activity]; for APPLICATION scope it persists and the lifecycle callback manages it.
     */
    @JvmStatic
    fun loadAndShow(activity: Activity) {
        if (!enabled || !gatesPass()) return
        currentActivity = activity
        val cached = ad
        if (cached != null && !cached.isExpired()) {
            maybeShow(activity)
            return
        }
        load {
            val a = currentActivity ?: return@load
            maybeShow(a)
        }
    }

    /** Remove the ad from the screen (kept in memory; can be re-shown). */
    @JvmStatic
    fun hide() {
        runCatching { ad?.delegate?.hide() }
        visible = false
    }

    /** Destroy the ad and release references. Call when the host is done (SCREEN) or on teardown. */
    @JvmStatic
    fun destroy() {
        runCatching { ad?.delegate?.destroy() }
        ad = null
        visible = false
        hostActivityRef = null
    }

    // =====================================================================================

    private fun load(onLoaded: () -> Unit) {
        if (loading) return
        val ctx = application ?: return
        val unit = adUnitIds.firstOrNull() ?: return
        loading = true
        MobileAdsInitializer.runWhenReady {
            PictureInPictureAd.load(
                PictureInPictureAdRequest.Builder(unit).build(),
                object : AdLoadCallback<PictureInPictureAd> {
                    override fun onAdLoaded(loaded: PictureInPictureAd) {
                        loading = false
                        loaded.adEventCallback = eventCallback()
                        ad = ApPictureInPictureAd(loaded)
                        Log.i(TAG, "PiP ad cached ($unit)")
                        onLoaded()
                    }

                    override fun onAdFailedToLoad(adError: LoadAdError) {
                        loading = false
                        Log.w(TAG, "PiP load failed for $unit: ${adError.message}")
                    }
                },
            )
        }
    }

    /** Show only if the current scope + activity say we should. */
    private fun maybeShow(activity: Activity) {
        if (applicationScope && !shouldShowOn(activity)) return
        showNow(activity)
    }

    private fun showNow(activity: Activity) {
        val a = ad ?: return
        if (visible) return
        val options = PictureInPictureAdOptions.Builder()
            .setPosition(mapPosition(position))
            .setPresentationScope(
                if (applicationScope) PictureInPictureAdPresentationScope.APPLICATION
                else PictureInPictureAdPresentationScope.SCREEN,
            )
            .build()
        runCatching { a.delegate.show(activity, options) }
            .onSuccess {
                visible = true
                if (!applicationScope) hostActivityRef = WeakReference(activity)
            }
            .onFailure { Log.w(TAG, "PiP show failed: ${it.message}") }
    }

    /** APPLICATION scope: hide/re-show for the activity per the allow/deny lists. */
    private fun applyVisibility(activity: Activity) {
        if (!enabled || ad == null) return
        if (shouldShowOn(activity)) {
            if (!visible) showNow(activity)
        } else if (visible) {
            hide()
        }
    }

    private fun shouldShowOn(activity: Activity): Boolean {
        val name = activity.javaClass.simpleName
        return when {
            showActivities.isNotEmpty() -> showActivities.contains(name)
            hideActivities.isNotEmpty() -> !hideActivities.contains(name)
            else -> true
        }
    }

    private fun mapPosition(p: String): PictureInPictureAdPosition = when (p.lowercase()) {
        "top_left" -> PictureInPictureAdPosition.TOP_LEFT
        "top_right" -> PictureInPictureAdPosition.TOP_RIGHT
        "bottom_left" -> PictureInPictureAdPosition.BOTTOM_LEFT
        "bottom_right" -> PictureInPictureAdPosition.BOTTOM_RIGHT
        else -> PictureInPictureAdPosition.DEFAULT
    }

    private fun gatesPass(): Boolean {
        if (PurchaseManager.getInstance().isPurchased) return false
        val app = application ?: return false
        if (!ConsentManager.getInstance(app).canRequestAds()) return false
        return true
    }

    private fun safeLog(event: String?) {
        if (event.isNullOrBlank()) return
        runCatching { FirebaseAnalyticsEvents.getInstance().logEvent(event) }
    }

    private fun eventCallback(): PictureInPictureAdEventCallback =
        object : PictureInPictureAdEventCallback {
            override fun onAdShown() { visible = true; safeLog(viewEvent) }
            override fun onAdHidden() { visible = false }
            override fun onAdImpression() {}
            override fun onAdClicked() { safeLog(clickEvent) }
            override fun onAdShowedFullScreenContent() {}
            override fun onAdDismissedFullScreenContent() { visible = false }
            override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                visible = false
                Log.w(TAG, "PiP show-content failed: ${error.message}")
            }
            override fun onAdPaid(value: AdValue) {}
        }

    // ---- Application.ActivityLifecycleCallbacks ----

    override fun onActivityResumed(activity: Activity) {
        currentActivity = activity
        if (applicationScope) applyVisibility(activity)
    }

    override fun onActivityDestroyed(activity: Activity) {
        // SCREEN scope: the SDK auto-dismisses with the host, but destroy() to free the ad.
        if (!applicationScope && hostActivityRef?.get() === activity) {
            destroy()
        }
        if (currentActivity === activity) currentActivity = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {}
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
}
