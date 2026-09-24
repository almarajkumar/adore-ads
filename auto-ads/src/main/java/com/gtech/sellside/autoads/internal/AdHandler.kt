package com.gtech.sellside.autoads.internal

import android.app.Activity
import com.gtech.sellside.autoads.AdCallback

internal interface AdHandler {
  fun start()
  fun showAd(
    activity: Activity,
    callback: AdCallback,
  )
  fun isAdLoaded(): Boolean
  suspend fun awaitAdLoaded(): Boolean
}