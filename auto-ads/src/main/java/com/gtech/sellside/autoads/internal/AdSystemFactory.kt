package com.gtech.sellside.autoads.internal

import com.gtech.sellside.autoads.AdConfig
import com.gtech.sellside.autoads.AdFormat
import com.gtech.sellside.autoads.AdRule
import com.gtech.sellside.autoads.BuildConfig

/**
 * Factory for creating [AdSystem] instances.
 */
internal interface AdSystemFactory {
  fun createDefault(
    appEventMonitor: AppEventMonitor,
    adStateManagers: Map<AdFormat, AdStateManager>,
  ): AdSystem

  fun createComponents(adConfig: AdConfig): Pair<Map<AdFormat, AdHandler>, Map<AdFormat, AdRule>>
}

/**
 * Default implementation of [AdSystemFactory].
 */
internal class DefaultAdSystemFactory: AdSystemFactory {


  override fun createDefault(
    appEventMonitor: AppEventMonitor,
    adStateManagers: Map<AdFormat, AdStateManager>,
  ): AdSystem {
    val adHandlers = emptyMap<AdFormat, AdHandler>()
    val initialRules = AdFormat.entries.associateWith { AdRule.Never() }
    val system = AdSystem(appEventMonitor, adHandlers, adStateManagers, initialRules)
    return system
  }

  /** Per-format default preload buffer size when the config doesn't specify one. */
  private fun defaultBufferSize(format: AdFormat): Int = when (format) {
    AdFormat.INTERSTITIAL -> 2
    AdFormat.APP_OPEN -> 1
    AdFormat.REWARDED -> 1
  }

  private fun createAdHandlerForFormat(
    format: AdFormat,
    adUnitId: String,
    requestParameters: Map<String, String>,
    bufferSize: Int,
  ): AdHandler =
    when (format) {
      AdFormat.INTERSTITIAL -> InterstitialAdHandler(adUnitId, requestParameters, bufferSize)
      AdFormat.APP_OPEN -> AppOpenAdHandler(adUnitId, requestParameters, bufferSize)
      AdFormat.REWARDED -> RewardedAdHandler(adUnitId, requestParameters, bufferSize)
  }

  override fun createComponents(adConfig: AdConfig): Pair<Map<AdFormat, AdHandler>, Map<AdFormat, AdRule>> {
    val requestParameters =
      mapOf(
        "autoads_version" to BuildConfig.VERSION_NAME,
      )

    val configs =
      mapOf(
      AdFormat.INTERSTITIAL to adConfig.interstitialAdConfig,
      AdFormat.APP_OPEN to adConfig.appOpenAdConfig,
      AdFormat.REWARDED to adConfig.rewardedAdConfig,
    )
    val handlers =
      configs
        .mapNotNull { (format, config) ->
      config?.let {
        val buffer = it.bufferSize?.takeIf { n -> n > 0 } ?: defaultBufferSize(format)
        format to createAdHandlerForFormat(format, it.adUnitId, requestParameters, buffer)
      }
    }.toMap()
    val rules = configs.mapValues { it.value?.adRule ?: AdRule.Never() }
    return Pair(handlers, rules)
  }


}
