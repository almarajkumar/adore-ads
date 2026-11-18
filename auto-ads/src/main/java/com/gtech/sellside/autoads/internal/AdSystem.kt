package com.gtech.sellside.autoads.internal

import android.app.Activity
import android.os.SystemClock
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.common.AdActivity
import com.gtech.sellside.autoads.AdCallback
import com.gtech.sellside.autoads.AdFormat
import com.gtech.sellside.autoads.AdRule
import com.gtech.sellside.autoads.AdValue
import com.gtech.sellside.autoads.Reward
import com.gtech.sellside.autoads.RewardedAd
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates the ad system, managing event monitoring, ad handlers, and rule enforcement.
 */
internal class AdSystem(
  appEventMonitor: AppEventMonitor,
  private var adHandlers: Map<AdFormat, AdHandler>,
  private val adStateManagers: Map<AdFormat, AdStateManager>,
  private var adRules: Map<AdFormat, AdRule>,
  private val coroutineScope: CoroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob()),
) : AppEventMonitor.AppEventListener {

  private val globalListeners = CopyOnWriteArrayList<AdCallback>()

  init {
    appEventMonitor.addListener(this)
  }

  private val lock = Any()

  private val totalScreens = AtomicInteger(0)
  private val totalAppOpens = AtomicInteger(0)
  private val coldStartAdAttempted = AtomicBoolean(false)
  private val isAnyAdShowing = AtomicBoolean(false)
  private val configDeferred = CompletableDeferred<Unit>()

  /**
   * When false, screen transitions no longer AUTO-show an interstitial — the host drives every show
   * explicitly via [showAd] / AutoAds.showInterstitialAd. Screen counting still happens so pacing
   * rules stay accurate. Lets a host with its own interstitial placement strategy use AutoAds as a
   * pure on-demand system (no surprise ads on navigation, e.g. right after closing a paywall).
   */
  @Volatile
  var autoShowInterstitialOnScreenTransition: Boolean = true

  /** Host gate (e.g. premium/consent), evaluated before every show; null = always allowed. */
  @Volatile
  var adGate: com.gtech.sellside.autoads.AdGate? = null

  /** Fully-qualified Activity class names on which AutoAds suppresses BOTH auto-on-transition
   *  interstitials AND app-open (e.g. transient processing/loading screens that fire their own
   *  mandatory ad — an AutoAds ad there looks wrong and can stack with that mandatory ad). Screen
   *  counting still happens so pacing stays accurate. */
  @Volatile
  var adExcludedActivities: Set<String> = emptySet()

  /** Fully-qualified Activity class names to exclude from the AUTO-on-transition interstitial in
   *  BOTH directions (entering AND leaving) — but NOT from app-open. Use for screens like the
   *  billing/paywall where a transition ad is unwanted yet an app-open on resume is fine. */
  @Volatile
  var interstitialTransitionExcludedActivities: Set<String> = emptySet()

  /** Fully-qualified Activity class names to exclude from APP-OPEN only (checked in [onAppStart]) —
   *  the mirror of [interstitialTransitionExcludedActivities]. The auto-on-transition interstitial is
   *  NOT affected, so navigation ads still show there; only the foreground/resume app-open is
   *  suppressed. Use for a screen where an app-open on resume is unwanted but interstitials are fine. */
  @Volatile
  var appOpenExcludedActivities: Set<String> = emptySet()

  /** Class name of the previous transition's activity, so we can also suppress the interstitial on
   *  transitions OUT of an excluded activity (e.g. closing billing back to the previous screen). */
  @Volatile
  private var previousTransitionActivityClass: String? = null

  /** Elapsed time of the last app foreground (onAppStart). A foreground fires BOTH an app-open
   *  opportunity AND a screen-transition; within this window after it we suppress the transition
   *  interstitial so a foreground shows an app-open (or nothing) — never an interstitial. */
  @Volatile
  private var lastAppStartElapsedMs = 0L
  private val appStartTransitionSuppressMs = 2000L

  /** Elapsed time at which [isAnyAdShowing] was last set true (an ad reserved / began showing).
   *  While the flag is set, a screen transition is the ad's OWN activity (Google's AdActivity or a
   *  mediation network's — we don't care which); we only treat the flag as WEDGED once it has been
   *  set implausibly longer than any ad could stay on screen. See [onScreenTransition]. */
  @Volatile
  private var adShowingSinceElapsedMs = 0L

  /** How long the ad-showing flag may stay set before a screen transition treats it as wedged (a
   *  missed onAdDismissed from the SDK/a mediation adapter) rather than a live impression. Chosen to
   *  comfortably exceed the longest a fullscreen ad realistically stays up (rewarded ~60s) so it can
   *  NEVER fire while a genuine ad is on screen; a truly wedged flag still self-recovers within it. */
  private val adShowingStuckTimeoutMs = 90_000L

  /** Set the ad-showing flag and stamp when — the single place both are updated together. Also
   *  recorded in the shared [com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator] so adore-ads never stacks its own ad on this one. */
  private fun markAdShowing() {
    adShowingSinceElapsedMs = SystemClock.elapsedRealtime()
    isAnyAdShowing.set(true)
    com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_AUTO_ADS)
  }

  /** Release the ad-showing flag. [shown]: the ad really was on screen (it closed) — starts the shared
   *  quiet period; false: a reservation that never showed (no fill / not allowed / failed). */
  private fun clearAdShowing(shown: Boolean) {
    isAnyAdShowing.set(false)
    if (shown) com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markClosed(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_AUTO_ADS)
    else com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.cancelShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_AUTO_ADS)
  }

  /**
   * Hot-swaps the internal components with new configuration.
   */
  fun updateConfiguration(
    newHandlers: Map<AdFormat, AdHandler>,
    newRules: Map<AdFormat, AdRule>,
  ) {
    synchronized(lock) {
      this.adRules = newRules
      this.adHandlers = newHandlers
      this.adHandlers.values.forEach { it.start() }
      if (!configDeferred.isCompleted) {
        configDeferred.complete(Unit)
      }
    }
  }

  /**
   * Starts the ad system, preloading ads for all formats.
   */
  fun start() {
    adHandlers.forEach { it.value.start() }
  }

  /**
   * Record an externally-shown ad of [format] against its pacing state: bumps the ads-shown counter
   * and resets the "since last ad" clock/counters (via recordAdShow + recordAdDismissal), so
   * time-between-ads / ads-shown rules pace AutoAds relative to the external ad too.
   */
  fun notifyExternalAdShown(format: AdFormat) {
    adStateManagers[format]?.let {
      it.recordAdShow()
      it.recordAdDismissal()
    }
  }

  /**
   * Force-clear the ad-showing reservation for the host's missed-dismissal watchdog.
   *
   * When a mediation adapter never delivers onAdDismissed (observed with InMobi), the SDK's
   * dismissal callback never arrives, so [isAnyAdShowing] would stay set until the
   * [adShowingStuckTimeoutMs] wedge fires on some later transition — blocking every ad in between
   * with "Another ad is already on screen". The host detects the close another way (the ad
   * activity's own pause→resume cycle) and calls this so the reservation is released immediately.
   * Also stamps pacing as a dismissal (the ad did show — onAdShown ran — it just wasn't dismissed
   * cleanly). Idempotent: a no-op if nothing was showing.
   */
  fun forceClearAdShowing(format: AdFormat) {
    if (isAnyAdShowing.compareAndSet(true, false)) {
      Log.w("AdSystem", "forceClearAdShowing($format): released showing-slot (host watchdog — " +
          "mediation adapter missed onAdDismissed)")
    }
    com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markClosed(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_AUTO_ADS)
    adStateManagers[format]?.recordAdDismissal()
  }


  private val adStateMap: Map<AdFormat, AdState>
    get() = adStateManagers.mapValues { it.value.adState }

  private fun canShowAdByRule(format: AdFormat): AdRuleEvaluator.EvaluationResult {
    val adRule = adRules[format] ?: AdRule.Never()
    val context = AdShowContext(
      formatToShow = format,
      stateMap = adStateMap,
      totalScreens = totalScreens.get(),
      totalAppOpens = totalAppOpens.get()
    )
    return AdRuleEvaluator.evaluate(adRule, context)
  }

  /**
   * Prepares an opportunity for the specified [format].
   *
   * This method is stateful: it records the opportunity and consumes skip/force flags.
   *
   * @param format The format of the ad to prepare.
   * @param ignoreRules Whether to bypass ad rules and skip flags (e.g. for user-initiated ads).
   * @param forImmediateShow Whether the ad is meant to be shown immediately. Set to true to
   *                         reserve the ad slot immediately and prevent race conditions.
   * @return The [AdHandler] if an ad is ready and allowed, `null` otherwise.
   */
  fun prepareOpportunity(
    format: AdFormat,
    ignoreRules: Boolean = false,
    forImmediateShow: Boolean = true,
    localCallback: AdCallback? = null,
  ): AdHandler? = synchronized(lock) {
    if (isAnyAdShowing.get()) {
      Log.d("AdSystem", "Ignoring opportunity for $format: Another ad is already on screen")
      DispatchingCallback(format, localCallback).onAdNotAllowed(
        format,
        "AdShowing",
        "Another ad is already on screen"
      )
      return null
    }
    val stateManager = adStateManagers[format] ?: run {
      Log.w("AdSystem", "Ad not shown: No state manager for $format")
      DispatchingCallback(format, localCallback).onAdNotAvailable(format)
      return null
    }

    stateManager.recordAdOpportunity()

    val handler = adHandlers[format] ?: run {
      Log.d("AdSystem", "Ad not shown: No handler for $format")
      DispatchingCallback(format, localCallback).onAdNotAvailable(format)
      return null
    }

    if (!handler.isAdLoaded()) {
      Log.d("AdSystem", "Ad not shown: No ad loaded for $format")
      DispatchingCallback(format, localCallback).onAdNotAvailable(format)
      return null
    }

    if (ignoreRules) {
      Log.d("AdSystem", "Ad shown: ignoreRules is true ($format)")
      return handler
    }

    if (stateManager.consumeSkipNextOpportunity()) {
      Log.d("AdSystem", "Ad not shown: Skipped by skipNextOpportunity ($format)")
      DispatchingCallback(format, localCallback).onAdNotAllowed(
        format,
        "SkipFlag",
        "Skipped by skipNextOpportunity"
      )
      return null
    }

    if (stateManager.consumeForceOnNextOpportunity()) {
      Log.d("AdSystem", "Ad shown: Forced by forceOnNextOpportunity ($format)")
      return handler
    }

    return when (val evaluationResult = canShowAdByRule(format)) {
      is AdRuleEvaluator.EvaluationResult.Allowed -> {
        Log.d("AdSystem", "Ad shown: Rule allowed ($format)")
        if (forImmediateShow) {
          markAdShowing()
        }
        handler
      }

      is AdRuleEvaluator.EvaluationResult.Denied -> {
        Log.d(
          "AdSystem",
          "[${evaluationResult.ruleId}] Denied ($format): ${evaluationResult.reason}"
        )
        DispatchingCallback(format, localCallback).onAdNotAllowed(
          format,
          evaluationResult.ruleId,
          evaluationResult.reason
        )
        null
      }
    }
  }

  /**
   * Prepares a rewarded ad opportunity.
   *
   * @return A [RewardedAd] if an ad can be shown, `null` otherwise.
   */
  fun getRewardedAd(): RewardedAd? {
    val handler = prepareOpportunity(AdFormat.REWARDED, forImmediateShow = false)

    if (handler == null) {
      return null
    }

    return RewardedAd(handler, DispatchingCallback(AdFormat.REWARDED))
  }

  /**
   * Attempts to show an ad for the specified [format].
   */
  fun showAd(
    activity: Activity,
    format: AdFormat,
    ignoreRules: Boolean = false,
    localCallback: AdCallback? = null,
  ) {
    // Host gate (premium/consent) — evaluated at show time so it reflects the current state. Applies
    // to EVERY show path (explicit, auto-on-transition, app-open). Denied → notify and don't show.
    if (adGate?.allowed() == false) {
      Log.d("AdSystem", "Ad not shown: gated off by host adGate ($format)")
      DispatchingCallback(format, localCallback).onAdNotAllowed(format, "AdGate", "Ads not allowed (host gate)")
      return
    }

    // Another ad system's full-screen ad (e.g. an adore-ads interstitial) is on screen: never stack.
    if (com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.isShowingOtherThan(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_AUTO_ADS)) {
      Log.d("AdSystem", "Ad not shown: another full-screen ad is on screen ($format)")
      DispatchingCallback(format, localCallback).onAdNotAllowed(format, "OtherAdShowing", "Another full-screen ad is on screen")
      return
    }

    val handler = prepareOpportunity(format, ignoreRules, localCallback = localCallback)

    if (handler == null) {
      return
    }

    handler.showAd(activity, DispatchingCallback(format, localCallback, didSetShowingFlag = true))
  }


  /**
   * Adds a callback for all formats.
   */
  fun addAdCallback(callback: AdCallback) {
    globalListeners.add(callback)
  }

  /**
   * Removes a callback for all formats.
   */
  fun removeAdCallback(callback: AdCallback) {
    globalListeners.remove(callback)
  }

  override fun onAppStart(activity: Activity?) {
    lastAppStartElapsedMs = SystemClock.elapsedRealtime()
    val openCount = totalAppOpens.getAndIncrement()
    adStateManagers.values.forEach { it.recordAppOpen() }

    // Skip app-open on the first (cold) start, and on excluded activities — e.g. returning to a
    // transient processing screen mid-generation, where an app-open would pop and then the screen's
    // own mandatory ad would stack on top of it.
    if (openCount > 0 && activity != null
        && !matchesExcluded(activity.javaClass.name, adExcludedActivities)
        && !matchesExcluded(activity.javaClass.name, appOpenExcludedActivities)) {
      if (com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.inQuietPeriod()) {
        Log.d("AdSystem", "App-open skipped: an ad just closed (quiet period)")
      } else {
        showAd(activity, AdFormat.APP_OPEN)
      }
    }
  }

  /** Match an activity's fully-qualified class name against an exclusion set that may hold EITHER
   *  fully-qualified names or bare simple names (so RC can list just "BillingActivity"). */
  private fun matchesExcluded(fqName: String?, set: Set<String>): Boolean {
    if (fqName == null || set.isEmpty()) return false
    if (set.contains(fqName)) return true
    return set.contains(fqName.substringAfterLast('.'))
  }

  override fun onScreenTransition(
    activity: Activity,
  ) {
    // don't attempt to show an ad or count screen transitions when the activity is an ad
    if (activity is AdActivity) return

    // An ad is currently on screen — event-driven, not class-name-driven. isAnyAdShowing is set by
    // the SDK's onAdShown callback and cleared by onAdDismissed/onAdFailedToShow, so while it's set
    // THIS transition is the ad's own activity coming to the foreground — Google's AdActivity OR any
    // mediation network's ad activity (Meta/AppLovin/ironSource/…); we don't need to know which, and
    // no class-name list can go stale. Skip it entirely: don't count it and never show a second ad
    // on top of the first (that was the "two interstitials back-to-back" stack).
    //
    // The one failure mode is a missed onAdDismissed leaving the flag wedged forever. Guard that with
    // TIME only: if the flag has been set far longer than any ad could plausibly stay up
    // (adShowingStuckTimeoutMs), treat it as wedged, clear it, and handle this transition normally so
    // a single missed callback can't block ads for the rest of the session.
    if (isAnyAdShowing.get()) {
      val showingForMs = SystemClock.elapsedRealtime() - adShowingSinceElapsedMs
      if (showingForMs < adShowingStuckTimeoutMs) {
        // Genuine impression in progress — this transition is the ad itself. Leave the flag set.
        return
      }
      clearAdShowing(shown = true)
      Log.w("AdSystem", "isAnyAdShowing wedged for ${showingForMs}ms with no ad-dismissal — " +
          "clearing stuck showing-flag (missed dismissal callback)")
    }

    // Another system's full-screen ad is up: this transition is that ad's own screen (e.g. a
    // mediation network's activity). Like our own ads above: don't count it, never show over it.
    if (com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.isShowingOtherThan(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_AUTO_ADS)) {
      return
    }

    // Just after any full-screen ad closed: this is the RETURN from that ad (its screen closing
    // brings the previous one back), not a navigation. Don't count it and don't show an ad.
    if (com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.inQuietPeriod()) {
      previousTransitionActivityClass = activity.javaClass.name
      return
    }

    // Suppress the auto-transition interstitial when this transition is really an app FOREGROUND
    // (onAppStart fired moments ago) — a foreground is the app-open's opportunity, not an
    // interstitial's, so we must not show an interstitial "on app open".
    val isAppForegroundTransition =
      (SystemClock.elapsedRealtime() - lastAppStartElapsedMs) < appStartTransitionSuppressMs

    // Suppress the interstitial when entering OR leaving an excluded activity. `activity` is the
    // destination; previousTransitionActivityClass is where we came from — so closing e.g. the
    // billing screen (destination = the previous screen, source = billing) is also covered.
    val current = activity.javaClass.name
    val prev = previousTransitionActivityClass
    val transitionExcluded =
      matchesExcluded(current, adExcludedActivities) ||
      matchesExcluded(current, interstitialTransitionExcludedActivities) ||
      matchesExcluded(prev, adExcludedActivities) ||
      matchesExcluded(prev, interstitialTransitionExcludedActivities)

    // don't show an ad on the first screen transition (app open), on/around excluded activities, or
    // when this transition is really an app foreground (that's the app-open's opportunity)
    if (autoShowInterstitialOnScreenTransition
        && totalScreens.get() > 0
        && !isAppForegroundTransition
        && !transitionExcluded) {
      showAd(activity, AdFormat.INTERSTITIAL)
    }

    previousTransitionActivityClass = current
    totalScreens.getAndIncrement()
    adStateManagers.values.forEach { it.recordScreenChange() }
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
  fun waitForColdStartAd(
    activity: Activity,
    timeoutMillis: Long = 3000L,
    onComplete: () -> Unit,
  ) {
    if (totalAppOpens.get() > 1 ||
      totalScreens.get() > 1 ||
      !coldStartAdAttempted.compareAndSet(false, true)
    ) {
      onComplete()
      return
    }

    coroutineScope.launch {
      val isLoaded = withTimeoutOrNull(timeoutMillis) {
        if (!configDeferred.isCompleted) {
          configDeferred.await()
        }
        val handler = adHandlers[AdFormat.APP_OPEN] ?: return@withTimeoutOrNull false
        handler.awaitAdLoaded()
      } ?: false

      if (!isLoaded || activity.isFinishing || activity.isDestroyed) {
        onComplete()
        return@launch
      }

      val callback = object : AdCallback {
        override fun onAdDismissed(format: AdFormat) = onComplete()
        override fun onAdFailedToShow(format: AdFormat, errorCode: Int, errorMessage: String) =
          onComplete()
        override fun onAdNotAvailable(format: AdFormat) = onComplete()
        override fun onAdNotAllowed(format: AdFormat, ruleLabel: String, reason: String) =
          onComplete()
      }

      val preparedHandler = prepareOpportunity(AdFormat.APP_OPEN, localCallback = callback)
      if (preparedHandler == null) {
        return@launch
      }

      preparedHandler.showAd(
        activity,
        DispatchingCallback(AdFormat.APP_OPEN, callback, didSetShowingFlag = true)
      )
    }
  }

  private inner class DispatchingCallback(
    val format: AdFormat,
    var local: AdCallback? = null,
    var didSetShowingFlag: Boolean = false,
  ) : AdCallback {

    override fun onAdShown(format: AdFormat) {
      adStateManagers[format]?.recordAdShow()
      markAdShowing()
      didSetShowingFlag = true

      local?.onAdShown(format)
      globalListeners.forEach { it.onAdShown(format) }
    }

    override fun onAdDismissed(format: AdFormat) {
      adStateManagers[format]?.recordAdDismissal()
      clearAdShowing(shown = true)

      local?.onAdDismissed(format)
      globalListeners.forEach { it.onAdDismissed(format) }
      local = null
    }

    override fun onAdFailedToShow(format: AdFormat, errorCode: Int, errorMessage: String) {
      if (didSetShowingFlag) {
        clearAdShowing(shown = false)
      }

      local?.onAdFailedToShow(format, errorCode, errorMessage)
      globalListeners.forEach { it.onAdFailedToShow(format, errorCode, errorMessage) }
      local = null
    }

    override fun onUserEarnedReward(format: AdFormat, reward: Reward) {
      if (format == AdFormat.REWARDED) {
        adStateManagers[format]?.recordReward(reward.amount)
      }

      local?.onUserEarnedReward(format, reward)
      globalListeners.forEach { it.onUserEarnedReward(format, reward) }
    }

    override fun onAdClicked(format: AdFormat) {
      local?.onAdClicked(format)
      globalListeners.forEach { it.onAdClicked(format) }
    }

    override fun onAdImpression(format: AdFormat) {
      local?.onAdImpression(format)
      globalListeners.forEach { it.onAdImpression(format) }
    }

    override fun onAdNotAvailable(format: AdFormat) {
      // The opportunity reserved the showing-slot (isAnyAdShowing=true in prepareOpportunity) but no
      // ad actually shows here — e.g. isAdLoaded() was true yet pollAd() came back null (buffer
      // drained between the check and the poll). Release the reservation, or it leaks and blocks
      // every future opportunity with "Another ad is already on screen".
      if (didSetShowingFlag) {
        clearAdShowing(shown = false)
      }
      local?.onAdNotAvailable(format)
      globalListeners.forEach { it.onAdNotAvailable(format) }
      local = null
    }

    override fun onAdNotAllowed(format: AdFormat, ruleLabel: String, reason: String) {
      // Same as above: if this callback owns the reservation, release it so a non-show terminal
      // can't leave the slot stuck.
      if (didSetShowingFlag) {
        clearAdShowing(shown = false)
      }
      local?.onAdNotAllowed(format, ruleLabel, reason)
      globalListeners.forEach { it.onAdNotAllowed(format, ruleLabel, reason) }
      local = null
    }

    override fun onPaidEvent(format: AdFormat, adValue: AdValue) {
      local?.onPaidEvent(format, adValue)
      globalListeners.forEach { it.onPaidEvent(format, adValue) }
    }
  }
}
