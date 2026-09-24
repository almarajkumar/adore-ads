package com.gtech.sellside.autoads

import android.app.Activity
import com.gtech.sellside.autoads.internal.AdHandler
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A handle to a rewarded ad that has been prepared and is ready to be shown.
 *
 * A [RewardedAd] is obtained via [AutoAds.getRewardedAd]. Once shown, the ad is
 * considered consumed and should not be used again. Subsequent calls to [show]
 * will throw an [IllegalStateException].
 */
class RewardedAd internal constructor(
  private val handler: AdHandler,
  private val internalCallback: AdCallback,
) {

  private val consumed = AtomicBoolean(false)

  /**
   * Shows the rewarded ad.
   *
   * @param activity The [Activity] context in which to show the ad.
   * @param callback An optional [AdCallback] to handle events for this show call.
   * @throws IllegalStateException if the ad has already been shown.
   */
  fun show(
    activity: Activity,
    callback: AdCallback? = null,
  ) {
    if (consumed.getAndSet(true)) {
      throw IllegalStateException("RewardedAd has already been shown and cannot be reused.")
    }

    val proxyCallback = object : AdCallback {
      override fun onAdShown(format: AdFormat) {
        internalCallback.onAdShown(format)
        callback?.onAdShown(format)
      }

      override fun onAdDismissed(format: AdFormat) {
        internalCallback.onAdDismissed(format)
        callback?.onAdDismissed(format)
      }

      override fun onAdFailedToShow(format: AdFormat, errorCode: Int, errorMessage: String) {
        internalCallback.onAdFailedToShow(format, errorCode, errorMessage)
        callback?.onAdFailedToShow(format, errorCode, errorMessage)
      }

      override fun onAdClicked(format: AdFormat) {
        internalCallback.onAdClicked(format)
        callback?.onAdClicked(format)
      }

      override fun onAdImpression(format: AdFormat) {
        internalCallback.onAdImpression(format)
        callback?.onAdImpression(format)
      }

      override fun onAdNotAvailable(format: AdFormat) {
        internalCallback.onAdNotAvailable(format)
        callback?.onAdNotAvailable(format)
      }

      override fun onAdNotAllowed(format: AdFormat, ruleLabel: String, reason: String) {
        internalCallback.onAdNotAllowed(format, ruleLabel, reason)
        callback?.onAdNotAllowed(format, ruleLabel, reason)
      }

      override fun onUserEarnedReward(format: AdFormat, reward: Reward) {
        internalCallback.onUserEarnedReward(format, reward)
        callback?.onUserEarnedReward(format, reward)
      }

      override fun onPaidEvent(format: AdFormat, adValue: AdValue) {
        internalCallback.onPaidEvent(format, adValue)
        callback?.onPaidEvent(format, adValue)
      }
    }

    handler.showAd(activity, proxyCallback)
  }
}
