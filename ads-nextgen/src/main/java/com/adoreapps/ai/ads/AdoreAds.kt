package com.adoreapps.ai.ads

import android.app.Application
import android.util.Log
import com.adoreapps.ai.ads.nextgen.core.MediationInitializer
import com.adoreapps.ai.ads.nextgen.core.MobileAdsInitializer
import com.adoreapps.ai.ads.nextgen.manager.AppOpenAdManager
import com.adoreapps.ai.ads.nextgen.manager.BannerAdManager
import com.adoreapps.ai.ads.nextgen.manager.InterstitialAdManager
import com.adoreapps.ai.ads.nextgen.manager.NativeAdManager
import com.adoreapps.ai.ads.nextgen.manager.RewardAdManager

/**
 * Main entry point for the Adore Ads Next-Gen library.
 *
 * <h3>Quick Start (Java):</h3>
 * <pre>
 * AdoreAds.init(this, new AdoreAdsConfig.Builder(this)
 *     .setApplicationId("ca-app-pub-XXXXXXXXXXXXXXXX~YYYYYYYYYY")
 *     .setAdsEnabled(true)
 *     .setUseTestAdIds(BuildConfig.DEBUG)
 *     .addInterstitialPlacement("INTER_HOME", new PlacementConfig(
 *         java.util.Arrays.asList("ca-app-pub-.../high"), true))
 *     .addBannerPlacement("BANNER_HOME", ...)
 *     .addNativePlacement("NATIVE_HOME", ...)
 *     .addRewardPlacement("REWARD_BONUS", ...)
 *     .setAppOpenAdIds(java.util.Arrays.asList("ca-app-pub-.../app_open"))
 *     .build());
 *
 * AdoreAds.getInstance().interstitialAds()
 *     .loadAndShowByPlacement(activity, "INTER_HOME", new AdFinished() { ... });
 * </pre>
 *
 * Same facade as the legacy {@code :ads} module — switching is mostly a
 * gradle dependency swap.
 */
class AdoreAds private constructor() {

    private var application: Application? = null
    private var config: AdoreAdsConfig? = null

    @Volatile
    private var initialized: Boolean = false

    fun isInitialized(): Boolean = initialized
    fun getApplication(): Application? = application
    fun getConfig(): AdoreAdsConfig? = config

    fun interstitialAds(): InterstitialAdManager = InterstitialAdManager
    fun bannerAds(): BannerAdManager = BannerAdManager
    fun nativeAds(): NativeAdManager = NativeAdManager
    fun rewardAds(): RewardAdManager = RewardAdManager
    fun appOpenAds(): AppOpenAdManager = AppOpenAdManager

    /** Mediation init / consent helper for Vungle, MBridge, Unity, Meta. */
    fun mediation(): MediationInitializer = MediationInitializer

    companion object {
        private const val TAG = "AdoreAds-NG"

        @Volatile
        private var instance: AdoreAds? = null

        @JvmStatic
        fun getInstance(): AdoreAds {
            return instance ?: synchronized(this) {
                instance ?: AdoreAds().also { instance = it }
            }
        }

        @JvmStatic
        fun init(application: Application, config: AdoreAdsConfig) {
            val ads = getInstance()
            ads.application = application
            ads.config = config
            ads.initialized = true

            val isDebugBuild = (application.applicationInfo.flags
                and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val testIds = config.isUseTestAdIds && isDebugBuild
            if (config.isUseTestAdIds && !isDebugBuild) {
                Log.w(TAG, "setUseTestAdIds(true) ignored — not a debug build")
            }

            Log.i(
                TAG,
                "Initializing Adore Ads Next-Gen | adsEnabled=${config.isAdsEnabled} " +
                    "| testIds=$testIds " +
                    "| interstitial=${config.interstitialPlacements.size}" +
                    " | banner=${config.bannerPlacements.size}" +
                    " | native=${config.nativePlacements.size}" +
                    " | reward=${config.rewardPlacements.size}" +
                    " | appOpen=${config.appOpenAdIds.size}",
            )

            MobileAdsInitializer.initialize(application, config.applicationId) {
                Log.i(TAG, "Next-Gen SDK ready")
            }

            InterstitialAdManager.populateFromConfig(config)
            InterstitialAdManager.attachContext(application)
            BannerAdManager.populateFromConfig(config)
            NativeAdManager.populateFromConfig(config)
            RewardAdManager.populateFromConfig(config)

            if (config.appOpenAdIds.isNotEmpty()) {
                AppOpenAdManager.init(application, config.appOpenAdIds)
            }
        }
    }
}
