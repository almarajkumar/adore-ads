package com.gtech.sellside.autoads

interface AdCallback {
  fun onAdShown(format: AdFormat) {}
  fun onAdDismissed(format: AdFormat) {}
  fun onAdFailedToShow(format: AdFormat, errorCode: Int, errorMessage: String) {}
  fun onAdClicked(format: AdFormat) {}
  fun onAdImpression(format: AdFormat) {}
  fun onAdNotAvailable(format: AdFormat) {}
  fun onAdNotAllowed(format: AdFormat, ruleLabel: String, reason: String) {}
  fun onUserEarnedReward(format: AdFormat, reward: Reward) {}
  fun onPaidEvent(format: AdFormat, adValue: AdValue) {}
}

