package com.adoreapps.ai.ads.manager

import android.content.Context
import android.util.Log
import com.google.android.libraries.ads.mobile.sdk.appopen.AppOpenAd
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.interstitial.InterstitialAd
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAd
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Manual preload pool for the GMA Next-Gen SDK (interstitial / rewarded /
 * app-open). The next-gen SDK does not expose the legacy
 * `InterstitialAdPreloader` family, so this is a from-scratch manual pool
 * mirroring the legacy `:ads` `AdPreloadManager` v1.5.6 behaviour:
 *
 *  - Each cached ad is wrapped in a [Holder] with a load timestamp; polled
 *    ads past their TTL are dropped, never served (avoids invalid impressions).
 *  - Per-placement exponential backoff after a failed load
 *    (`min(60s, 1000 * 2^attempt)`), reset on success.
 *  - Thread-safe (ConcurrentHashMap + ConcurrentLinkedQueue).
 *
 * TTLs follow AdMob policy: 60 min for interstitial/rewarded, 4 h for app-open.
 */
object AdPreloadManager {

    @JvmStatic
    fun getInstance(): AdPreloadManager = this

    private const val TAG = "AdoreAds-NG-Preload"

    private const val INTERSTITIAL_TTL_MS = 60L * 60 * 1000
    private const val REWARD_TTL_MS = 60L * 60 * 1000
    private const val APP_OPEN_TTL_MS = 4L * 60 * 60 * 1000

    private class Holder<T>(val ad: T) {
        val loadedAtMs = System.currentTimeMillis()
        fun isExpired(ttl: Long) = System.currentTimeMillis() - loadedAtMs > ttl
    }

    private val interstitialQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<Holder<InterstitialAd>>>()
    private val rewardQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<Holder<RewardedAd>>>()
    private val appOpenQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<Holder<AppOpenAd>>>()

    private val interstitialAdIds = ConcurrentHashMap<String, String>()
    private val rewardAdIds = ConcurrentHashMap<String, String>()
    private val appOpenAdIds = ConcurrentHashMap<String, String>()

    private val bufferSizes = ConcurrentHashMap<String, Int>()
    private val loading = ConcurrentHashMap<String, Boolean>()

    private val blockedUntilMs = ConcurrentHashMap<String, Long>()
    private val retryAttempts = ConcurrentHashMap<String, Int>()

    private fun backoffAllows(key: String): Boolean {
        val until = blockedUntilMs[key] ?: return true
        return System.currentTimeMillis() >= until
    }

    private fun noteFailure(key: String) {
        val attempt = (retryAttempts[key] ?: 0) + 1
        retryAttempts[key] = attempt
        val backoff = minOf(60_000L, 1000L * (1L shl minOf(6, attempt)))
        blockedUntilMs[key] = System.currentTimeMillis() + backoff
        Log.w(TAG, "Preload backoff ${backoff}ms for $key (attempt $attempt)")
    }

    private fun noteSuccess(key: String) {
        retryAttempts.remove(key)
        blockedUntilMs.remove(key)
    }

    private fun <T> dropExpired(queue: ConcurrentLinkedQueue<Holder<T>>?, ttl: Long) {
        if (queue == null) return
        while (queue.peek()?.isExpired(ttl) == true) queue.poll()
    }

    // ---------------- INTERSTITIAL ----------------

    @JvmStatic
    fun startInterstitial(context: Context, placementKey: String, adUnitId: String, bufferSize: Int) {
        interstitialAdIds[placementKey] = adUnitId
        bufferSizes[placementKey] = bufferSize.coerceIn(1, 4)
        replenishInterstitial(context, placementKey)
    }

    private fun replenishInterstitial(context: Context, placementKey: String) {
        val backoffKey = "inter_$placementKey"
        if (!backoffAllows(backoffKey)) return
        val queue = interstitialQueues.getOrPut(placementKey) { ConcurrentLinkedQueue() }
        val target = bufferSizes[placementKey] ?: 1
        dropExpired(queue, INTERSTITIAL_TTL_MS)
        if (queue.size >= target) return
        if (loading[backoffKey] == true) return
        loading[backoffKey] = true
        val adUnitId = interstitialAdIds[placementKey] ?: run { loading[backoffKey] = false; return }

        InterstitialAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<InterstitialAd> {
                override fun onAdLoaded(ad: InterstitialAd) {
                    queue.offer(Holder(ad))
                    noteSuccess(backoffKey)
                    loading[backoffKey] = false
                    Log.d(TAG, "Preloaded interstitial $placementKey (${queue.size}/$target)")
                    if (queue.size < target) replenishInterstitial(context, placementKey)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    loading[backoffKey] = false
                    noteFailure(backoffKey)
                    Log.w(TAG, "Preload interstitial failed $placementKey: ${adError.message}")
                }
            },
        )
    }

    @JvmStatic
    fun pollInterstitial(context: Context, placementKey: String): InterstitialAd? {
        val queue = interstitialQueues[placementKey]
        dropExpired(queue, INTERSTITIAL_TTL_MS)
        val ad = queue?.poll()?.ad
        replenishInterstitial(context, placementKey)
        return ad
    }

    @JvmStatic
    fun hasInterstitial(placementKey: String): Boolean {
        val queue = interstitialQueues[placementKey]
        dropExpired(queue, INTERSTITIAL_TTL_MS)
        return queue != null && queue.isNotEmpty()
    }

    // ---------------- REWARD ----------------

    @JvmStatic
    fun startReward(context: Context, placementKey: String, adUnitId: String, bufferSize: Int) {
        rewardAdIds[placementKey] = adUnitId
        bufferSizes[placementKey] = bufferSize.coerceIn(1, 4)
        replenishReward(context, placementKey)
    }

    private fun replenishReward(context: Context, placementKey: String) {
        val backoffKey = "reward_$placementKey"
        if (!backoffAllows(backoffKey)) return
        val queue = rewardQueues.getOrPut(placementKey) { ConcurrentLinkedQueue() }
        val target = bufferSizes[placementKey] ?: 1
        dropExpired(queue, REWARD_TTL_MS)
        if (queue.size >= target) return
        if (loading[backoffKey] == true) return
        loading[backoffKey] = true
        val adUnitId = rewardAdIds[placementKey] ?: run { loading[backoffKey] = false; return }

        RewardedAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<RewardedAd> {
                override fun onAdLoaded(ad: RewardedAd) {
                    queue.offer(Holder(ad))
                    noteSuccess(backoffKey)
                    loading[backoffKey] = false
                    Log.d(TAG, "Preloaded reward $placementKey (${queue.size}/$target)")
                    if (queue.size < target) replenishReward(context, placementKey)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    loading[backoffKey] = false
                    noteFailure(backoffKey)
                    Log.w(TAG, "Preload reward failed $placementKey: ${adError.message}")
                }
            },
        )
    }

    @JvmStatic
    fun pollReward(context: Context, placementKey: String): RewardedAd? {
        val queue = rewardQueues[placementKey]
        dropExpired(queue, REWARD_TTL_MS)
        val ad = queue?.poll()?.ad
        replenishReward(context, placementKey)
        return ad
    }

    @JvmStatic
    fun hasReward(placementKey: String): Boolean {
        val queue = rewardQueues[placementKey]
        dropExpired(queue, REWARD_TTL_MS)
        return queue != null && queue.isNotEmpty()
    }

    // ---------------- APP OPEN ----------------

    @JvmStatic
    fun startAppOpen(context: Context, placementKey: String, adUnitId: String, bufferSize: Int) {
        appOpenAdIds[placementKey] = adUnitId
        bufferSizes[placementKey] = bufferSize.coerceIn(1, 4)
        replenishAppOpen(context, placementKey)
    }

    private fun replenishAppOpen(context: Context, placementKey: String) {
        val backoffKey = "appopen_$placementKey"
        if (!backoffAllows(backoffKey)) return
        val queue = appOpenQueues.getOrPut(placementKey) { ConcurrentLinkedQueue() }
        val target = bufferSizes[placementKey] ?: 1
        dropExpired(queue, APP_OPEN_TTL_MS)
        if (queue.size >= target) return
        if (loading[backoffKey] == true) return
        loading[backoffKey] = true
        val adUnitId = appOpenAdIds[placementKey] ?: run { loading[backoffKey] = false; return }

        AppOpenAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<AppOpenAd> {
                override fun onAdLoaded(ad: AppOpenAd) {
                    queue.offer(Holder(ad))
                    noteSuccess(backoffKey)
                    loading[backoffKey] = false
                    if (queue.size < target) replenishAppOpen(context, placementKey)
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    loading[backoffKey] = false
                    noteFailure(backoffKey)
                    Log.w(TAG, "Preload app-open failed $placementKey: ${adError.message}")
                }
            },
        )
    }

    @JvmStatic
    fun pollAppOpen(context: Context, placementKey: String): AppOpenAd? {
        val queue = appOpenQueues[placementKey]
        dropExpired(queue, APP_OPEN_TTL_MS)
        val ad = queue?.poll()?.ad
        replenishAppOpen(context, placementKey)
        return ad
    }

    // ---------------- LIFECYCLE ----------------

    @JvmStatic
    fun destroyAll() {
        interstitialQueues.clear()
        rewardQueues.clear()
        appOpenQueues.clear()
        loading.clear()
        blockedUntilMs.clear()
        retryAttempts.clear()
    }
}
