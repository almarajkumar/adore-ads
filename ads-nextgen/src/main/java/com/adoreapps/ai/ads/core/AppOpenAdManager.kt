package com.adoreapps.ai.ads.core

import com.adoreapps.ai.ads.core.MobileAdsInitializer

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.adoreapps.ai.ads.event.AdAnalytics
import com.adoreapps.ai.ads.event.AdImpressionEvent
import com.adoreapps.ai.ads.event.AdType
import com.adoreapps.ai.ads.billing.PurchaseManager
import com.adoreapps.ai.ads.consent.ConsentManager
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents
import com.adoreapps.ai.ads.wrapper.ApAppOpenAd
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError

/**
 * App Open ad manager (Next-Gen, AdMob-only).
 *
 * Mirrors the legacy `AppOpenAdManager`: shows an app open ad when the app
 * returns to the foreground, with waterfall over a list of ad unit IDs and
 * a configurable minimum interval between shows.
 *
 * Lifecycle wiring:
 * - Tracks the current foreground [Activity] via [Application.ActivityLifecycleCallbacks].
 * - Listens to [ProcessLifecycleOwner] `onStart` to attempt show on foreground.
 * - Disable resume-show via [disableAppResume] before navigating to ad-unsafe
 *   activities (e.g. while another full-screen ad is showing).
 */
object AppOpenAdManager : Application.ActivityLifecycleCallbacks, DefaultLifecycleObserver {

    @JvmStatic
    fun getInstance(): AppOpenAdManager = this

    private const val TAG = "AdoreAds-NG-AppOpen"
    private const val PLACEMENT_KEY = "APP_OPEN_RESUME"

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var initialized: Boolean = false
    @Volatile private var application: Application? = null

    private var adIds: List<String> = emptyList()

    @Volatile private var loadedAd: ApAppOpenAd? = null
    @Volatile private var loadedAdUnitId: String = ""
    @Volatile private var loading: Boolean = false
    @Volatile private var showing: Boolean = false

    /** Skip the very first foreground (cold start) — mirrors legacy behaviour. */
    @Volatile private var coldStartConsumed: Boolean = false

    @Volatile private var resumeEnabled: Boolean = true

    private val disabledActivities: MutableSet<Class<*>> = mutableSetOf()

    @Volatile private var lastShownAtMs: Long = 0L
    @Volatile var minShowIntervalMs: Long = 4 * 60 * 60 * 1000L // 4h

    @Volatile private var currentActivity: Activity? = null

    @JvmStatic
    @JvmOverloads
    fun init(application: Application, appOpenIds: List<String>, minShowIntervalMs: Long? = null) {
        if (initialized) return
        this.application = application
        this.adIds = appOpenIds
        if (minShowIntervalMs != null) this.minShowIntervalMs = minShowIntervalMs
        application.registerActivityLifecycleCallbacks(this)
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        initialized = true
        Log.i(TAG, "AppOpenAdManager initialized with ${adIds.size} ad unit(s)")
    }

    @JvmStatic
    fun init(application: Application, appOpenId: String) {
        init(application, listOf(appOpenId), null)
    }

    @JvmStatic
    fun isInitialized(): Boolean = initialized

    @JvmStatic
    fun setAdIds(ids: List<String>) {
        adIds = ids.toList()
    }

    @JvmStatic
    fun disableLoadAtActivity(activityClass: Class<*>) {
        disabledActivities.add(activityClass)
    }

    @JvmStatic
    fun enableLoadAtActivities(activityClass: Class<*>) {
        disabledActivities.remove(activityClass)
    }

    @JvmStatic
    fun disableAppResume() {
        resumeEnabled = false
    }

    @JvmStatic
    fun enableAppResume() {
        resumeEnabled = true
    }

    @JvmStatic
    fun isAdAvailable(): Boolean {
        val ad = loadedAd ?: return false
        return !ad.isExpired()
    }

    /** Trigger a fresh load if no ad is cached. */
    @JvmStatic
    fun fetchAd() {
        if (loading) return
        if (isAdAvailable()) return
        if (adIds.isEmpty()) {
            Log.w(TAG, "fetchAd skipped — no ad unit IDs configured")
            return
        }
        loadWaterfall(adIds.distinct(), 0)
    }

    private fun loadWaterfall(ids: List<String>, index: Int) {
        if (index >= ids.size) {
            loading = false
            Log.w(TAG, "App open waterfall exhausted")
            return
        }
        val adUnitId = ids[index]
        val ctx = application ?: return
        loading = true
        AdAnalytics.sink().onAdRequest(ctx, AdType.APP_OPEN, adUnitId)
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, PLACEMENT_KEY, adUnitId, AdType.APP_OPEN)
        Log.d(TAG, "Loading app open $adUnitId (${index + 1}/${ids.size})")
        val loadStart = System.currentTimeMillis()

        MobileAdsInitializer.runWhenReady {
        AppOpenAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.APP_OPEN, adUnitId)
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                        ctx, PLACEMENT_KEY, adUnitId, AdType.APP_OPEN,
                        System.currentTimeMillis() - loadStart,
                    )
                    loading = false
                    loadedAd = ApAppOpenAd(ad)
                    loadedAdUnitId = adUnitId
                    Log.i(TAG, "App open ad cached")
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w(TAG, "App open load failed for $adUnitId: ${adError.message}")
                    FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                        ctx, PLACEMENT_KEY, adUnitId, AdType.APP_OPEN,
                        -1, "${adError.code.name}: ${adError.message ?: "load failed"}",
                        System.currentTimeMillis() - loadStart,
                    )
                    loadWaterfall(ids, index + 1)
                }
            },
        )
        }
    }

    /** Show the cached ad now if available + appropriate. */
    @JvmStatic
    fun showAdIfAvailable() {
        if (!resumeEnabled) {
            Log.d(TAG, "Resume disabled — skipping show")
            return
        }
        if (showing) return
        // Another full-screen ad is up, or one just closed (returning from it): no app-open now.
        if (com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.isShowingOtherThan(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_APP_OPEN)) {
            Log.d(TAG, "Another full-screen ad is on screen — skipping app-open")
            return
        }
        if (com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.inQuietPeriod()) {
            Log.d(TAG, "An ad just closed (quiet period) — skipping app-open")
            return
        }
        val app = application
        // Premium gate — paid users never see app-open ads.
        if (PurchaseManager.getInstance().isPurchased) {
            if (app != null) {
                FirebaseAnalyticsEvents.getInstance()
                    .logShowBlocked(app, PLACEMENT_KEY, AdType.APP_OPEN, "premium")
            }
            return
        }
        // Consent gate — no UMP consent means no ad.
        if (app != null && !ConsentManager.getInstance(app).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(app, PLACEMENT_KEY, AdType.APP_OPEN, "no_consent")
            return
        }
        val ad = loadedAd
        if (ad == null || ad.isExpired()) {
            loadedAd = null
            fetchAd()
            return
        }
        val activity = currentActivity ?: run {
            Log.w(TAG, "No current activity — skipping show")
            return
        }
        if (disabledActivities.contains(activity.javaClass)) {
            Log.d(TAG, "Activity ${activity.javaClass.simpleName} is on the disable list — skipping")
            return
        }
        if (System.currentTimeMillis() - lastShownAtMs < minShowIntervalMs && lastShownAtMs > 0L) {
            Log.d(TAG, "Min show interval not elapsed — skipping")
            return
        }
        // Cold-start skip — don't show an app-open on the very first foreground.
        if (!coldStartConsumed) {
            coldStartConsumed = true
            Log.d(TAG, "Cold start — skipping first app-open show")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(application, PLACEMENT_KEY, AdType.APP_OPEN, "cold_start")
            fetchAd()
            return
        }
        val ctx = application ?: return

        // Next-gen fires adEventCallback on background threads. The state
        // updates and fetchAd() call below are thread-safe (volatile flags +
        // SharedPreferences), so no main-thread bounce is strictly required —
        // but if we ever expose user callbacks here, wrap them in
        // mainHandler.post { ... } as the other managers do.
        val shownAdUnitId = loadedAdUnitId
        ad.delegate.adEventCallback = object : AppOpenAdEventCallback {
            override fun onAdShowedFullScreenContent() {
                showing = true
                FirebaseAnalyticsEvents.getInstance()
                    .logShow(ctx, PLACEMENT_KEY, shownAdUnitId, AdType.APP_OPEN)
            }

            override fun onAdDismissedFullScreenContent() {
                AdAnalytics.sink().onAdClosed(ctx, AdType.APP_OPEN, "")
                FirebaseAnalyticsEvents.getInstance()
                    .logDismissed(ctx, PLACEMENT_KEY, shownAdUnitId, AdType.APP_OPEN)
                showing = false
                com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markClosed(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_APP_OPEN)
                loadedAd = null
                lastShownAtMs = System.currentTimeMillis()
                mainHandler.post { fetchAd() }
            }

            override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                AdAnalytics.sink().onAdShowFailed(
                    ctx, AdType.APP_OPEN, "", error.message ?: "show failed"
                )
                FirebaseAnalyticsEvents.getInstance().logShowFailed(
                    ctx, PLACEMENT_KEY, shownAdUnitId, AdType.APP_OPEN,
                    -1, "${error.code.name}: ${error.message ?: "show failed"}",
                )
                showing = false
                com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.cancelShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_APP_OPEN)
                loadedAd = null
                mainHandler.post { fetchAd() }
            }

            override fun onAdImpression() {
                AdAnalytics.sink().onAdImpression(
                    ctx,
                    AdImpressionEvent.Builder()
                        .setAdType(AdType.APP_OPEN)
                        .build(),
                )
                FirebaseAnalyticsEvents.getInstance()
                    .logImpression(ctx, PLACEMENT_KEY, shownAdUnitId, AdType.APP_OPEN)
            }

            override fun onAdClicked() {
                AdAnalytics.sink().onAdClicked(ctx, AdType.APP_OPEN, "")
                FirebaseAnalyticsEvents.getInstance()
                    .logClick(ctx, PLACEMENT_KEY, shownAdUnitId, AdType.APP_OPEN)
            }

            override fun onAdPaid(adValue: AdValue) {
                // Impression-level ad revenue → sink (paid_ad_impression, no value: the automatic ad_impression carries the revenue).
                AdAnalytics.sink().onAdPaid(
                    ctx,
                    AdImpressionEvent.Builder()
                        .setAdType(AdType.APP_OPEN)
                        .setAdUnitId(shownAdUnitId)
                        .setValueMicros(adValue.valueMicros)
                        .setCurrencyCode(adValue.currencyCode)
                        .setPrecision(adValue.precisionType.name)
                        .build(),
                )
                FirebaseAnalyticsEvents.getInstance().logPaid(
                    ctx, PLACEMENT_KEY, shownAdUnitId, AdType.APP_OPEN,
                    adValue.valueMicros, adValue.currencyCode, adValue.precisionType.name, null,
                )
            }
        }
        try {
            com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_APP_OPEN)
            ad.delegate.show(activity)
        } catch (t: Throwable) {
            Log.e(TAG, "show() threw", t)
            com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.cancelShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_APP_OPEN)
            showing = false
            loadedAd = null
            fetchAd()
        }
    }

    // ---------- ProcessLifecycleOwner ----------

    override fun onStart(owner: LifecycleOwner) {
        mainHandler.post { showAdIfAvailable() }
    }

    // ---------- Application.ActivityLifecycleCallbacks ----------

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityStarted(activity: Activity) {
        currentActivity = activity
    }
    override fun onActivityResumed(activity: Activity) {
        currentActivity = activity
    }
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {
        if (currentActivity === activity) currentActivity = null
    }
}
