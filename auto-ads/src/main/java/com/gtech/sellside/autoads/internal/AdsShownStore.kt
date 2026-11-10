package com.gtech.sellside.autoads.internal

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistence for the per-format "ads shown" counter so an `ads_shown` cap survives process death.
 * Without this the counter is in-memory only and resets on every cold start, making a cap like
 * `ads_shown max:100` effectively unbounded.
 */
internal interface AdsShownPersistence {
  /** The current count for this format, honoring the reset window. */
  fun load(): Int

  /** Persist the latest count. */
  fun save(count: Int)
}

/**
 * SharedPreferences-backed counter with a DAILY reset: the count is stamped with the day it was
 * written, and [load] returns 0 once the day rolls over, so `ads_shown` means "per day".
 */
internal class DailyAdsShownStore(
  context: Context,
  format: String,
) : AdsShownPersistence {

  private val prefs =
    context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
  private val countKey = "ads_shown_$format"
  private val dayKey = "ads_shown_day_$format"

  private fun today(): String = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

  override fun load(): Int =
    if (prefs.getString(dayKey, "") == today()) prefs.getInt(countKey, 0) else 0

  override fun save(count: Int) {
    prefs.edit().putInt(countKey, count).putString(dayKey, today()).apply()
  }

  private companion object {
    const val PREFS = "autoads_counters"
  }
}
