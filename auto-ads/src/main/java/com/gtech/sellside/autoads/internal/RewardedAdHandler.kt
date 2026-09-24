package com.gtech.sellside.autoads.internal

import android.app.Activity
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.AdValue as GmaAdValue
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAd
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAdPreloader
import com.gtech.sellside.autoads.AdCallback
import com.gtech.sellside.autoads.AdFormat
import com.gtech.sellside.autoads.AdValue
import com.gtech.sellside.autoads.Reward

internal class RewardedAdHandler(
  adUnitId: String,
  requestParameters: Map<String, String> = emptyMap(),
  bufferSize: Int? = null,
) : BaseFullScreenAdHandler<RewardedAd, RewardedAdEventCallback>(
  adUnitId,
  AdFormat.REWARDED,
  requestParameters,
  bufferSize
) {

  override fun triggerPreload() {
    RewardedAdPreloader.start(adUnitId, buildPreloadConfiguration(), createPreloadCallback())
  }

  override fun pollAd(): RewardedAd? {
    return RewardedAdPreloader.pollAd(adUnitId)
  }

  override fun isAdAvailable(): Boolean {
    return RewardedAdPreloader.isAdAvailable(adUnitId)
  }

  override fun createFullScreenContentCallback(
    callback: AdCallback,
  ): RewardedAdEventCallback {
    return object : RewardedAdEventCallback {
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
    ad: RewardedAd,
    activity: Activity,
    callback: RewardedAdEventCallback,
    adCallback: AdCallback,
  ) {
    ad.adEventCallback = callback
    ad.show(activity) { rewardItem ->
      adCallback.onUserEarnedReward(format, Reward(rewardItem.amount, rewardItem.type))
    }
  }
}
