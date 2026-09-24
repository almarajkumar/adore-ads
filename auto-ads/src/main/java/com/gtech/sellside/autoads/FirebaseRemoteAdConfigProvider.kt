package com.gtech.sellside.autoads

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.remoteconfig.remoteConfig
import com.google.firebase.remoteconfig.remoteConfigSettings
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.json.Json

import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.contextual

private const val TAG = "FirebaseRemoteAdConfigProvider"

/**
 * An implementation of [AdConfigProvider] that fetches the [AdConfig] from Firebase Remote Config.
 *
 * This provider attempts to load the ad configuration from Firebase Remote Config using a specified
 * key. If the remote config is not set, or if there's an error fetching or parsing the config,
 * it falls back to a provided default [AdConfig].
 *
 * @property fallbackConfig The [AdConfig] to use if fetching or parsing the remote config fails.
 * @property remoteConfigKey The key in Firebase Remote Config where the JSON string representing
 *   the [AdConfig] is stored. Defaults to "auto_ads_config".
 * @property minimumFetchIntervalInSeconds The minimum interval in seconds between successful
 *   fetches of the remote config. Defaults to 3600 seconds (1 hour).
 */
class FirebaseRemoteAdConfigProvider(
  private val fallbackConfig: AdConfig,
  private val remoteConfigKey: String = "auto_ads_config",
  private val minimumFetchIntervalInSeconds: Long = 3600L,
  private val isStrict: Boolean = true,
) : AdConfigProvider {

  private val json = Json {
    ignoreUnknownKeys = true
    serializersModule = SerializersModule {
      if (isStrict) {
        contextual(AdRule.Serializer.StrictMode.serializer())
      }
    }
  }

  private val mutex = Mutex()

  private var cachedConfig: AdConfig? = null

  /**
   * Retrieves the [AdConfig]. After a successful fetch, the result is cached.
   *
   * @return The [AdConfig].
   */
  override suspend fun getConfig(): AdConfig {
    mutex.withLock {
      cachedConfig?.let { return it }

      val fetchedConfig = try {
        loadAndActivateRemoteConfig()
      } catch (e: Exception) {
        Log.w(TAG, "Failed to load remote config, using fallback.", e)
        fallbackConfig
      }
      cachedConfig = fetchedConfig
      return fetchedConfig
    }
  }

  private suspend fun loadAndActivateRemoteConfig(): AdConfig {
    val remoteConfig = Firebase.remoteConfig
    try {
      val minFetchInterval = minimumFetchIntervalInSeconds
      val configSettings = remoteConfigSettings {
        minimumFetchIntervalInSeconds = minFetchInterval
      }
      remoteConfig.setConfigSettingsAsync(configSettings).await()
      remoteConfig.setDefaultsAsync(mapOf(remoteConfigKey to "NOT_SET")).await()
      val updated = remoteConfig.fetchAndActivate().await()

      if (remoteConfig.getString(remoteConfigKey) == "NOT_SET") {
        Log.d(TAG, "Remote config not set, using fallbackConfig.")
        return fallbackConfig
      }

      try {
        val jsonString = remoteConfig.getString(remoteConfigKey)
        val adConfig = json.decodeFromString<AdConfig>(jsonString)
        Log.d(TAG, "Successfully parsed and updated config.")
        Log.d(TAG, "Config: $adConfig")
        return adConfig
      } catch (e: Exception) {
        Log.e(TAG, "Error parsing config. Using fallback.", e)
        return fallbackConfig
      }
    } catch (e: Exception) {
      Log.e(TAG, "Error fetching/activating remote config. Using fallback.", e)
      return fallbackConfig
    }
  }
}