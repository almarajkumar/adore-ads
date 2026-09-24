package com.gtech.sellside.autoads

/**
 * Value of an ad, used for paid events.
 *
 * @property currencyCode The ISO 4217 currency code.
 * @property precisionType The precision type.
 * @property valueMicros The value in micros.
 */
data class AdValue(
  val currencyCode: String,
  val precisionType: Int,
  val valueMicros: Long,
)
