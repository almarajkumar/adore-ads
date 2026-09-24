package com.gtech.sellside.autoads.internal

/**
 * Holds the state for a single ad format.
 *
 * @property opportunitiesSinceLastAd Count of show opportunities since this
 * format was last shown. For interstitials, this is equivalent to screens since last ad.
 * For app opens, this is equivalent to app starts since last ad.
 * @property screensSinceLastAd Count of screen transitions since an ad of this format was last shown.
 * @property appOpensSinceLastAd Count of app starts since an ad of this format was last shown.
 * @property timeSinceLastAd Time in millis since this format was last shown.
 * @property adsShown Total count of ads shown for this format (since tracking).
 * @property totalOpportunities Total count of show opportunities this session.
 */
internal data class AdState(
  val opportunitiesSinceLastAd: Int,
  val screensSinceLastAd: Int,
  val appOpensSinceLastAd: Int,
  val timeSinceLastAd: Long,
  val adsShown: Int,
  val totalOpportunities: Int,
  val totalRewardsGranted: Int,
  val totalRewardValue: Int,
)