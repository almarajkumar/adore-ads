package com.adoreapps.ai.ads.nextgen.wrapper

import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd

/**
 * Wraps a Next-Gen [NativeAd]. The next-gen SDK no longer provides a
 * `NativeAdView` for click registration — apps must bind asset views
 * manually. Use [com.adoreapps.ai.ads.AdoreAds.nativeAds] helpers.
 */
class ApAdNative internal constructor(
    internal val delegate: NativeAd,
) {

    /** Underlying next-gen ad — escape hatch for direct binding when needed. */
    fun getNativeAd(): NativeAd = delegate
}
