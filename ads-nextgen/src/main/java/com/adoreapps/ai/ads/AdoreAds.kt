package com.adoreapps.ai.ads

import android.app.Application
import android.util.Log
import com.adoreapps.ai.ads.event.AdAnalytics
import com.adoreapps.ai.ads.model.RemoteAdUnit
import com.adoreapps.ai.ads.billing.PurchaseManager
import com.adoreapps.ai.ads.consent.ConsentManager
import com.adoreapps.ai.ads.core.MediationInitializer
import com.adoreapps.ai.ads.core.MobileAdsInitializer
import com.adoreapps.ai.ads.event.AdjustEvents
import com.adoreapps.ai.ads.event.FirebaseAdAnalyticsSink
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents
import com.adoreapps.ai.ads.manager.AdPreloadManager
import com.adoreapps.ai.ads.core.AppOpenAdManager
import com.adoreapps.ai.ads.manager.BannerAdManager
import com.adoreapps.ai.ads.manager.InterstitialAdManager
import com.adoreapps.ai.ads.manager.NativeAdManager
import com.adoreapps.ai.ads.manager.RewardAdManager
import com.adoreapps.ai.ads.settings.AdSettingsStore
import com.adoreapps.ai.ads.utils.RemoteConfigManager
import com.adoreapps.ai.ads.settings.BannerSize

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
 *     .setRemoteConfigEnabled(true)
 *     .build());
 *
 * AdoreAds.getInstance().interstitialAds()
 *     .loadAndShowByPlacement(activity, "INTER_HOME", new AdFinished() { ... });
 * </pre>
 *
 * Same facade as the legacy {@code :ads} module — switching is mostly a
 * gradle dependency swap. Cross-cutting services (Firebase analytics, Adjust,
 * UMP consent, Play Billing, Firebase Remote Config) are wired automatically
 * at {@link #init}.
 */
class AdoreAds private constructor() {

    private var application: Application? = null
    private var config: AdoreAdsConfig? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    var adsEnabled: Boolean = true
        private set

    fun isInitialized(): Boolean = initialized
    fun getApplication(): Application? = application
    fun getConfig(): AdoreAdsConfig? = config

    fun interstitialAds(): InterstitialAdManager = InterstitialAdManager
    fun bannerAds(): BannerAdManager = BannerAdManager
    fun nativeAds(): NativeAdManager = NativeAdManager
    fun rewardAds(): RewardAdManager = RewardAdManager
    fun appOpenAds(): AppOpenAdManager = AppOpenAdManager

    /** Global house-ad fallback pool (default native/interstitial/reward). */
    fun defaultPool(): com.adoreapps.ai.ads.manager.DefaultAdPool = com.adoreapps.ai.ads.manager.DefaultAdPool

    /** Mediation init / consent helper for Vungle, MBridge, Unity, Meta. */
    fun mediation(): MediationInitializer = MediationInitializer

    /** UMP consent gathering / privacy options. */
    fun consent(): ConsentManager? = application?.let { ConsentManager.getInstance(it) }

    /** Play Billing purchase manager (premium / remove-ads). */
    fun purchases(): PurchaseManager = PurchaseManager.getInstance()

    /** Firebase Remote Config accessor for app-specific keys. */
    fun remoteConfig(): RemoteConfigManager = RemoteConfigManager.getInstance()

    /**
     * Warm the global house-ad fallback pool (default native/interstitial/reward
     * ad units). Call once from a foreground Activity (e.g. splash). The pool is
     * consulted automatically when a placement's own waterfall is exhausted.
     */
    fun initDefaultAdPool(activity: android.app.Activity) {
        com.adoreapps.ai.ads.manager.DefaultAdPool.init(activity)
    }

    /**
     * Update configuration dynamically (e.g. after a remote fetch the app
     * performed itself). Re-populates all managers with the new placements.
     */
    fun updateConfig(newConfig: AdoreAdsConfig) {
        this.config = newConfig
        this.adsEnabled = newConfig.isAdsEnabled
        InterstitialAdManager.populateFromConfig(newConfig)
        InterstitialAdManager.cooldownSeconds = newConfig.interstitialCooldownSeconds
        BannerAdManager.populateFromConfig(newConfig)
        NativeAdManager.populateFromConfig(newConfig)
        NativeAdManager.setAutoRefreshEnabled(newConfig.isNativeAutoRefreshEnabled)
        RewardAdManager.populateFromConfig(newConfig)
        if (newConfig.appOpenAdIds.isNotEmpty()) {
            AppOpenAdManager.setAdIds(newConfig.appOpenAdIds)
        }
        Log.i(TAG, "Config updated dynamically")
    }

    /**
     * Re-fetch Firebase Remote Config and re-apply ad-related keys to all
     * managers (toggles, cooldown, per-placement overrides incl. custom keys).
     */
    fun fetchRemoteConfig(onReady: Runnable? = null) {
        val cfg = config ?: return
        val rcm = RemoteConfigManager.getInstance()
        if (cfg.remoteConfigDefaultsResId != 0) {
            rcm.setDefaultsResourceId(cfg.remoteConfigDefaultsResId)
        }
        rcm.init(Runnable {
            applyRemoteConfig()
            onReady?.run()
        })
    }

    /**
     * Apply currently-activated Remote Config values to all ad managers.
     * Mirrors the legacy {@code :ads} behaviour.
     */
    fun applyRemoteConfig() {
        val cfg = config ?: return
        val app = application ?: return
        val rcm = RemoteConfigManager.getInstance()

        // --- Global toggles ---
        adsEnabled = rcm.getBoolean("ad_enabled", cfg.isAdsEnabled)

        InterstitialAdManager.cooldownSeconds =
            rcm.getLong("ad_interstitial_cooldown", cfg.interstitialCooldownSeconds)

        val refreshInterval =
            rcm.getLong("ad_native_refresh_interval", cfg.nativeRefreshIntervalSeconds)
        AdSettingsStore.getInstance(app).setLong("native_refresh_interval", refreshInterval)

        NativeAdManager.setAutoRefreshEnabled(
            rcm.getBoolean("ad_native_auto_refresh_enabled", cfg.isNativeAutoRefreshEnabled),
        )

        val bannerSizeStr = rcm.getString("ad_banner_size", "")
        if (bannerSizeStr.isNotEmpty()) {
            runCatching { BannerAdManager.defaultBannerSize = BannerSize.fromString(bannerSizeStr) }
        }

        // App open toggle + ad unit override
        if (AppOpenAdManager.isInitialized()) {
            if (rcm.getBoolean("ad_app_open_enabled", true)) {
                AppOpenAdManager.enableAppResume()
            } else {
                AppOpenAdManager.disableAppResume()
            }
            val appOpenJson = rcm.getJson("ad_app_open_ads")
            if (!appOpenJson.isNullOrBlank()) {
                val remoteIds = RemoteAdUnit.toSortedAdIds(appOpenJson)
                if (remoteIds.isNotEmpty()) AppOpenAdManager.setAdIds(remoteIds)
            }
        }

        // --- Per-placement overrides ---
        applyPlacementOverrides("native", cfg.nativePlacements)
        applyPlacementOverrides("inter", cfg.interstitialPlacements)
        applyPlacementOverrides("reward", cfg.rewardPlacements)
        applyPlacementOverrides("banner", cfg.bannerPlacements)

        // Re-push updated placements to managers
        NativeAdManager.populateFromConfig(cfg)
        BannerAdManager.populateFromConfig(cfg)
        InterstitialAdManager.populateFromConfig(cfg)
        RewardAdManager.populateFromConfig(cfg)

        Log.i(TAG, "Remote config applied | adsEnabled=$adsEnabled | cooldown=${InterstitialAdManager.cooldownSeconds}s")
    }

    /**
     * Apply per-placement Remote Config overrides. Honours explicit custom
     * keys ({@code remoteEnabledKey} / {@code remoteAdUnitsKey}) when set,
     * otherwise falls back to the auto-derived
     * {@code ad_{type}_{position}_enabled} / {@code _ads} pattern.
     */
    private fun applyPlacementOverrides(type: String, placements: Map<String, PlacementConfig>?) {
        if (placements == null) return
        val rcm = RemoteConfigManager.getInstance()
        for ((key, pc) in placements) {
            val position = toShortPosition(key)

            val enabledKey =
                if (pc.hasRemoteEnabledKey()) pc.remoteEnabledKey else "ad_${type}_${position}_enabled"
            pc.isEnabled = rcm.getBoolean(enabledKey, pc.isEnabled)

            val adsKey =
                if (pc.hasRemoteAdUnitsKey()) pc.remoteAdUnitsKey else "ad_${type}_${position}_ads"
            val raw = rcm.getString(adsKey, "")
            if (!raw.isNullOrBlank()) {
                val remoteIds = parseAdIdsValue(raw)
                if (remoteIds.isNotEmpty()) pc.setAdUnitIds(remoteIds)
            }
        }
    }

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

        /**
         * Parse a Remote Config value into ad unit IDs. Supports both the JSON
         * array of {@code RemoteAdUnit} objects and a plain comma/whitespace
         * separated list (single ID is the common legacy case).
         */
        @JvmStatic
        fun parseAdIdsValue(raw: String): List<String> {
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) {
                return RemoteAdUnit.toSortedAdIds(trimmed)
            }
            return trimmed.split(Regex("[,\\s]+"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        }

        /** "NATIVE_HOME" → "home", "INTER_SAVE" → "save", passthrough otherwise. */
        @JvmStatic
        fun toShortPosition(placementKey: String?): String {
            if (placementKey == null) return ""
            val lower = placementKey.lowercase()
            for (prefix in arrayOf("native_", "inter_", "reward_", "banner_")) {
                if (lower.startsWith(prefix)) return lower.substring(prefix.length)
            }
            return lower
        }

        @JvmStatic
        fun init(application: Application, config: AdoreAdsConfig) {
            val ads = getInstance()
            ads.application = application
            ads.config = config
            ads.adsEnabled = config.isAdsEnabled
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

            // --- Analytics: Firebase + Adjust ---
            FirebaseAnalyticsEvents.getInstance().init(application)
            FirebaseAnalyticsEvents.getInstance().setFacebookEnabled(config.isFacebookEnabled)
            AdAnalytics.setSink(FirebaseAdAnalyticsSink())
            if (!config.adjustToken.isNullOrEmpty()) {
                AdjustEvents.getInstance().setTokens(
                    config.adjustEventAdImpression,
                    config.adjustEventPurchase,
                )
            }

            // --- Consent (UMP) test device, app drives gathering ---
            if (!config.consentTestDeviceHashedId.isNullOrEmpty()) {
                ConsentManager.getInstance(application)
                    .setTestDeviceHashedId(config.consentTestDeviceHashedId)
            }

            // --- Billing ---
            if (config.purchaseProducts.isNotEmpty()) {
                PurchaseManager.getInstance().init(application, config.purchaseProducts)
            }

            MobileAdsInitializer.initialize(application, config.applicationId) {
                Log.i(TAG, "Next-Gen SDK ready")
            }

            InterstitialAdManager.populateFromConfig(config)
            InterstitialAdManager.attachContext(application)
            InterstitialAdManager.cooldownSeconds = config.interstitialCooldownSeconds
            BannerAdManager.populateFromConfig(config)
            NativeAdManager.populateFromConfig(config)
            NativeAdManager.setAutoRefreshEnabled(config.isNativeAutoRefreshEnabled)
            RewardAdManager.populateFromConfig(config)

            if (config.appOpenAdIds.isNotEmpty()) {
                AppOpenAdManager.init(application, config.appOpenAdIds)
            }

            // --- Preloading ---
            if (config.isPreloadingEnabled) {
                startPreloading(application, config)
            }

            // --- Remote config auto-fetch ---
            if (config.isRemoteConfigEnabled) {
                ads.fetchRemoteConfig(null)
            }
        }

        /** Warm the preload pool for every enabled interstitial + reward placement. */
        @JvmStatic
        private fun startPreloading(application: Application, config: AdoreAdsConfig) {
            val buffer = config.preloadBufferSize
            for ((key, pc) in config.interstitialPlacements) {
                if (pc.isEnabled && pc.adUnitIds.isNotEmpty()) {
                    AdPreloadManager.startInterstitial(application, key, pc.adUnitIds[0], buffer)
                }
            }
            for ((key, pc) in config.rewardPlacements) {
                if (pc.isEnabled && pc.adUnitIds.isNotEmpty()) {
                    AdPreloadManager.startReward(application, key, pc.adUnitIds[0], buffer)
                }
            }
            Log.i(TAG, "Ad preloading started (buffer=$buffer)")
        }
    }
}
