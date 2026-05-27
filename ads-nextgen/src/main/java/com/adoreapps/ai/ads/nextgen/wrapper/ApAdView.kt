package com.adoreapps.ai.ads.nextgen.wrapper

import com.google.android.libraries.ads.mobile.sdk.banner.AdView

/**
 * Wraps a Next-Gen [AdView] (the banner View). Held by [BannerAdManager] for
 * lifecycle (pause/resume/destroy) — consumer apps usually don't construct this
 * directly.
 */
class ApAdView internal constructor(
    internal val delegate: AdView,
)
