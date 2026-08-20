package com.adoreapps.ai.ads;

import androidx.annotation.NonNull;

import com.adoreapps.ai.ads.wrapper.ApAdError;
import com.adoreapps.ai.ads.wrapper.ApAdNative;
import com.adoreapps.ai.ads.wrapper.ApAdView;
import com.adoreapps.ai.ads.wrapper.ApInterstitialAd;
import com.adoreapps.ai.ads.wrapper.ApRewardItem;

/**
 * Callback for ad lifecycle events — Next-Gen variant.
 *
 * <p>Mirrors the legacy {@code :ads} module's {@code AdCallback} shape;
 * apps switching modules typically only need to update import statements
 * for the {@code Ap*} wrapper types.
 */
public class AdCallback {

    public AdCallback() {}

    public void onAdClosed() {}

    public void onNextScreen() {}

    public void onAdShowedFullScreenContent() {}

    public void onAdFailedToLoad(@NonNull ApAdError error) {}

    public void onAdLoaded() {}

    public void onAdLoaded(ApAdView adView) {}

    public void onResultInterstitialAd(ApInterstitialAd interstitialAd) {}

    public void onNativeAds(ApAdNative nativeAd) {}

    public void onNativeAds(ApAdNative nativeAd, String unitID) {}

    /**
     * The ad just delivered came from the house-ad fallback pool, not from the placement's own
     * waterfall — i.e. every configured unit failed. Fires immediately before the matching
     * {@code onNativeAds}, so a caller that only cares about "is something on screen" can ignore
     * it. Default no-op; existing subclasses are unaffected.
     */
    public void onFallbackAdServed(String source) {}

    public void onAdFailedToShowFullScreenContent(@NonNull ApAdError error) {}

    public void onUserEarnedReward(ApRewardItem rewardItem) {}

    public void onAdClicked() {}

    public void onAdImpression() {}

    public void onAdDismissedFullScreenContent() {}
}
