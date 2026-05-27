package com.adoreapps.ai.ads.nextgen.wrapper

import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd

/**
 * Wraps a Next-Gen [AppOpenAd]. Held internally by [AppOpenAdManager].
 */
class ApAppOpenAd internal constructor(
    internal val delegate: AppOpenAd,
    internal val loadTimeMs: Long = System.currentTimeMillis(),
) {

    /** App open ads expire ~4h after load. */
    fun isExpired(maxAgeMs: Long = 4 * 60 * 60 * 1000L): Boolean =
        System.currentTimeMillis() - loadTimeMs > maxAgeMs
}
