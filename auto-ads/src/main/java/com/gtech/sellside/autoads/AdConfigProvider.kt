package com.gtech.sellside.autoads

/**
 * Interface for providing [AdConfig] instances.
 */
interface AdConfigProvider {
  /**
   * Suspends and returns the current [AdConfig].
   *
   * This function can perform asynchronous operations, such as network requests, to
   * retrieve the ad configuration.
   *
   * @return The [AdConfig] to be used by AutoAds.
   */
  suspend fun getConfig(): AdConfig
}