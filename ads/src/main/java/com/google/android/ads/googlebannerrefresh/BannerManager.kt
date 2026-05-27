// Copyright 2025 Google LLC
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
// https://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package com.google.android.ads.googlebannerrefresh

import android.os.Bundle
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdValue
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.OnPaidEventListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Manages the loading and display of banner ads, including caching and refreshing.
 *
 * This class is responsible for handling the AdView instance, making ad requests, caching ads, and
 * rotating them at specified refresh rates. It's tied to a specific BannerRefreshView.
 */
class BannerManager(
  private val bannerRefreshView: BannerRefreshView,
  private val configuration: BannerRefreshConfiguration,
  private val adRequestBuilder: AdRequest.Builder,
) {

  internal enum class BannerState {
    /** The banner view is ready to rotate in a new banner ad. */
    READY_TO_ROTATE,
    /** The banner view is displaying a banner ad but is not on screen. */
    WAITING_FOR_IMPRESSION,
    /** The banner view was on screen and its rotation timer has started. */
    ACTIVE,
  }

  // Uses SupervisorJob to make sure if one ad loading coroutine fails, the entire ad refresh
  // process won't be canceled.
  internal val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
  internal val bannerCache = BannerCache()
  internal val refreshBackoff =
    BannerRefreshBackoff(configuration.adsBufferSize, configuration.defaultRefreshRateInSeconds)
  internal val idleTimerController = IdleTimerController()
  internal var bannerState: BannerState = BannerState.READY_TO_ROTATE
  internal var rotationJob: Job? = null

  /**
   * Loads banner ads into the cache.
   *
   * @param bannersToLoad The number of banner ads to load.
   * @param previousRefreshRateInSeconds The refresh rate in seconds of the previous banner ad.
   * @param previousIdleTimeInSeconds The idle time in seconds of the previous banner ad.
   * @param previousAdSourceId The ad source ID of the previous banner ad.
   */
  fun load(
    bannersToLoad: Int = 1,
    previousRefreshRateInSeconds: Int? = null,
    previousIdleTimeInSeconds: Int? = null,
    previousAdSourceId: String? = null,
  ) {
    repeat(bannersToLoad) { index ->
      val adView =
        AdView(bannerRefreshView.context).apply {
          adUnitId = bannerRefreshView.adUnitId
          bannerRefreshView.getAdSize()?.let { setAdSize(it) }
          adListener = createAdListener(this@apply)
          onPaidEventListener =
            object : OnPaidEventListener {
              override fun onPaidEvent(adValue: AdValue) {
                bannerRefreshView.onPaidEventListener?.onPaidEvent(adValue)
              }
            }
        }

      val adRequest =
        if (index == 0) {
          // Only include the previous banner analytics for the first ad request in the batch.
          buildAdRequest(
            previousRefreshRateInSeconds,
            previousIdleTimeInSeconds,
            previousAdSourceId,
          )
        } else {
          // For all subsequent requests in the batch, do not include the previous banner analytics.
          buildAdRequest()
        }

      adView.loadAd(adRequest)
      BannerRefreshLogger.log(BannerRefreshLogger.Event.LoadAd, "", bannerRefreshView.id)
      scope.launch { bannerCache.addUnloaded(adView) }
    }
  }

  /**
   * Creates a fully configured AdRequest for a new ad load.
   *
   * @param previousRefreshRateInSeconds The refresh rate in seconds of the previous banner ad.
   * @param previousIdleTimeInSeconds The idle time in seconds of the previous banner ad.
   * @param previousAdSourceId The ad source ID of the previous banner ad.
   */
  private fun buildAdRequest(
    previousRefreshRateInSeconds: Int? = null,
    previousIdleTimeInSeconds: Int? = null,
    previousAdSourceId: String? = null,
  ): AdRequest {
    val extras =
      adRequestBuilder.build().getNetworkExtrasBundle(AdMobAdapter::class.java) ?: Bundle()

    // Disable autorefresh.
    extras.putInt("_noRefresh", 1)
    // Indicate requests are using this banner refresh plugin.
    extras.putString("google-banner-refresh", Constants.VERSION)
    // Pass the BannerRefreshConfiguration values.
    extras.putInt(ADS_BUFFER_SIZE_KEY, configuration.adsBufferSize)
    extras.putInt(DEFAULT_REFRESH_RATE_KEY, configuration.defaultRefreshRateInSeconds)
    val adSourceRefreshRatesBundle = Bundle()
    configuration.adSourceRefreshRatesInSeconds.forEach { (key, value) ->
      adSourceRefreshRatesBundle.putInt(key, value)
    }
    extras.putBundle(REFRESH_RATE_OVERRIDES_KEY, adSourceRefreshRatesBundle)

    // Add the previous banner analytics if it's available.
    if (previousRefreshRateInSeconds != null) {
      extras.putInt(PREVIOUS_REFRESH_RATE_KEY, previousRefreshRateInSeconds)
    }
    if (previousIdleTimeInSeconds != null) {
      extras.putInt(PREVIOUS_IDLE_TIME_KEY, previousIdleTimeInSeconds)
    }
    if (previousAdSourceId != null) {
      extras.putString(PREVIOUS_AD_SOURCE_ID_KEY, previousAdSourceId)
    }

    adRequestBuilder.addNetworkExtrasBundle(AdMobAdapter::class.java, extras)
    // Indicate through request agent that requests are using this banner refresh plugin.
    adRequestBuilder.setRequestAgent("google-banner-refresh-${Constants.VERSION}")

    return adRequestBuilder.build()
  }

  /** Rotates the displayed banner ad by retrieving a cached ad and loads a new one. */
  internal suspend fun tryRotateBannerView() {
    bannerState = BannerState.READY_TO_ROTATE

    val nextBannerAd = bannerCache.popLoadedBannerAd()
    // If there is no next loaded banner ad, keep the current banner ad on screen and return.
    if (nextBannerAd == null) {
      // Keep track of the time it takes to rotate a banner ad.
      idleTimerController.start()
      BannerRefreshLogger.log(
        BannerRefreshLogger.Event.RotateFailure,
        "Starting idle timer.",
        bannerRefreshView.id,
      )
      return
    }

    // Get the previous banner view before rotating.
    val previousAdView = bannerRefreshView.currentAdView

    // Display the new ad.
    bannerState = BannerState.WAITING_FOR_IMPRESSION
    bannerRefreshView.display(nextBannerAd)

    // Get the idle time it takes to rotate a banner ad.
    val previousIdleTimeInSeconds = idleTimerController.idleTimeInSeconds
    BannerRefreshLogger.log(
      BannerRefreshLogger.Event.RotateSuccess,
      "Idle time: ${previousIdleTimeInSeconds}s, Banners in cache: ${bannerCache.getLoadedSize()}.",
      bannerRefreshView.id,
    )

    // Load a new banner ad after pulling one from the cache.
    if (previousAdView == null) {
      // Don't send previous banner analytics data if there is no previous banner.
      load()
    } else {
      // Get the ad source ID of the previous banner.
      val previousAdSourceId = previousAdView.responseInfo?.loadedAdapterResponseInfo?.adSourceId
      // Get the refresh rate of the previous banner
      val previousRefreshRateInSeconds: Int =
        if (previousAdSourceId != null) {
          configuration.adSourceRefreshRatesInSeconds[previousAdSourceId]
            ?: configuration.defaultRefreshRateInSeconds
        } else {
          configuration.defaultRefreshRateInSeconds
        }

      // Send the previous banner analytics if there is a previous banner.
      load(
        previousRefreshRateInSeconds = previousRefreshRateInSeconds,
        previousIdleTimeInSeconds = previousIdleTimeInSeconds,
        previousAdSourceId = previousAdSourceId,
      )
    }
    idleTimerController.resetAndStopTimer()

    // Get the adSource ID of the next banner ad.
    val nextAdSourceId = nextBannerAd.responseInfo?.loadedAdapterResponseInfo?.adSourceId

    // Only run the visibility check for third-party ads.
    if (
      nextAdSourceId != AdSource.ADMOB_NETWORK && nextAdSourceId != AdSource.ADMOB_NETWORK_WATERFALL
    ) {
      // Check for on-screen visibility of the `nextBannerAd`.
      while (!AdUtil.isAdViewVisible(nextBannerAd)) {
        // Check every 5s.
        delay(5000)
      }
      scheduleRotation(nextBannerAd)
    }
  }

  /**
   * Schedules the next ad rotation based on the current ad's refresh rate.
   *
   * @param adView The AdView for which to schedule the rotation.
   */
  internal fun scheduleRotation(adView: AdView) {
    // Only the AdView associated with the BannerRefreshView can schedule a rotation.
    if (adView !== bannerRefreshView.currentAdView) {
      return
    }

    // Prevent multiple rotation jobs from starting for the same ad.
    if (rotationJob?.isActive == true) {
      return
    }

    val adSourceName = adView.responseInfo?.loadedAdapterResponseInfo?.adSourceName
    val adSourceId = adView.responseInfo?.loadedAdapterResponseInfo?.adSourceId

    // Determine the refresh rate and its source.
    val (refreshRateInSeconds, refreshRateSource) =
      run {
        val overrideRate = adSourceId?.let { id -> configuration.adSourceRefreshRatesInSeconds[id] }
        if (overrideRate == null) {
          // No specific rate found, use the default.
          Pair(configuration.defaultRefreshRateInSeconds, "Default")
        } else {
          // A specific refresh rate was found for the ad source.
          Pair(overrideRate, "Override")
        }
      }

    bannerState = BannerState.ACTIVE
    BannerRefreshLogger.log(
      BannerRefreshLogger.Event.AdVisible,
      "Ad source name: ${adSourceName ?: ""}, Ad source ID: ${adSourceId ?: ""}, Refresh rate for ad source ID: ${refreshRateInSeconds}, Refresh rate source: ${refreshRateSource}.",
      bannerRefreshView.id,
    )

    // Schedule the next ad rotation.
    rotationJob =
      scope.launch {
        delay(refreshRateInSeconds * 1000L)
        rotationJob = null
        tryRotateBannerView()
      }
  }

  /**
   * Creates an [AdListener] for an [AdView] to handle ad events.
   *
   * This listener forwards events to the [bannerRefreshView]'s listener and also calls the
   * corresponding methods within the [BannerManager] to handle internal logic like caching and
   * refreshing.
   *
   * @param adView The [AdView] to create the listener for.
   * @return An [AdListener] instance.
   */
  internal fun createAdListener(adView: AdView): AdListener {
    return object : AdListener() {
      override fun onAdLoaded() {
        scope.launch {
          refreshBackoff.resetBackoff()
          bannerCache.addLoaded(adView)

          val adSourceName = adView.responseInfo?.loadedAdapterResponseInfo?.adSourceName
          val adSourceId = adView.responseInfo?.loadedAdapterResponseInfo?.adSourceId
          BannerRefreshLogger.log(
            BannerRefreshLogger.Event.LoadAdSuccess,
            "Ad source name: ${adSourceName ?: ""}, Ad source ID: ${adSourceId ?: ""}, Banners in cache:, ${bannerCache.getLoadedSize()}.",
            bannerRefreshView.id,
          )

          if (bannerState == BannerState.READY_TO_ROTATE && bannerCache.getLoadedSize() > 0) {
            tryRotateBannerView()
          }

          bannerRefreshView.adListener?.onAdLoaded()
        }
      }

      override fun onAdFailedToLoad(adError: LoadAdError) {
        scope.launch {
          bannerRefreshView.adListener?.onAdFailedToLoad(adError)

          val retryAdRequest = buildAdRequest()
          val currentBackoffInSeconds = refreshBackoff.getCurrentBackoffInSeconds()

          BannerRefreshLogger.log(
            BannerRefreshLogger.Event.LoadAdFailure,
            "${currentBackoffInSeconds}s until next retry.",
            bannerRefreshView.id,
          )

          refreshBackoff.increaseBackoff()
          delay(currentBackoffInSeconds * 1000L)
          adView.loadAd(retryAdRequest)
        }
      }

      override fun onAdImpression() {
        scope.launch {
          scheduleRotation(adView)
          bannerRefreshView.adListener?.onAdImpression()
        }
      }

      override fun onAdOpened() {
        bannerRefreshView.adListener?.onAdOpened()
      }

      override fun onAdClicked() {
        bannerRefreshView.adListener?.onAdClicked()
      }

      override fun onAdClosed() {
        bannerRefreshView.adListener?.onAdClosed()
      }

      override fun onAdSwipeGestureClicked() {
        bannerRefreshView.adListener?.onAdSwipeGestureClicked()
      }
    }
  }

  fun pause() {
    bannerCache.pause()
  }

  fun resume() {
    bannerCache.resume()
  }

  fun destroy() {
    bannerCache.destroy()
    scope.cancel()
    rotationJob = null
    idleTimerController.destroy()
  }

  internal companion object {
    const val ADS_BUFFER_SIZE_KEY = "brb"
    const val DEFAULT_REFRESH_RATE_KEY = "brrd"
    const val REFRESH_RATE_OVERRIDES_KEY = "brro"
    const val PREVIOUS_REFRESH_RATE_KEY = "brrp"
    const val PREVIOUS_AD_SOURCE_ID_KEY = "brpas"
    const val PREVIOUS_IDLE_TIME_KEY = "brpi"
  }
}
