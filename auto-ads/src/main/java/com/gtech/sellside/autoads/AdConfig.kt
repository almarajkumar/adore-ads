package com.gtech.sellside.autoads

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * Defines the base configuration contract that all specific ad formats must implement.
 */
@OptIn(ExperimentalSerializationApi::class)
sealed interface AdFormatConfig {
  @JsonNames("ad_unit_id")
  val adUnitId: String

  @JsonNames("ad_rule")
  val adRule: AdRule

  /** Preload buffer size for this format. Null → the caller's per-format default (see the factory);
   *  an explicit value overrides it. */
  @JsonNames("buffer_size")
  val bufferSize: Int?
}

/**
 * Configuration specifically for Interstitial Ads.
 *
 * @property adUnitId The AdMob ad unit ID for the interstitial ad.
 * @property adRule The [AdRule] that governs when the interstitial should be displayed.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class InterstitialAdConfig @JvmOverloads constructor(
  @JsonNames("ad_unit_id") override val adUnitId: String,
  @JsonNames("ad_rule") override val adRule: AdRule,
  @JsonNames("buffer_size") override val bufferSize: Int? = null,
) : AdFormatConfig

/**
 * Configuration specifically for App Open Ads.
 *
 * @property adUnitId The AdMob ad unit ID for the app open ad.
 * @property adRule The [AdRule] that governs when the app open ads should be displayed.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AppOpenAdConfig @JvmOverloads constructor(
  @JsonNames("ad_unit_id") override val adUnitId: String,
  @JsonNames("ad_rule") override val adRule: AdRule,
  @JsonNames("buffer_size") override val bufferSize: Int? = null,
) : AdFormatConfig

/**
 * Configuration specifically for Rewarded Ads.
 *
 * @property adUnitId The AdMob ad unit ID for the rewarded ad.
 * @property adRule The [AdRule] that governs when the rewarded ad should be displayed.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RewardedAdConfig @JvmOverloads constructor(
  @JsonNames("ad_unit_id") override val adUnitId: String,
  @JsonNames("ad_rule") override val adRule: AdRule,
  @JsonNames("buffer_size") override val bufferSize: Int? = null,
) : AdFormatConfig

/**
 * Configuration for general request and SDK settings.
 *
 * @property testDeviceIds List of test device IDs to register with the Google Mobile Ads SDK.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class RequestConfig @JvmOverloads constructor(
  @JsonNames("test_device_ids") val testDeviceIds: List<String> = emptyList(),
)

/**
 * The top-level configuration container for the AutoAds system.
 *
 * @property requestConfig General request configuration such as test device IDs.
 * @property interstitialAdConfig Configuration for interstitial ads. If `null`, interstitial ads
 * are disabled.
 * @property appOpenAdConfig Configuration for app open ads. If `null`, app open ads are disabled.
 * @property rewardedAdConfig Configuration for rewarded ads. If `null`, rewarded ads are disabled.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AdConfig @JvmOverloads constructor(
  @JsonNames("request_config") val requestConfig: RequestConfig? = null,
  @JsonNames("interstitial_ad_config") val interstitialAdConfig: InterstitialAdConfig? = null,
  @JsonNames("app_open_ad_config") val appOpenAdConfig: AppOpenAdConfig? = null,
  @JsonNames("rewarded_ad_config") val rewardedAdConfig: RewardedAdConfig? = null,
)
