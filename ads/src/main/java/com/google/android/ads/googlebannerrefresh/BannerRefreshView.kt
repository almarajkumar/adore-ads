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

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.widget.FrameLayout
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.OnPaidEventListener
import com.google.android.gms.ads.ResponseInfo

/** A view that displays and refreshes a banner ad. */
class BannerRefreshView
@JvmOverloads
constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0,
  defStyleRes: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr, defStyleRes) {
  private var _adUnitId: String? = null
  private var adSize: AdSize? = null
  private var configuration: BannerRefreshConfiguration? = null
  internal var bannerManager: BannerManager? = null
  internal var id = System.identityHashCode(this)
  internal var currentAdView: AdView? = null

  /**
   * Returns the [ResponseInfo] object for the loaded ad. Returns `null` until the ad successfully
   * loads.
   */
  val responseInfo: ResponseInfo?
    get() = currentAdView?.responseInfo

  /**
   * Returns `true` if the current ad is a collapsible banner. Returns `false` until an ad is
   * loaded.
   */
  val isCollapsible: Boolean
    get() = currentAdView?.isCollapsible == true

  /**
   * Returns `true` if the banner refresh view is ready to rotate and the buffer is empty. Returns
   * `false` otherwise.
   *
   * Note: This method may still be `false` while ads are loading to fill up the buffer.
   */
  val isLoading: Boolean
    get() = bannerManager?.bannerState == BannerManager.BannerState.READY_TO_ROTATE

  /** Sets the [AdListener] for the banner refresh view. */
  var adListener: AdListener? = null

  /** Sets the [OnPaidEventListener] for the banner refresh view. */
  var onPaidEventListener: OnPaidEventListener? = null

  var adUnitId: String
    get() = checkNotNull(_adUnitId) { "adUnitId must not be null." }
    set(value) {
      if (_adUnitId == null) {
        _adUnitId = value
      } else {
        Log.w(Constants.TAG, "Ignoring new ad unit ID. It can only be set once.")
      }
    }

  /**
   * Loads and starts refreshing banner ads.
   *
   * @param builder The [AdRequest.Builder] to use for loading ads.
   */
  fun load(builder: AdRequest.Builder) {
    if (_adUnitId == null || adSize == null || configuration == null) {
      Log.e(
        Constants.TAG,
        "Cannot load ads: Required refresh parameters (adUnitId, adSize, configuration) are not all set.",
      )
      return
    }

    configuration?.let { it ->
      BannerRefreshLogger.log(
        BannerRefreshLogger.Event.Start,
        "Ads buffer size: ${it.adsBufferSize}, Refresh rate: ${it.defaultRefreshRateInSeconds}, Refresh overrides: ${it.adSourceRefreshRatesInSeconds}.",
        id,
      )

      // Destroy the banner manager if it already exists to release any resources.
      bannerManager?.destroy()
      bannerManager = BannerManager(this, it, builder)
      bannerManager?.load(it.adsBufferSize)
    }
  }

  fun setConfiguration(configuration: BannerRefreshConfiguration) {
    if (this.configuration == null) {
      this.configuration = configuration
    } else {
      Log.w(Constants.TAG, "Ignoring new configuration. It can only be set once.")
    }
  }

  fun getConfiguration(): BannerRefreshConfiguration? {
    return configuration
  }

  fun setAdSize(adSize: AdSize) {
    if (this.adSize == null) {
      this.adSize = adSize
    } else {
      Log.w(Constants.TAG, "Ignoring new ad size. It can only be set once.")
    }
  }

  fun getAdSize(): AdSize? {
    return adSize
  }

  internal fun display(adView: AdView) {
    removeAllViews()
    addView(adView)
    currentAdView = adView
  }

  /**
   * Pauses any extra processing associated with the current ad view. This method should be called
   * in the parent Activity's `onPause` method.
   *
   * @see [android.app.Activity.onPause]
   */
  fun pause() {
    currentAdView?.pause()
    bannerManager?.pause()
  }

  /**
   * Resumes the current ad view after a previous call to [pause]. This method should be called in
   * the parent Activity's `onResume` method.
   *
   * @see [android.app.Activity.onResume]
   * @see [pause]
   */
  fun resume() {
    currentAdView?.resume()
    bannerManager?.resume()
  }

  /** Cleans up resources held by the view. */
  fun destroy() {
    bannerManager?.destroy()
    bannerManager = null

    currentAdView?.destroy()
    currentAdView = null
  }

  override fun onDetachedFromWindow() {
    destroy()
    super.onDetachedFromWindow()
  }

  companion object {
    /** A flag to enable or disable logging. Defaults to `true`. */
    var isDebugLoggingEnabled = true
  }
}
