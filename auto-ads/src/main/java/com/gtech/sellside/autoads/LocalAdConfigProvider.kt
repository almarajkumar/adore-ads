package com.gtech.sellside.autoads

/**
 * An implementation of [AdConfigProvider] that provides a locally defined [AdConfig].
 *
 * @property config The [AdConfig] to be provided.
 */
class LocalAdConfigProvider(private val config: AdConfig) : AdConfigProvider {
  /***
   * @return The [AdConfig] provided during construction.
   */
  override suspend fun getConfig(): AdConfig = config
}