package com.gtech.sellside.autoads

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString
import com.google.android.libraries.ads.mobile.sdk.MobileAds
import com.google.android.libraries.ads.mobile.sdk.common.RequestConfiguration
import com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig
import com.google.firebase.FirebaseApp
import com.gtech.sellside.autoads.AutoAds.Companion.initialize
import com.gtech.sellside.autoads.internal.AdStateManager
import com.gtech.sellside.autoads.internal.AdSystemFactory
import com.gtech.sellside.autoads.internal.DailyAdsShownStore
import com.gtech.sellside.autoads.internal.AppEventMonitor
import com.gtech.sellside.autoads.internal.DefaultAdSystemFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


/**
 * Host-controlled gate evaluated before every AutoAds show. Return false to suppress all ads (e.g.
 * for premium users, or when consent isn't granted). Called on the main thread at show time, so it
 * always reflects the current state. SAM-convertible from a Java lambda.
 */
fun interface AdGate {
  fun allowed(): Boolean
}

/**
 * A singleton class responsible for automatically managing and displaying ads within an app.
 *
 * This class handles the logic for showing ads, such as interstitial ads, based on user
 * navigation patterns (e.g., after a certain number of screen transitions). It must be
 * initialized once in your [Application.onCreate] method using [AutoAds.initialize].
 *
 * After initialization, you can retrieve the instance using [AutoAds.getInstance] to interact
 * with its features, such as manually showing an ad with [showInterstitialAd].
 */
class AutoAds private constructor(
  private val appContext: Context,
  private val adConfigProvider: AdConfigProvider,
  private val appEventMonitor: AppEventMonitor,
  private val adSystemFactory: AdSystemFactory,
  managerScope: CoroutineScope,
  iODispatcher: CoroutineDispatcher,
) {

  companion object {
    @Volatile
    private var INSTANCE: AutoAds? = null

    private var initDeferred = CompletableDeferred<Unit>()

    /** How often to poll MobileAds.isInitialized while waiting for the SDK to be ready. */
    private const val INIT_READY_POLL_MS = 250L
    /** Absolute backstop: proceed even if the SDK never reports initialized (should not happen). */
    private const val INIT_READY_MAX_WAIT_MS = 60000L

    private val configJson = Json { ignoreUnknownKeys = true }

    /**
     * Parse an [AdConfig] JSON string (same shape as the "auto_ads_config" Remote Config value)
     * into an [AdConfig], or null when blank/invalid. Lets the host app own Remote Config and feed
     * the parsed config into [initializeWithLocalConfig], instead of AutoAds fetching RC itself
     * (which would fight the host's own fetch/activate strategy).
     */
    @JvmStatic
    fun parseAdConfig(jsonString: String?): AdConfig? {
      if (jsonString.isNullOrBlank()) return null
      return try {
        configJson.decodeFromString<AdConfig>(jsonString)
      } catch (e: Exception) {
        Log.w("AutoAds", "parseAdConfig failed", e)
        null
      }
    }

    internal fun createInstance(
      application: Application,
      appId: String,
      adConfigProvider: AdConfigProvider,
      adSystemFactory: AdSystemFactory,
      managerScope: CoroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
      iODispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) {
      if (INSTANCE == null) {
        synchronized(this) {
          val context = application.baseContext
          // Gate preloading on the SDK being genuinely READY. Starting InterstitialAdPreloader
          // before MobileAds is initialized makes start() silently fail (it does NOT retry), so the
          // buffer stays permanently empty and pollAd() always returns null. The host (adore-ads)
          // owns GMA init and its mediation can take several seconds, so a fixed timeout is wrong —
          // instead we complete the init gate the moment MobileAds.isInitialized is true.
          //
          // We also register a MobileAds.initialize with setNativeValidatorDisabled() (idempotent;
          // keeps the on-screen native ad validator overlay off even though the host already set it)
          // whose callback completes the gate too, in case it fires first.
          val initConfig = InitializationConfig.Builder(appId)
            .setNativeValidatorDisabled()
            .build()
          managerScope.launch(iODispatcher) {
            try {
              if (MobileAds.isInitialized) {
                if (!initDeferred.isCompleted) {
                  Log.i("AutoAds", "MobileAds already initialized by host — starting preloading")
                  initDeferred.complete(Unit)
                }
                return@launch
              }
              MobileAds.initialize(context, initConfig) { _ ->
                if (!initDeferred.isCompleted) {
                  Log.i("AutoAds", "MobileAds.initialize complete — starting preloading")
                  initDeferred.complete(Unit)
                }
              }
            } catch (t: Throwable) {
              Log.w("AutoAds", "MobileAds.initialize threw — proceeding", t)
              if (!initDeferred.isCompleted) initDeferred.complete(Unit)
            }
          }
          // Readiness poll: the robust primary signal. Completes the gate as soon as the SDK reports
          // initialized (handles the case where the host already owns init and our initialize
          // callback never re-fires), with a generous absolute backstop.
          managerScope.launch {
            val deadline = System.currentTimeMillis() + INIT_READY_MAX_WAIT_MS
            while (!initDeferred.isCompleted) {
              if (MobileAds.isInitialized) {
                if (!initDeferred.isCompleted) {
                  Log.i("AutoAds", "MobileAds.isInitialized=true — starting preloading")
                  initDeferred.complete(Unit)
                }
                break
              }
              if (System.currentTimeMillis() >= deadline) {
                Log.w("AutoAds", "MobileAds not reported initialized within " +
                    "${INIT_READY_MAX_WAIT_MS}ms — proceeding anyway")
                if (!initDeferred.isCompleted) initDeferred.complete(Unit)
                break
              }
              kotlinx.coroutines.delay(INIT_READY_POLL_MS)
            }
          }
          val appLifecycle = ProcessLifecycleOwner.get().lifecycle
          val appEventMonitor = AppEventMonitor(application, appLifecycle)
          INSTANCE =
            AutoAds(
              application.applicationContext,
              adConfigProvider,
              appEventMonitor,
              adSystemFactory,
              managerScope,
              iODispatcher
            )
        }
      }
    }

    /**
     * Initializes the AutoAds singleton instance.
     *
     * This method should be called once, typically in your [Application.onCreate].
     *
     * @param application The Application instance.
     * @param appId The AdMob App ID.
     * @param adConfigProvider The [AdConfigProvider] instance that will provide the [AdConfig].
     */
    @JvmStatic
    fun initialize(
      application: Application,
      appId: String,
      adConfigProvider: AdConfigProvider,
    ) {
      createInstance(application, appId, adConfigProvider, DefaultAdSystemFactory())
    }

    /**
     * Initializes the AutoAds singleton with a static, locally defined [AdConfig].
     *
     * The provided config will be used for the lifetime of the app. This method should be called
     * once, typically in your [Application.onCreate].
     *
     * @param application The [Application] context.
     * @param appId The AdMob App ID.
     * @param adConfig The local [AdConfig] to use.
     */
    @JvmStatic
    fun initializeWithLocalConfig(
      application: Application,
      appId: String,
      adConfig: AdConfig,
    ) {
      createInstance(
        application,
        appId,
        LocalAdConfigProvider(adConfig),
        DefaultAdSystemFactory(),
      )
    }

    /**
     * @param application The [Application] context.
     * @param appId The AdMob App ID.
     * @param fallbackConfig The default [AdConfig] to use if remote fetching fails.
     * @param remoteConfigKey The key in Firebase Remote Config holding the ad config JSON. Defaults
     * to "auto_ads_config".
     * @param isStrict Whether to fail fast (full fallback) on unrecognized ad rules. If `true`
     * (default), any unknown rule will trigger a fallback to [fallbackConfig]. If `false`, unknown
     * rules will default to `AdRule.Never`, allowing other rules in the remote config to still work.
     * @param initializeFirebase Whether AutoAds should initialize the default FirebaseApp instance.
     * Defaults to `true`. Set to `false` if Firebase is already initialized in your application.
     */
    @JvmStatic
    @JvmOverloads
    fun initializeWithFirebaseRemoteConfig(
      application: Application,
      appId: String,
      fallbackConfig: AdConfig,
      remoteConfigKey: String = "auto_ads_config",
      isStrict: Boolean = true,
      initializeFirebase: Boolean = true,
    ) {
      if (initializeFirebase) {
        FirebaseApp.initializeApp(application.baseContext)
      }

      val debuggable = application.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
      val adConfigProvider = FirebaseRemoteAdConfigProvider(
        fallbackConfig,
        remoteConfigKey,
        if (debuggable) 10L else 3600L,
        isStrict
      )
      createInstance(application, appId, adConfigProvider, DefaultAdSystemFactory())
    }

    /**
     * Retrieves the singleton instance of the [AutoAds] class.
     *
     * @return The singleton [AutoAds] instance.
     * @throws IllegalStateException if [initialize] has not been called.
     */
    @JvmStatic
    fun getInstance(): AutoAds {
      return checkNotNull(INSTANCE) {
        "AutoAds has not been initialized. Please call AutoAds.initialize() in your Application's onCreate."
      }
    }

    @JvmStatic
    internal fun resetInstance() {
      INSTANCE = null
      initDeferred = CompletableDeferred()
    }
  }

  private val TAG = "AutoAds"


  private val adStateManagers = AdFormat.entries.associateWith {
    AdStateManager(persistence = DailyAdsShownStore(appContext, it.name))
  }

  private var adSystem = adSystemFactory.createDefault(appEventMonitor, adStateManagers)

  init {
    managerScope.launch {
      initDeferred.await()
      val config = withContext(iODispatcher) {
        adConfigProvider.getConfig()
      }
      config.requestConfig?.testDeviceIds?.takeIf { it.isNotEmpty() }?.let { testDeviceIds ->
        val reqConfig = RequestConfiguration.Builder()
          .setTestDeviceIds(testDeviceIds)
          .build()
        MobileAds.setRequestConfiguration(reqConfig)
      }
      val (handlers, rules) = adSystemFactory.createComponents(config)
      Log.i("AutoAdsPreload", "applying configuration — handlers=${handlers.keys} " +
          "interstitialUnit=${config.interstitialAdConfig?.adUnitId}")
      adSystem.updateConfiguration(handlers, rules)
    }
  }

  /**
   * Enable/disable AUTO-showing an interstitial on every screen transition. Default true (AutoAds'
   * navigation-driven behavior). Set false when the host app has its own interstitial placement
   * strategy and drives shows explicitly via [showInterstitialAd] — this stops AutoAds from also
   * popping ads on plain navigation (e.g. right after a paywall closes) while keeping screen
   * counting intact so pacing rules still work.
   */
  fun setAutoShowInterstitialOnScreenTransition(enabled: Boolean) {
    adSystem.autoShowInterstitialOnScreenTransition = enabled
  }

  /**
   * Install a gate the host controls (e.g. premium/consent). It is evaluated at SHOW time before
   * every ad — explicit, auto-on-transition and app-open — so returning false suppresses all AutoAds
   * ads without stopping preload, and the decision always reflects the current state (e.g. a
   * mid-session purchase). Pass null to clear (always allowed).
   */
  fun setAdGate(gate: AdGate?) {
    adSystem.adGate = gate
  }

  /**
   * Suppress AutoAds ads — both AUTO-on-transition interstitials AND app-open — on these
   * fully-qualified Activity class names (e.g. transient processing/loading screens that fire their
   * own mandatory ad, where an AutoAds ad looks wrong and can stack with the mandatory one). Screen
   * counting still happens. Does not affect explicit interstitial shows. Pass empty/null to clear.
   */
  fun setAdExcludedActivities(activityClassNames: Set<String>?) {
    adSystem.adExcludedActivities = activityClassNames ?: emptySet()
  }

  /**
   * When false, fragment starts (bottom-tab / ViewPager switches) are NOT counted as screen
   * transitions, so a tab switch won't trigger an auto-on-transition interstitial — only activity
   * navigations do. Default true. Use false for a tabbed, mostly multi-activity app.
   */
  fun setCountFragmentTransitions(enabled: Boolean) {
    appEventMonitor.countFragmentTransitions = enabled
  }

  /**
   * Suppress the AUTO-on-transition interstitial when entering OR leaving these fully-qualified
   * Activity class names — but leave app-open alone. Use for screens like billing/paywall where a
   * transition ad is unwanted in both directions, yet an app-open on resume is still fine. (Differs
   * from [setAdExcludedActivities], which also blocks app-open and only checks the destination.)
   */
  fun setInterstitialTransitionExcludedActivities(activityClassNames: Set<String>?) {
    adSystem.interstitialTransitionExcludedActivities = activityClassNames ?: emptySet()
  }

  /**
   * Suppress ONLY the app-open ad — on foreground/resume — on these fully-qualified Activity class
   * names, while STILL allowing the auto-on-transition interstitial there. The mirror image of
   * [setInterstitialTransitionExcludedActivities]: use for a screen where an app-open on resume is
   * unwanted but an interstitial on navigation is fine. (Differs from [setAdExcludedActivities],
   * which blocks BOTH app-open and the transition interstitial.) Checked only in `onAppStart`; screen
   * counting and interstitial transitions are unaffected. Pass empty/null to clear.
   */
  fun setAppOpenExcludedActivities(activityClassNames: Set<String>?) {
    adSystem.appOpenExcludedActivities = activityClassNames ?: emptySet()
  }

  /**
   * Record that an interstitial was shown by an EXTERNAL ad system (e.g. the host app's own mediated
   * waterfall). This makes AutoAds' pacing rules — [AdRule.TimeBetweenAds], [AdRule.AdsShown] — treat
   * it as if AutoAds had shown it, so an auto-on-transition ad won't stack on top of the external one
   * for the `time_between_ads` window. Robust across the several screen transitions a single complex
   * navigation can fire (unlike a one-shot skip). Call it when the external ad actually appears.
   */
  fun notifyExternalInterstitialShown() {
    adSystem.notifyExternalAdShown(AdFormat.INTERSTITIAL)
  }

  /**
   * Tell AutoAds that a full-screen ad it was showing has CLOSED, when the SDK/mediation adapter
   * failed to deliver its dismissal callback (observed with InMobi — the ad shows, is dismissed,
   * but onAdDismissedFullScreenContent never fires). Releases the internal "ad showing" reservation
   * so the next opportunity isn't denied with "Another ad is already on screen", and stamps pacing
   * as a dismissal. The host detects the close via the ad activity's lifecycle (its own watchdog)
   * and calls this. Safe/idempotent — a no-op when nothing was showing. See
   * AutoAdsBridge / AdsInterstitial.SafetyWatchdog on the host side.
   */
  fun notifyFullScreenAdClosed(format: AdFormat) {
    adSystem.forceClearAdShowing(format)
  }

  /**
   * Forces an ad of the given [AdFormat] to be shown on its next opportunity.
   *
   * When set to `true`, this flag overrides any configured [AdRule]s and guarantees the ad will
   * attempt to show.
   *
   * This is a one-shot flag; it will be automatically reset to `false` after the next ad
   * opportunity (whether an ad successfully shows or not).
   *
   * Setting this to `true` is mutually exclusive with [skipAdOnNextOpportunity] and will
   * automatically set the "skip" flag to `false` for this [AdFormat].
   *
   * @param format The [AdFormat] to force.
   * @param force `true` to force the next ad, `false` to disable forcing.
   */
  fun forceAdOnNextOpportunity(format: AdFormat, force: Boolean) {
    adStateManagers[format]?.forceOnNextOpportunity = force
  }

  /**
   * Checks if an ad of the given [AdFormat] is currently set to be forced on its next opportunity.
   *
   * @param format The [AdFormat] to check.
   * @return `true` if the ad is set to be forced, `false` otherwise.
   */
  fun getForceAdOnNextOpportunity(format: AdFormat): Boolean {
    return adStateManagers[format]?.forceOnNextOpportunity ?: false
  }

  /**
   * Skips the next ad opportunity for the given [AdFormat].
   *
   * When set to `true`, this flag ensures that an ad of this format will **not** be shown on its
   * next potential opportunity, regardless of [AdRule]s.
   *
   * This is a one-shot flag; it will be automatically reset to `false` after the next ad
   * opportunity is bypassed.
   *
   * Setting this to `true` is mutually exclusive with [forceAdOnNextOpportunity] and will
   * automatically set the "force" flag to `false` for this [AdFormat].
   *
   * @param format The [AdFormat] to skip.
   * @param skip `true` to skip the next ad, `false` to disable skipping.
   */
  fun skipAdOnNextOpportunity(format: AdFormat, skip: Boolean) {
    adStateManagers[format]?.skipNextOpportunity = skip
  }

  /**
   * Checks if the next ad opportunity for the given [AdFormat] is currently set to be skipped.
   *
   * @param format The [AdFormat] to check.
   * @return `true` if the next ad is set to be skipped, `false` otherwise.
   */
  fun getSkipAdOnNextOpportunity(format: AdFormat): Boolean {
    return adStateManagers[format]?.skipNextOpportunity ?: false
  }


  /**
   * Adds a callback for all formats.
   *
   * @param callback The callback to add.
   */
  fun addAdCallback(callback: AdCallback) {
    adSystem.addAdCallback(callback)
  }

  /**
   * Removes a callback for all formats.
   *
   * @param callback The callback to remove.
   */
  fun removeAdCallback(callback: AdCallback) {
    adSystem.removeAdCallback(callback)
  }

  /**
   * Prepares a rewarded ad opportunity.
   *
   * This method evaluates rules and consumes skip/force flags for the [AdFormat.REWARDED] format.
   * If an ad is ready and allowed, it returns a [RewardedAd] which can be used to show
   * the ad.
   *
   * @return A [RewardedAd] if an ad can be shown, `null` otherwise.
   */
  fun getRewardedAd(): RewardedAd? {
    return adSystem.getRewardedAd()
  }

  /**
   * Attempts to show the currently loaded interstitial ad, if the rules allow.
   * @param activity The [Activity] context in which to show the ad.
   * @param callback An optional [AdCallback] to handle ad events for this specific show call.
   */
  fun showInterstitialAd(activity: Activity, callback: AdCallback? = null) {
    adSystem.showAd(activity, AdFormat.INTERSTITIAL, localCallback = callback)
  }

  /**
   * Waits for the App Open ad to load (up to [timeoutMillis]) and shows it on the provided Splash
   * Activity.
   *
   * When the ad is dismissed, fails to show, is not available, or is denied by rules, [onComplete]
   * is invoked to allow navigation away from the splash screen.
   *
   * @param activity The splash [Activity] context in which to show the ad.
   * @param timeoutMillis Maximum time in milliseconds to wait for the ad to load before
   *   proceeding.
   * @param onComplete Callback invoked when the cold start ad sequence completes or is bypassed.
   */
  @JvmOverloads
  fun waitForColdStartAd(
    activity: Activity,
    timeoutMillis: Long = 3000L,
    onComplete: () -> Unit,
  ) {
    adSystem.waitForColdStartAd(activity, timeoutMillis, onComplete)
  }

  /**
   * Java-friendly overload that accepts a [Runnable] for [onComplete].
   *
   * @param activity The splash [Activity] context in which to show the ad.
   * @param timeoutMillis Maximum time in milliseconds to wait for the ad to load before
   *   proceeding.
   * @param onComplete Callback invoked when the cold start ad sequence completes or is bypassed.
   */
  @JvmOverloads
  fun waitForColdStartAd(
    activity: Activity,
    timeoutMillis: Long = 3000L,
    onComplete: Runnable,
  ) {
    waitForColdStartAd(activity, timeoutMillis) { onComplete.run() }
  }

  /**
   * Marks an [Activity] as one that is using Jetpack Compose for its UI.
   *
   * This is used internally to help the [AppEventMonitor] correctly identify screen transitions
   * within Compose applications.
   *
   * @param activity The Compose [Activity] to mark.
   */
  internal fun markComposeActivity(activity: Activity) {
    appEventMonitor.markComposeActivity(activity)
  }

  /**
   * Manually registers a screen transition event from an external source (like Compose navigation).
   * @param newScreen A reference object for the new screen.
   */
  internal fun registerScreenTransition(newScreen: Any) {
    appEventMonitor.registerScreenTransition(newScreen)
  }

  // ---------------------------------------------------------------- manual screen tracking

  /**
   * For apps whose screens are not Activities or Fragments: React Native, Flutter, a WebView shell
   * or any custom navigation. AutoAds stops treating this Activity's own lifecycle, and the
   * Fragments inside it, as screen transitions; the app reports its screens with [onScreenChanged]
   * instead.
   *
   * Call once for the host Activity, e.g. in its `onCreate`. Safe to call from any thread.
   */
  fun useManualScreenTracking(activity: Activity) {
    runOnMain { appEventMonitor.markComposeActivity(activity) }
  }

  /**
   * Reports that the app moved to another screen, e.g. a route such as `"/game/pinball"`. It counts
   * as a screen transition exactly like an Activity change, so the config's rules, the
   * `ads_shown` cap, the [AdGate], exclusions and the quiet period after a full-screen ad all apply.
   *
   * Every call counts, even with the same name, so report real navigation changes only (de-duplicate
   * on the app side). Use with [useManualScreenTracking]. Safe to call from any thread.
   */
  fun onScreenChanged(screenName: String) {
    // A new key object per call: the monitor compares screens by identity.
    val screen = ScreenKey(screenName)
    runOnMain { appEventMonitor.registerScreenTransition(screen) }
  }

  /** The screen object reported by [onScreenChanged]; its name shows up in logs. */
  private class ScreenKey(val name: String) {
    override fun toString(): String = "Screen($name)"
  }

  private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

  /** The event monitor is main-thread only; bridges (React Native, Flutter) call from other threads. */
  private fun runOnMain(block: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
  }
}