package com.gtech.sellside.autoads.internal

import com.gtech.sellside.autoads.AdFormat

/**
 * The context object passed to every [com.gtech.sellside.autoads.AdRule] evaluation.
 *
 * @property formatToShow The [com.gtech.sellside.autoads.AdFormat] currently being considered for display.
 * @property stateMap A map of all known ad format states.
 * @property totalScreens Total count of screen transitions this session.
 * @property totalAppOpens Total count of app starts this session.
 */
internal data class AdShowContext(
  val formatToShow: AdFormat,
  val stateMap: Map<AdFormat, AdState>,
  val totalScreens: Int = 0,
  val totalAppOpens: Int = 0,
)