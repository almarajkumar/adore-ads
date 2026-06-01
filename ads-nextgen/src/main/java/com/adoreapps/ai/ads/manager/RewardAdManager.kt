package com.adoreapps.ai.ads.manager

import com.adoreapps.ai.ads.core.MobileAdsInitializer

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
import com.adoreapps.ai.ads.billing.PurchaseManager
import com.adoreapps.ai.ads.consent.ConsentManager
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents
import com.adoreapps.ai.ads.wrapper.ApAdError
import com.adoreapps.ai.ads.wrapper.ApRewardItem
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

    @JvmStatic
    fun getInstance(): RewardAdManager = this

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

    /**
     * Register or replace a placement at runtime. Mirrors into the source
     * [AdoreAdsConfig.rewardPlacements] map so subsequent [populateFromConfig]
     * calls don't silently revert the override.
     */
    @JvmStatic
    fun addPlacement(key: String, config: PlacementConfig) {
        placements[key] = config
        try {
            val src = com.adoreapps.ai.ads.AdoreAds.getInstance().getConfig()?.rewardPlacements
            if (src is MutableMap<*, *>) {
                @Suppress("UNCHECKED_CAST")
                (src as MutableMap<String, PlacementConfig>)[key] = config
            }
        } catch (t: Throwable) {
            Log.w(TAG, "addPlacement source-config mirror failed for $key", t)
        }
    }

    @JvmStatic
    fun removePlacement(key: String) {
        placements.remove(key)
    }

    @JvmStatic
    fun hasPlacement(key: String): Boolean = placements.containsKey(key)

    @JvmStatic
    fun getPlacementConfig(key: String): PlacementConfig? = placements[key]

    /**
     * Warm the preload pool for a reward placement (legacy-compatible entry
     * point). [enabledHigh]/[enabledLow] pick which floor ad unit to preload
     * (high = first id, low = second id when present); pass `false`/`false`
     * to skip. Mirrors the legacy `preloadRewardAd(...)` signature.
     */
    @JvmStatic
    fun preloadRewardAd(activity: Activity, enabledHigh: Boolean, enabledLow: Boolean, placementKey: String) {
        if (!enabledHigh && !enabledLow) return
        if (PurchaseManager.getInstance().isPurchased) return
        if (!ConsentManager.getInstance(activity).canRequestAds()) return
        val placement = placements[placementKey] ?: return
        if (!placement.isEnabled || placement.adUnitIds.isEmpty()) return
        val ids = if (useTestAdIds) listOf(AdConstants.TEST_REWARD_AD_ID) else placement.adUnitIds.distinct()
        val adUnitId = when {
            useTestAdIds -> ids.first()
            enabledHigh -> ids.first()
            else -> ids.getOrNull(1) ?: ids.first()
        }
        AdPreloadManager.startReward(activity.applicationContext, placementKey, adUnitId, 1)
    }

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
        // Premium gate — paid users "succeed" without an ad (reward still granted).
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "premium")
            mainHandler.post { adFinished.onAdFinished() }
            return
        }
        // Consent gate — no UMP consent means no ad request.
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "no_consent")
            mainHandler.post { adFinished.onAdFinished() }
            return
        }
        @Suppress("SENSELESS_COMPARISON")
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            Log.w(TAG, "Activity not in valid state — skipping reward for '$placementKey'")
            mainHandler.post { adFinished.onAdFailed() }
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Placement '$placementKey' missing/disabled/empty")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "no_placement")
            mainHandler.post { adFinished.onAdFailed() }
            return
        }
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_REWARD_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        val ctx = activity.applicationContext
        AdPreloadManager.pollReward(ctx, placementKey)?.let { preloaded ->
            FirebaseAnalyticsEvents.getInstance()
                .logCacheHit(ctx, placementKey, ids.firstOrNull() ?: "", AdType.REWARDED)
            mainHandler.post {
                showOnMain(activity, preloaded, placementKey, ids.firstOrNull() ?: "", adFinished, null)
            }
            return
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
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "premium")
            mainHandler.post { callback.onNextScreen() }
            return
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "no_consent")
            mainHandler.post { callback.onNextScreen() }
            return
        }
        @Suppress("SENSELESS_COMPARISON")
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            Log.w(TAG, "Activity not in valid state — skipping reward for '$placementKey'")
            mainHandler.post {
                callback.onAdFailedToLoad(ApAdError.unknown("Activity not in valid state"))
                callback.onNextScreen()
            }
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "no_placement")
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
        val ctx = activity.applicationContext
        AdPreloadManager.pollReward(ctx, placementKey)?.let { preloaded ->
            FirebaseAnalyticsEvents.getInstance()
                .logCacheHit(ctx, placementKey, ids.firstOrNull() ?: "", AdType.REWARDED)
            mainHandler.post {
                showOnMain(activity, preloaded, placementKey, ids.firstOrNull() ?: "", null, callback)
            }
            return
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
            val pooled = DefaultAdPool.consumeDefaultRewardAd(activity)
            if (pooled != null) {
                FirebaseAnalyticsEvents.getInstance()
                    .logFallbackUsed(activity.applicationContext, placementKey, "", AdType.REWARDED, "default_pool")
                mainHandler.post { showOnMain(activity, pooled, placementKey, "", adFinished, callback) }
                return
            }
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
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.REWARDED)
        Log.d(TAG, "Loading reward $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")
        val loadStart = System.currentTimeMillis()

        MobileAdsInitializer.runWhenReady {
        RewardedAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<RewardedAd> {
                override fun onAdLoaded(ad: RewardedAd) {
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.REWARDED, adUnitId)
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                        ctx, placementKey, adUnitId, AdType.REWARDED,
                        System.currentTimeMillis() - loadStart,
                    )
                    mainHandler.post {
                        callback?.onAdLoaded()
                        showOnMain(activity, ad, placementKey, adUnitId, adFinished, callback)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    Log.w(TAG, "Reward load failed for $adUnitId: ${adError.message}")
                    FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                        ctx, placementKey, adUnitId, AdType.REWARDED,
                        -1, "${adError.code.name}: ${adError.message ?: "load failed"}",
                        System.currentTimeMillis() - loadStart,
                    )
                    loadWaterfall(activity, ids, index + 1, placementKey, adFinished, callback)
                }
            },
        )
        }
    }

    private fun showOnMain(
        activity: Activity,
        ad: RewardedAd,
        placementKey: String,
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
                FirebaseAnalyticsEvents.getInstance().logShow(ctx, placementKey, adUnitId, AdType.REWARDED)
                mainHandler.post { callback?.onAdShowedFullScreenContent() }
            }

            override fun onAdDismissedFullScreenContent() {
                AdAnalytics.sink().onAdClosed(ctx, AdType.REWARDED, adUnitId)
                FirebaseAnalyticsEvents.getInstance().logDismissed(ctx, placementKey, adUnitId, AdType.REWARDED)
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
                FirebaseAnalyticsEvents.getInstance().logShowFailed(
                    ctx, placementKey, adUnitId, AdType.REWARDED,
                    -1, "${error.code.name}: ${error.message ?: "show failed"}",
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
                FirebaseAnalyticsEvents.getInstance().logImpression(ctx, placementKey, adUnitId, AdType.REWARDED)
                mainHandler.post { callback?.onAdImpression() }
            }

            override fun onAdClicked() {
                AdAnalytics.sink().onAdClicked(ctx, AdType.REWARDED, adUnitId)
                FirebaseAnalyticsEvents.getInstance().logClick(ctx, placementKey, adUnitId, AdType.REWARDED)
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
                    FirebaseAnalyticsEvents.getInstance().logRewardEarned(
                        ctx, placementKey, adUnitId,
                        rewardItem.type ?: "", rewardItem.amount,
                    )
                    mainHandler.post { callback?.onUserEarnedReward(ApRewardItem(rewardItem)) }
                }
            },
        )
    }
}
