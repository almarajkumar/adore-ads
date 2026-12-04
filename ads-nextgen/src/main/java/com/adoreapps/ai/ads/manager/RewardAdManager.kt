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
import com.google.android.libraries.ads.mobile.sdk.common.AdValue
import com.google.android.libraries.ads.mobile.sdk.common.FullScreenContentError
import com.google.android.libraries.ads.mobile.sdk.common.LoadAdError
import com.google.android.libraries.ads.mobile.sdk.rewarded.OnUserEarnedRewardListener
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardItem
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAd
import com.google.android.libraries.ads.mobile.sdk.rewarded.RewardedAdEventCallback
import com.google.android.libraries.ads.mobile.sdk.rewarded.ServerSideVerificationOptions
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Rewarded ad manager (Next-Gen, AdMob-only).
 *
 * On-demand model, identical in shape to [InterstitialAdManager] (no continuous preloading):
 *   1. Gates — premium / consent / activity / placement.
 *   2. **Salvage-first** — reuse a rewarded ad loaded earlier but never shown (a late fill past
 *      the budget, or a host activity gone at show time). Cross-placement, capped, TTL'd.
 *   3. **Overall budget** — one deadline ([rewardTimeoutMs], default 60s) for the whole
 *      waterfall; the first fill within it is shown. A fill that lands *after* the deadline is
 *      salvaged for the next request, not discarded.
 *   4. **Give up** — on budget expiry or an exhausted waterfall, surface a load failure. The app
 *      (AdsReward wrapper) shows an "Ad not available" toast on that signal. No default-pool
 *      fallback and no preload for rewarded.
 */
object RewardAdManager {

    @JvmStatic
    fun getInstance(): RewardAdManager = this

    private const val TAG = "AdoreAds-NG-Reward"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val placements: MutableMap<String, PlacementConfig> = mutableMapOf()

    @Volatile private var useTestAdIds: Boolean = false

    /**
     * Overall budget (ms) for one rewarded request to produce a shown ad. Mirrors the
     * interstitial budget. Default 60s; RC-tunable via the generated `setRewardTimeoutMs(...)`.
     */
    @Volatile var rewardTimeoutMs: Long = AdConstants.DEFAULT_REWARD_TIMEOUT_MS

    @JvmStatic
    fun populateFromConfig(config: AdoreAdsConfig) {
        placements.clear()
        placements.putAll(config.rewardPlacements)
        useTestAdIds = config.isUseTestAdIds
        Log.i(TAG, "Populated ${placements.size} reward placement(s) | budget=${rewardTimeoutMs}ms | testIds=$useTestAdIds")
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
     * Deprecated no-op — rewarded ads are on-demand only and are never preloaded. Kept for
     * source compatibility with callers of the legacy signature.
     */
    @JvmStatic
    @Deprecated("Rewarded ads are on-demand only; preloading is not used.")
    fun preloadRewardAd(activity: Activity, enabledHigh: Boolean, enabledLow: Boolean, placementKey: String) {
        Log.d(TAG, "preloadRewardAd is a no-op — rewarded ads load on demand")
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
    ) = startRequest(activity, placementKey, adFinished, null, null, null)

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
    ) = startRequest(activity, placementKey, null, callback, null, null)

    /**
     * Server-Side Verification (SSV) variant. [ssvUserId] and [ssvCustomData] are attached to the
     * rewarded ad before it is shown, so AdMob includes them in its SSV callback to the backend
     * (the server credits the user; the client must NOT credit locally). Pass the logged-in user's
     * id as [ssvUserId] and any extra attribution (e.g. appId) as [ssvCustomData]. A null/blank
     * [ssvUserId] behaves exactly like the non-SSV overload.
     */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        ssvUserId: String?,
        ssvCustomData: String?,
        adFinished: AdFinished,
    ) = startRequest(activity, placementKey, adFinished, null, ssvUserId, ssvCustomData)

    /** [AdCallback] + SSV variant. See the [AdFinished] SSV overload above. */
    @JvmStatic
    fun loadAndShowByPlacement(
        activity: Activity,
        placementKey: String,
        ssvUserId: String?,
        ssvCustomData: String?,
        callback: AdCallback,
    ) = startRequest(activity, placementKey, null, callback, ssvUserId, ssvCustomData)

    /**
     * Unified request path for both callback surfaces. Exactly one of [adFinished] / [callback]
     * is non-null. "Grant without an ad" (premium/consent) → [grantWithoutAd]; a genuine
     * load/show failure → [failReward] (which the app maps to the "Ad not available" toast).
     */
    private fun startRequest(
        activity: Activity,
        placementKey: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
        ssvUserId: String?,
        ssvCustomData: String?,
    ) {
        // Premium gate — paid users "succeed" without an ad (reward still granted upstream).
        if (PurchaseManager.getInstance().isPurchased) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "premium")
            grantWithoutAd(adFinished, callback)
            return
        }
        // Consent gate — no UMP consent means no ad request.
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "no_consent")
            grantWithoutAd(adFinished, callback)
            return
        }
        @Suppress("SENSELESS_COMPARISON")
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            Log.w(TAG, "Activity not in valid state — skipping reward for '$placementKey'")
            failReward(adFinished, callback, "Activity not in valid state")
            return
        }
        val placement = placements[placementKey]
        if (placement == null || !placement.isEnabled || placement.adUnitIds.isEmpty()) {
            Log.w(TAG, "Placement '$placementKey' missing/disabled/empty")
            FirebaseAnalyticsEvents.getInstance()
                .logShowBlocked(activity, placementKey, AdType.REWARDED, "no_placement")
            failReward(adFinished, callback, "Placement '$placementKey' not loadable")
            return
        }

        val ctx = activity.applicationContext

        // 1) Salvage-first — reuse a loaded-but-unshown reward ad from an earlier request.
        SalvageCache.poll()?.let { salvaged ->
            Log.d("AdsDebug", "[reward] $placementKey salvage HIT")
            FirebaseAnalyticsEvents.getInstance().logCacheHit(ctx, placementKey, "salvage", AdType.REWARDED)
            mainHandler.post { showOnMain(activity, salvaged, placementKey, "salvage", adFinished, callback, ssvUserId, ssvCustomData) }
            return
        }

        // 2) On-demand waterfall inside one overall budget window.
        val ids = if (useTestAdIds) {
            listOf(AdConstants.TEST_REWARD_AD_ID)
        } else {
            placement.adUnitIds.distinct()
        }
        val budgetMs = rewardTimeoutMs
        val deadlineAt = System.currentTimeMillis() + budgetMs
        val done = AtomicBoolean(false)
        val giveUp = Runnable {
            if (done.compareAndSet(false, true)) {
                Log.d("AdsDebug", "[reward] $placementKey budget elapsed (${budgetMs}ms) — giving up")
                onGiveUp(placementKey, adFinished, callback)
            }
        }
        mainHandler.postDelayed(giveUp, budgetMs)
        loadWaterfall(activity, ids, 0, placementKey, deadlineAt, done, giveUp, adFinished, callback, ssvUserId, ssvCustomData)
    }

    private fun loadWaterfall(
        activity: Activity,
        ids: List<String>,
        index: Int,
        placementKey: String,
        deadlineAt: Long,
        done: AtomicBoolean,
        giveUp: Runnable,
        adFinished: AdFinished?,
        callback: AdCallback?,
        ssvUserId: String?,
        ssvCustomData: String?,
    ) {
        if (done.get()) return
        val ctx = activity.applicationContext
        if (index >= ids.size) {
            // Waterfall exhausted before the budget elapsed — give up now.
            if (done.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(giveUp)
                Log.w(TAG, "Reward waterfall exhausted for '$placementKey'")
                onGiveUp(placementKey, adFinished, callback)
            }
            return
        }
        if (System.currentTimeMillis() >= deadlineAt) {
            // Out of time — the scheduled giveUp will fire; don't start another load.
            return
        }
        val adUnitId = ids[index]
        AdAnalytics.sink().onAdRequest(ctx, AdType.REWARDED, adUnitId)
        FirebaseAnalyticsEvents.getInstance().logRequest(ctx, placementKey, adUnitId, AdType.REWARDED)
        Log.d(TAG, "Loading reward $adUnitId (${index + 1}/${ids.size}) for '$placementKey'")
        val loadStart = System.currentTimeMillis()

        MobileAdsInitializer.runWhenReady {
        RewardedAd.load(
            AdRequest.Builder(adUnitId).build(),
            object : AdLoadCallback<RewardedAd> {
                override fun onAdLoaded(ad: RewardedAd) {
                    // Budget already elapsed (or another attempt won) — salvage, don't show.
                    if (done.get() || !done.compareAndSet(false, true)) {
                        Log.d("AdsDebug", "[reward] $placementKey late fill on $adUnitId — salvaged")
                        SalvageCache.offer(ad)
                        return
                    }
                    mainHandler.removeCallbacks(giveUp)
                    AdAnalytics.sink().onAdLoaded(ctx, AdType.REWARDED, adUnitId)
                    FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                        ctx, placementKey, adUnitId, AdType.REWARDED,
                        System.currentTimeMillis() - loadStart,
                    )
                    mainHandler.post {
                        callback?.onAdLoaded()
                        showOnMain(activity, ad, placementKey, adUnitId, adFinished, callback, ssvUserId, ssvCustomData)
                    }
                }

                override fun onAdFailedToLoad(adError: LoadAdError) {
                    if (done.get()) return
                    Log.w(TAG, "Reward load failed for $adUnitId: ${adError.message}")
                    FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                        ctx, placementKey, adUnitId, AdType.REWARDED,
                        -1, "${adError.code.name}: ${adError.message ?: "load failed"}",
                        System.currentTimeMillis() - loadStart,
                    )
                    // Try the next priority within the same budget window.
                    loadWaterfall(activity, ids, index + 1, placementKey, deadlineAt, done, giveUp, adFinished, callback, ssvUserId, ssvCustomData)
                }
            },
        )
        }
    }

    /** Give-up path: no ad within budget / waterfall exhausted → surface a load failure. */
    private fun onGiveUp(placementKey: String, adFinished: AdFinished?, callback: AdCallback?) {
        Log.d("AdsDebug", "[reward] $placementKey give-up — no ad available")
        mainHandler.post { failReward(adFinished, callback, "No reward fill within budget") }
    }

    private fun showOnMain(
        activity: Activity,
        ad: RewardedAd,
        placementKey: String,
        adUnitId: String,
        adFinished: AdFinished?,
        callback: AdCallback?,
        ssvUserId: String?,
        ssvCustomData: String?,
    ) {
        val ctx = activity.applicationContext

        if (activity.isFinishing || activity.isDestroyed) {
            // Host gone before we could show — the ad is still fresh, keep it for reuse.
            Log.w(TAG, "Activity not in valid state — salvaging reward for reuse")
            SalvageCache.offer(ad)
            mainHandler.post {
                adFinished?.onAdFailed()
                callback?.onAdClosed()
                callback?.onNextScreen()
            }
            return
        }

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
                com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markClosed(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_REWARDED)
                mainHandler.post {
                    callback?.onAdDismissedFullScreenContent()
                    callback?.onAdClosed()
                    callback?.onNextScreen()
                    if (rewardEarned) adFinished?.onAdFinished() else adFinished?.onAdFailed()
                }
            }

            override fun onAdFailedToShowFullScreenContent(error: FullScreenContentError) {
                // show() was called — the ad is spent and cannot be reshown, so do NOT salvage.
                com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.cancelShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_REWARDED)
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

            override fun onAdPaid(adValue: AdValue) {
                // Impression-level ad revenue → sink (paid_ad_impression, no value: the automatic ad_impression carries the revenue).
                AdAnalytics.sink().onAdPaid(
                    ctx,
                    AdImpressionEvent.Builder()
                        .setAdType(AdType.REWARDED)
                        .setAdUnitId(adUnitId)
                        .setValueMicros(adValue.valueMicros)
                        .setCurrencyCode(adValue.currencyCode)
                        .setPrecision(adValue.precisionType.name)
                        .build(),
                )
                FirebaseAnalyticsEvents.getInstance().logPaid(
                    ctx, placementKey, adUnitId, AdType.REWARDED,
                    adValue.valueMicros, adValue.currencyCode, adValue.precisionType.name, null,
                )
            }
        }

        // Server-Side Verification: attach the user id (+ optional custom data) so AdMob posts
        // them to the backend's SSV endpoint, which credits the reward. Must be set before show().
        if (!ssvUserId.isNullOrEmpty()) {
            try {
                ad.setServerSideVerificationOptions(
                    ServerSideVerificationOptions(ssvUserId, ssvCustomData ?: "")
                )
                Log.d(TAG, "SSV set for '$placementKey' (userId len=${ssvUserId.length})")
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to set SSV options for '$placementKey'", t)
            }
        }

        // Recorded so no other system's ad stacks on it (rewarded ads are user-chosen: never skipped).
        com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.markShowing(com.adoreapps.ai.ads.coordination.FullScreenAdCoordinator.SOURCE_ADORE_REWARDED)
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

    /** Terminal: no ad shown, but grant upstream (premium/consent) — NOT a failure, no toast. */
    private fun grantWithoutAd(adFinished: AdFinished?, callback: AdCallback?) {
        mainHandler.post {
            adFinished?.onAdFinished()
            callback?.onNextScreen()
        }
    }

    /** Terminal: genuine load/show failure — surfaced so the app shows "Ad not available". */
    private fun failReward(adFinished: AdFinished?, callback: AdCallback?, reason: String) {
        adFinished?.onAdFailed()
        callback?.onAdFailedToLoad(ApAdError.unknown(reason))
        callback?.onNextScreen()
    }

    /**
     * Cross-placement pool of rewarded ads that were loaded but never shown — a late fill that
     * arrived after the budget elapsed, or an ad whose host activity was gone at show time. The
     * next reward request consumes from here first (salvage-first). Capped small with a TTL.
     */
    private object SalvageCache {
        private const val MAX = 2
        private val deque = ConcurrentLinkedDeque<Pair<RewardedAd, Long>>()

        fun offer(ad: RewardedAd) {
            dropExpired()
            while (deque.size >= MAX) deque.pollFirst()   // drop oldest to make room
            deque.offerLast(ad to System.currentTimeMillis())
            Log.d("AdsDebug", "[reward-salvage] offer -> size=${deque.size}")
        }

        fun poll(): RewardedAd? {
            dropExpired()
            val entry = deque.pollFirst()
            Log.d("AdsDebug", "[reward-salvage] poll -> ${if (entry != null) "HIT" else "MISS"} | remaining=${deque.size}")
            return entry?.first
        }

        private fun dropExpired() {
            val now = System.currentTimeMillis()
            val it = deque.iterator()
            while (it.hasNext()) {
                if (now - it.next().second > AdConstants.AD_EXPIRY_MS) it.remove()
            }
        }
    }
}
