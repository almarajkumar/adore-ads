package com.adoreapps.ai.ads.nextgen.manager

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.adoreapps.ai.ads.AdCallback
import com.adoreapps.ai.ads.AdoreAdsConfig
import com.adoreapps.ai.ads.PlacementConfig
import com.adoreapps.ai.ads.event.AdAnalytics
import com.adoreapps.ai.ads.event.AdImpressionEvent
import com.adoreapps.ai.ads.event.AdType
import com.adoreapps.ai.ads.interfaces.AdFinished
import com.adoreapps.ai.ads.nextgen.wrapper.ApAdError
import com.adoreapps.ai.ads.nextgen.wrapper.ApRewardItem
import com.adoreapps.ai.ads.settings.AdConstants
import com.google.android.libraries.ads.mobile.sdk.common.AdLoadCallback
import com.google.android.libraries.ads.mobile.sdk.common.AdRequest
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.rewarded.OnUserEarnedRewardListener
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardItem
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAd
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAdEventCallback

/**
 * Rewarded ad manager (Next-Gen, AdMob-only).
 *
 * Surface mirrors the legacy `RewardAdManager`'s common methods. Preload pool
 * and the legacy module's per-feature toggles (sticker / store / watermark)
 * are not ported — apps should drive those flags from their own state and
 * call `loadAndShowByPlacement(...)` with the right placement key.
 */
object RewardAdManager {

    private const val TAG = "AdoreAds-NG-Reward"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val placements: MutableMap<String, PlacementConfig> = mutableMapOf()

    @Volatile private var useTestAdIds: Boolean = false

    @JvmStatic
    fun populateFromConfig(config: AdoreAdsConfig) {
        placements.clear()
        placements.putAll(config.rewardPlacements)
        useTestAdIds = config.isUseTestAdIds
        Log.i(TAG, "Populated ${placements.size} reward placement(s) | testIds=$useTestAdIds")
    }

    @JvmStatic
    fun addPlacement(key: String, config: PlacementConfig) {
        placements[key] = config
    }

    @JvmStatic
    fun removePlacement(key: String) {
        placements.remove(key)
    }

    @JvmStatic
    fun hasPlacement(key: String): Boolean = placements.containsKey(key)

    /**
     * Load the reward ad for `placementKey`, show it, and notify `adFinished`
     * when the ad closes (with the user having earned the reward) or fails.
     */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        adFinished: AdFinished,
    ) {
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Placement '$placementKey' missing/disabled/empty")
            mainHandler.post { adFinished.onAdFailed() }
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_REWARD_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        loadWaterfall(activity, ids, 0, placementKey, adFinished, null)
    }

    /**
     * Variant taking [AdCallback] for apps that want fine-grained event
     * notifications. The callback also receives [ApRewardItem] when the user
     * earns the reward.
     */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        callback: AdCallback,
    ) {
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("Placement '$placementKey' not loadable"))
                callback.onNextScreen()
            }
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_REWARD_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        loadWaterfall(activity, ids, 0, placementKey, null, callback)
    }

    private fun loadWaterfall(
        activity: Activity,
        ids: List<String>,
        index: Int,
        placementKey: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
    ) {
        if (index >= ids.size) {
            Log.w(TAG, "Reward waterfall exhausted for '$placementKey'")
            mainHandler.post {
                adFinished?.onAdFailed()
                callback?.onAdFailedToLoad(ApAdError.unknown("Waterfall exhausted"))
                callback?.onNextScreen()
            }
            return
        }
        val adUnitId = ids[index]
        val ctx = activity.applicationContext
        AdAnalytics.sink().onAdRequest(ctx, AdType.REWARDED, adUnitId)
        Log.d(TAG, "Loading reward $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")

        RewardedAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<RewardedAd> {
                override fun onAdLoaded(ad: RewardedAd) {
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.REWARDED, adUnitId)
                    mainHandler.post {
                        callback?.onAdLoaded()
                        showOnMain(activity, ad, adUnitId, adFinished, callback)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w(TAG, "Reward load failed for $adUnitId: ${adError.message}")
                    loadWaterfall(activity, ids, index + 1, placementKey, adFinished, callback)
                }
            },
        )
    }

    private fun showOnMain(
        activity: Activity,
        ad: RewardedAd,
        adUnitId: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
    ) {
        val ctx = activity.applicationContext
        var rewardEarned = false

        // Next-gen fires adEventCallback on background coroutines — bounce all
        // user callbacks to main thread (apps typically Toast / update UI here).
        ad.adEventCallback = object : RewardedAdEventCallback {
            override fun onAdShowedFullScreenContent() {
                mainHandler.post { callback?.onAdShowedFullScreenContent() }
            }

            override fun onAdDismissedFullScreenContent() {
                AdAnalytics.sink().onAdClosed(ctx, AdType.REWARDED, adUnitId)
                mainHandler.post {
                    callback?.onAdDismissedFullScreenContent()
                    callback?.onAdClosed()
                    callback?.onNextScreen()
                    if (rewardEarned) adFinished?.onAdFinished() else adFinished?.onAdFailed()
                }
            }

            override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                AdAnalytics.sink().onAdShowFailed(
                    ctx, AdType.REWARDED, adUnitId, error.message ?: "show failed"
                )
                mainHandler.post {
                    callback?.onAdFailedToShowFullScreenContent(ApAdError.from(error))
                    callback?.onAdClosed()
                    callback?.onNextScreen()
                    adFinished?.onAdFailed()
                }
            }

            override fun onAdImpression() {
                AdAnalytics.sink().onAdImpression(
                    ctx,
                    AdImpressionEvent.Builder()
                        .setAdType(AdType.REWARDED)
                        .setAdUnitId(adUnitId)
                        .build(),
                )
                mainHandler.post { callback?.onAdImpression() }
            }

            override fun onAdClicked() {
                AdAnalytics.sink().onAdClicked(ctx, AdType.REWARDED, adUnitId)
                mainHandler.post { callback?.onAdClicked() }
            }
        }

        if (activity.isFinishing || activity.isDestroyed) {
            Log.w(TAG, "Activity not in valid state — skipping reward show")
            adFinished?.onAdFailed()
            callback?.onAdClosed()
            callback?.onNextScreen()
            return
        }

        ad.show(
            activity,
            object : OnUserEarnedRewardListener {
                override fun onUserEarnedReward(rewardItem: RewardItem) {
                    rewardEarned = true
                    mainHandler.post { callback?.onUserEarnedReward(ApRewardItem(rewardItem)) }
                }
            },
        )
    }
}
