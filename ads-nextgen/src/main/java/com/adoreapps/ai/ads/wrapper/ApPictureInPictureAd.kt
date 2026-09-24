package com.adoreapps.ai.ads.wrapper

import com.google.android.libraries.ads.mobile.sdk.pip.PictureInPictureAd

/**
 * Wraps a Next-Gen [PictureInPictureAd] (GMA Next-Gen SDK 1.4.0+). Held internally by
 * PipAdManager.
 *
 * <p>PiP is a floating, movable ad window that stays on top of app content — the user keeps
 * interacting with the app while the ad is visible. The wrapper tracks the load time so the
 * manager can age-out a stale ad, mirroring [ApAppOpenAd].
 */
@OptIn(com.google.android.libraries.ads.mobile.sdk.common.ExperimentalApi::class)
class ApPictureInPictureAd internal constructor(
    internal val delegate: PictureInPictureAd,
    internal val loadTimeMs: Long = System.currentTimeMillis(),
) {

    /** Treat a cached PiP ad as stale after [maxAgeMs] (default 1h) and reload before showing. */
    fun isExpired(maxAgeMs: Long = 60 * 60 * 1000L): Boolean =
        System.currentTimeMillis() - loadTimeMs > maxAgeMs
}
