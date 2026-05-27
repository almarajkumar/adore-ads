package com.adoreapps.ai.ads.nextgen.wrapper

import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardItem

/**
 * Wraps the user-earned reward payload from a rewarded ad show.
 */
class ApRewardItem internal constructor(
    private val delegate: RewardItem,
) {

    fun getAmount(): Int = delegate.amount

    fun getType(): String = delegate.type ?: ""
}
