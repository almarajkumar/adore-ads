package com.gtech.sellside.autoads.internal

import android.os.SystemClock
import com.gtech.sellside.autoads.AdRule
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Manages and tracks the state for a single ad format (e.g., INTERSTITIAL) and evaluates whether an
 * ad should be shown based on a provided [AdRule].
 */
internal class AdStateManager(
  private val getElapsedRealTime: () -> Long = SystemClock::elapsedRealtime,
  private val persistence: AdsShownPersistence? = null,
) {

  /**
   * Gets a snapshot of the current state for this ad format.
   */
  val adState: AdState
    get() = AdState(
      opportunitiesSinceLastAd = opportunitiesSinceLastAd.get(),
      screensSinceLastAd = screensSinceLastAd.get(),
      appOpensSinceLastAd = appOpensSinceLastAd.get(),
      // Until the first ad of the session has actually shown, there is no "last ad", so a
      // `time_between_ads` rule must not treat app-start as a just-shown ad (which would impose a
      // full cooldown before the FIRST impression). Report an effectively-infinite gap so the first
      // ad is allowed immediately; real elapsed pacing kicks in only after an ad has shown.
      timeSinceLastAd = if (hasEverShownAd.get()) getElapsedRealTime() - lastAdShownAtElapsed.get()
                        else Long.MAX_VALUE,
      adsShown = adsShown.get(),
      totalOpportunities = totalOpportunities.get(),
      totalRewardsGranted = totalRewardsGranted.get(),
      totalRewardValue = totalRewardValue.get()
    )

  private enum class OverrideState {
    IDLE, FORCE, SKIP
  }

  private val overrideState = AtomicReference(OverrideState.IDLE)

  /**
   * Set to true to force an interstitial ad to be shown on the very next screen transition.
   *
   * If this property is set to `true`, it will be reset when the next screen transition occurs.
   * Setting this property to `true` will also reset [skipNextOpportunity] to `false`,
   * as these two flags are mutually exclusive.
   */
  var forceOnNextOpportunity: Boolean
    get() = overrideState.get() == OverrideState.FORCE
    set(value) {
      if (value) {
        overrideState.set(OverrideState.FORCE)
      } else {
        overrideState.compareAndSet(OverrideState.FORCE, OverrideState.IDLE)
      }
    }

  /**
   * Atomically checks if the Force flag is set and resets it to IDLE.
   * @return true if the Force flag was set, false otherwise.
   */
  fun consumeForceOnNextOpportunity(): Boolean {
    return overrideState.compareAndSet(OverrideState.FORCE, OverrideState.IDLE)
  }

  /**
   * Set to true to skip the next potential interstitial ad show.
   *
   * If this property is set to `true`, it will be reset on the next screen transition where an ad
   * would have shown. Setting this property to `true` will also reset
   * [forceOnNextOpportunity] to `false`, as these two flags are mutually exclusive.
   */
  var skipNextOpportunity: Boolean
    get() = overrideState.get() == OverrideState.SKIP
    set(value) {
      if (value) {
        overrideState.set(OverrideState.SKIP)
      } else {
        overrideState.compareAndSet(OverrideState.SKIP, OverrideState.IDLE)
      }
    }

  /**
   * Atomically checks if the Skip flag is set and resets it to IDLE.
   * @return true if the Skip flag was set, false otherwise.
   */
  fun consumeSkipNextOpportunity(): Boolean {
    return overrideState.compareAndSet(OverrideState.SKIP, OverrideState.IDLE)
  }

  private val opportunitiesSinceLastAd = AtomicInteger(0)
  private val screensSinceLastAd = AtomicInteger(0)
  private val appOpensSinceLastAd = AtomicInteger(0)

  private val totalOpportunities = AtomicInteger(0)

  private val adsShown = AtomicInteger(persistence?.load() ?: 0)
  private val totalRewardsGranted = AtomicInteger(0)
  private val totalRewardValue = AtomicInteger(0)

  private val lastAdShownAtElapsed = AtomicLong(getElapsedRealTime())

  /** False until the first ad of the session has shown. Gates [AdState.timeSinceLastAd] so a
   *  `time_between_ads` rule never blocks the first impression (see [adState]). */
  private val hasEverShownAd = AtomicBoolean(false)

  /**
   * Records that there was an opportunity to show an ad.
   *
   * This should be used for opportunities when an ad was not shown. For opportunities where an ad
   * was shown, see [recordAdShow].
   */
  fun recordAdOpportunity() {
    opportunitiesSinceLastAd.andIncrement
    totalOpportunities.andIncrement
  }

  /**
   * Records that a reward was granted.
   */
  fun recordReward(amount: Int) {
    totalRewardsGranted.andIncrement
    totalRewardValue.addAndGet(amount)
  }

  /**
   * Records that a new screen was seen by the user.
   */
  fun recordScreenChange() {
    screensSinceLastAd.andIncrement
  }

  /**
   * Records that the app was started.
   */
  fun recordAppOpen() {
    appOpensSinceLastAd.andIncrement
  }

  /**
   * Records that an ad was successfully shown.
   *
   * This increments the total ads shown counter and resets the "since last ad" counters (for time,
   * opportunities, screens, and app opens).
   */
  fun recordAdShow() {
    adsShown.andIncrement
    persistence?.save(adsShown.get())
    hasEverShownAd.set(true)
    // Stamp the pacing clock on SHOW as well as on dismissal. Normally recordAdDismissal updates it
    // to the (later) close time, so time_between_ads still measures from dismissal. But if the
    // dismissal callback is MISSED (some mediation/test adapters), the show stamp keeps the clock from
    // going stale — otherwise the next opportunity would see an old timestamp and fire an ad
    // immediately (observed as two interstitials ~0.5s apart after a missed-dismissal ad).
    lastAdShownAtElapsed.set(getElapsedRealTime())
    opportunitiesSinceLastAd.set(0)
    screensSinceLastAd.set(0)
    appOpensSinceLastAd.set(0)
  }

  /**
   * Records that an ad was dismissed.
   *
   * This updates the last ad shown time to the current time, effectively pausing the timer
   * until the ad is dismissed.
   */
  fun recordAdDismissal() {
    lastAdShownAtElapsed.set(getElapsedRealTime())
  }
}