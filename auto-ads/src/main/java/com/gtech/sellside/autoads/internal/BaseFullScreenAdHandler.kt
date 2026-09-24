package com.gtech.sellside.autoads.internal

import android.app.Activity
import android.os.Bundle
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.common.AdEventCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.common.PreloadCallback
import com.google.android.libraries.ads.mobile.sdk.common.PreloadConfiguration
import com.google.android.libraries.ads.mobile.sdk.common.ResponseInfo
import com.gtech.sellside.autoads.AdCallback
import com.gtech.sellside.autoads.AdFormat
import com.gtech.sellside.autoads.AdValue
import com.gtech.sellside.autoads.Reward
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

internal abstract class BaseFullScreenAdHandler<T: Any, C: AdEventCallback>(
  protected val adUnitId: String,
  protected val format: AdFormat,
  internal val requestParameters: Map<String, String> = emptyMap(),
  /** Preload buffer size; null → SDK default. */
  private val bufferSize: Int? = null,
): AdHandler {

  private val lock = Any()
  private val loadWaiters = mutableListOf<(Boolean) -> Unit>()

  protected abstract fun triggerPreload()
  protected abstract fun pollAd(): T?
  protected abstract fun isAdAvailable(): Boolean

  protected abstract fun showWithCallback(
    ad: T,
    activity: Activity,
    callback: C,
    adCallback: AdCallback,
  )

  protected abstract fun createFullScreenContentCallback(
    callback: AdCallback,
  ): C

  override fun isAdLoaded(): Boolean = isAdAvailable()

  override suspend fun awaitAdLoaded(): Boolean {
    if (isAdLoaded()) return true
    return suspendCancellableCoroutine { continuation ->
      val listener: (Boolean) -> Unit = { loaded ->
        if (continuation.isActive) {
          continuation.resume(loaded)
        }
      }
      val alreadyLoaded = synchronized(lock) {
        if (isAdLoaded()) {
          true
        } else {
          loadWaiters.add(listener)
          false
        }
      }
      if (alreadyLoaded) {
        if (continuation.isActive) {
          continuation.resume(true)
        }
        return@suspendCancellableCoroutine
      }
      continuation.invokeOnCancellation {
        synchronized(lock) {
          loadWaiters.remove(listener)
        }
      }
    }
  }

  protected fun createPreloadCallback(): PreloadCallback {
    return object : PreloadCallback {
      override fun onAdPreloaded(preloadId: String, responseInfo: ResponseInfo) {
        Log.i("AutoAdsPreload", "[$format] preloaded ✓ unit=$adUnitId available=${isAdAvailable()}")
        notifyLoadWaiters(true)
      }

      override fun onAdFailedToPreload(preloadId: String, adError: LoadAdError) {
        Log.w("AutoAdsPreload", "[$format] preload FAILED unit=$adUnitId " +
            "code=${adError.code} msg=${adError.message}")
        notifyLoadWaiters(false)
      }
    }
  }

  protected fun notifyLoadWaiters(loaded: Boolean) {
    val waiters = synchronized(lock) {
      val copy = ArrayList(loadWaiters)
      loadWaiters.clear()
      copy
    }
    waiters.forEach { it(loaded) }
  }

  override fun start() {
    triggerPreload()
  }

  /**
   * Utility to build a standard [PreloadConfiguration] including all [requestParameters].
   */
  protected fun buildPreloadConfiguration(): PreloadConfiguration {
    val extras =
      Bundle().apply {
        requestParameters.forEach { (key, value) ->
          putString(key, value)
        }
      }
    val adRequest =
      AdRequest
        .Builder(adUnitId)
        .setGoogleExtrasBundle(extras)
        .build()
    return if (bufferSize != null) PreloadConfiguration(adRequest, bufferSize)
           else PreloadConfiguration(adRequest)
  }

  private fun wrapAdCallback(activity: Activity, callback: AdCallback): AdCallback {
    return object : AdCallback {
      override fun onAdShown(format: AdFormat) {
        activity.runOnUiThread { callback.onAdShown(format) }
      }
      override fun onAdDismissed(format: AdFormat) {
        activity.runOnUiThread { callback.onAdDismissed(format) }
      }
      override fun onAdFailedToShow(format: AdFormat, errorCode: Int, errorMessage: String) {
        activity.runOnUiThread { callback.onAdFailedToShow(format, errorCode, errorMessage) }
      }
      override fun onAdClicked(format: AdFormat) {
        activity.runOnUiThread { callback.onAdClicked(format) }
      }
      override fun onAdImpression(format: AdFormat) {
        activity.runOnUiThread { callback.onAdImpression(format) }
      }
      override fun onAdNotAvailable(format: AdFormat) {
        activity.runOnUiThread { callback.onAdNotAvailable(format) }
      }
      override fun onAdNotAllowed(format: AdFormat, ruleLabel: String, reason: String) {
        activity.runOnUiThread { callback.onAdNotAllowed(format, ruleLabel, reason) }
      }
      override fun onUserEarnedReward(format: AdFormat, reward: Reward) {
        activity.runOnUiThread { callback.onUserEarnedReward(format, reward) }
      }
      override fun onPaidEvent(format: AdFormat, adValue: AdValue) {
        activity.runOnUiThread { callback.onPaidEvent(format, adValue) }
      }
    }
  }

  override fun showAd(
    activity: Activity,
    callback: AdCallback,
  ) {
    val mainThreadCallback = wrapAdCallback(activity, callback)
    pollAd()?.let { ad ->
      showWithCallback(
        ad,
        activity,
        createFullScreenContentCallback(mainThreadCallback),
        mainThreadCallback
      )
    } ?: run {
      mainThreadCallback.onAdNotAvailable(format)
    }
  }
}
