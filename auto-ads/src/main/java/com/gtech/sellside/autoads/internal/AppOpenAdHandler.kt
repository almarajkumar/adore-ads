package com.gtech.sellside.autoads.internal

import android.app.Activity
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAdPreloader
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.AdValue as GmaAdValue
import com.gtech.sellside.autoads.AdCallback
import com.gtech.sellside.autoads.AdFormat
import com.gtech.sellside.autoads.AdValue

/**
 * Handler for App Open ads.
 */
internal class AppOpenAdHandler(
  adUnitId: String,
  requestParameters: Map<String, String> = emptyMap(),
  bufferSize: Int? = null,
) : BaseFullScreenAdHandler<AppOpenAd, AppOpenAdEventCallback>(
  adUnitId,
  AdFormat.APP_OPEN,
  requestParameters,
  bufferSize
) {

  override fun triggerPreload() {
    AppOpenAdPreloader.start(adUnitId, buildPreloadConfiguration(), createPreloadCallback())
  }

  override fun pollAd(): AppOpenAd? {
    return AppOpenAdPreloader.pollAd(adUnitId)
  }

  override fun isAdAvailable(): Boolean {
    return AppOpenAdPreloader.isAdAvailable(adUnitId)
  }

  override fun createFullScreenContentCallback(
    callback: AdCallback,
  ): AppOpenAdEventCallback {
    return object : AppOpenAdEventCallback {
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
    ad: AppOpenAd,
    activity: Activity,
    callback: AppOpenAdEventCallback,
    adCallback: AdCallback,
  ) {
    ad.adEventCallback = callback
    ad.show(activity)
  }
}
