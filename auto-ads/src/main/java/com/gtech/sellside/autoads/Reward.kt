package com.gtech.sellside.autoads

/**
 * A Reward granted by a rewarded ad.
 *
 * @property amount The amount of the reward.
 * @property type The type of the reward.
 */
data class Reward(
  val amount: Int,
  val type: String,
)