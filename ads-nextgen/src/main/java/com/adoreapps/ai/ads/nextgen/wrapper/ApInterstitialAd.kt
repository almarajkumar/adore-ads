package com.adoreapps.ai.ads.nextgen.wrapper

import android.app.Activity
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd

/**
 * Wraps a GMA Next-Gen [InterstitialAd] so the consumer surface does not
 * leak the next-gen package directly.
 *
 * Most callers should use [com.adoreapps.ai.ads.AdoreAds.interstitialAds]
 * `loadAndShow(...)` instead of holding this wrapper directly.
 */
class ApInterstitialAd internal constructor(
    internal val delegate: InterstitialAd,
) {

    /** Show the interstitial. Must be called on the main thread. */
    fun show(activity: Activity) {
        delegate.show(activity)
    }
}
