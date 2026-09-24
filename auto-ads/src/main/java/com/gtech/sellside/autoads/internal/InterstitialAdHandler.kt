package com.gtech.sellside.autoads.internal

import android.app.Activity
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.AdValue as GmaAdValue
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAdPreloader
import com.gtech.sellside.autoads.AdCallback
import com.gtech.sellside.autoads.AdFormat
import com.gtech.sellside.autoads.AdValue

internal class InterstitialAdHandler(
  adUnitId: String,
  requestParameters: Map<String, String> = emptyMap(),
  bufferSize: Int? = null,
) : BaseFullScreenAdHandler<InterstitialAd, InterstitialAdEventCallback>(
  adUnitId,
  AdFormat.INTERSTITIAL,
  requestParameters,
  bufferSize
) {

  override fun triggerPreload() {
    val started = InterstitialAdPreloader.start(adUnitId, buildPreloadConfiguration(), createPreloadCallback())
    android.util.Log.i("AutoAdsPreload", "[INTERSTITIAL] preloader start requested unit=$adUnitId returned=$started")
  }

  override fun pollAd(): InterstitialAd? {
    return InterstitialAdPreloader.pollAd(adUnitId)
  }

  override fun isAdAvailable(): Boolean {
    return InterstitialAdPreloader.isAdAvailable(adUnitId)
  }

  override fun createFullScreenContentCallback(
    callback: AdCallback,
  ): InterstitialAdEventCallback {
    return object : InterstitialAdEventCallback {
      override fun onAdShowedFullScreenContent() {
        callback.onAdShown(format)
      }

      override fun onAdDismissedFullScreenContent() {
        callback.onAdDismissed(format)
      }

      override fun onAdFailedToShowFullScreenContent(fullScreenContentError: FullScreenContentError) {
        callback.onAdFailedToShow(format, fullScreenContentError.code.value, fullScreenContentError.message)
      }

      override fun onAdClicked() {
        callback.onAdClicked(format)
      }

      override fun onAdImpression() {
        callback.onAdImpression(format)
      }

      override fun onAdPaid(value: GmaAdValue) {
        callback.onPaidEvent(
          format,
          AdValue(
            value.currencyCode,
            value.precisionType.ordinal,
            value.valueMicros
          )
        )
      }
    }
  }

  override fun showWithCallback(
    ad: InterstitialAd,
    activity: Activity,
    callback: InterstitialAdEventCallback,
    adCallback: AdCallback,
  ) {
    ad.adEventCallback = callback
    ad.show(activity)
  }
}
