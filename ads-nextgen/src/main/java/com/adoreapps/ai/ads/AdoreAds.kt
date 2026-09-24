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
import com.adoreapps.ai.ads.settings.CollapsibleAnchor
import com.adoreapps.ai.ads.utils.RemoteConfigManager
import com.adoreapps.ai.ads.settings.BannerSize
import org.json.JSONException
import org.json.JSONObject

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
    fun pipAds(): com.adoreapps.ai.ads.manager.PipAdManager = com.adoreapps.ai.ads.manager.PipAdManager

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

        // Default pre-show hold for interstitials that opt into the "loading ad" beat. A caller
        // may still pass a per-request value; this only moves the default. Missing key → 0 (off).
        InterstitialAdManager.interstitialPreShowDelayMs =
            rcm.getLong("ad_interstitial_preshow_delay_ms",
                InterstitialAdManager.interstitialPreShowDelayMs).coerceAtLeast(0L)

        val refreshInterval =
            rcm.getLong("ad_native_refresh_interval", cfg.nativeRefreshIntervalSeconds)
        AdSettingsStore.getInstance(app).setLong("native_refresh_interval", refreshInterval)

        // Minimum time a rendered native is guaranteed on screen before auto-refresh may replace
        // it. Only written when the key is present, so the NativeAdManager default stands
        // otherwise — a missing key must not be read as "0 seconds".
        val minDisplay = rcm.getLong("ad_native_min_display_seconds", -1L)
        if (minDisplay >= 0L) {
            AdSettingsStore.getInstance(app).setLong("native_min_display_seconds", minDisplay)
        }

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

        // --- Global interstitial preloader (Remote Config driven) ---
        // Keys:
        //   enable_inter_ad_preloading (bool) — turn the shared Google preloader on/off
        //   ad_preloading_inter_unit  (string) — ad unit ID to use for the preloader
        // Behaviour:
        //   - When enabled AND unit is non-empty: (re)start the global preloader
        //     and flip `preloadEnabled=true` on every interstitial placement
        //     EXCEPT any whose key contains "splash" (case-insensitive). Splash
        //     stays on-demand because it's used once per session.
        //   - Otherwise: destroy the global preloader and set every interstitial
        //     placement's `preloadEnabled=false`.
        // Skip the global-preloader block entirely if RC has nothing for these
        // keys yet (source == STATIC). That avoids destroying an already-running
        // preloader during the initial defaults-only pass, before the real RC
        // values have activated.
        val rcHasInterKeys = rcm.hasKey("enable_inter_ad_preloading") ||
            rcm.hasKey("ad_preloading_inter_unit")
        val interPreloadEnabled = rcm.getBoolean("enable_inter_ad_preloading", false)
        val rcInterPreloadUnit = rcm.getString("ad_preloading_inter_unit", "")
        val interPreloadUnit = if (cfg.isUseTestAdIds && rcInterPreloadUnit.isNotEmpty()) {
            com.adoreapps.ai.ads.settings.AdConstants.TEST_INTERSTITIAL_AD_ID
        } else rcInterPreloadUnit
        if (!rcHasInterKeys) {
            Log.d("AdsDebug", "[RC] global inter preload keys not yet activated — leaving current state untouched")
        } else if (interPreloadEnabled && interPreloadUnit.isNotEmpty()) {
            // startGlobalInterstitial is idempotent: no-op if already running
            // with the same unit; auto-destroys + restarts if unit changed.
            AdPreloadManager.startGlobalInterstitial(app, interPreloadUnit, cfg.preloadBufferSize)
            var optedIn = 0
            var splashSkipped = 0
            for ((key, pc) in cfg.interstitialPlacements) {
                val isSplash = key.lowercase().contains("splash")
                pc.isPreloadEnabled = !isSplash
                if (isSplash) splashSkipped++ else optedIn++
            }
            Log.i("AdsDebug", "[RC] global inter preload ENABLED | unit=$interPreloadUnit | optedIn=$optedIn | splashSkipped=$splashSkipped")
        } else {
            AdPreloadManager.destroyGlobalInterstitial()
            for ((_, pc) in cfg.interstitialPlacements) pc.isPreloadEnabled = false
            Log.i("AdsDebug", "[RC] global inter preload DISABLED (enabled=$interPreloadEnabled, unit='${interPreloadUnit}')")
        }

        // Re-push updated placements to managers
        NativeAdManager.populateFromConfig(cfg)
        BannerAdManager.populateFromConfig(cfg)
        InterstitialAdManager.populateFromConfig(cfg)
        RewardAdManager.populateFromConfig(cfg)

        Log.i(TAG, "Remote config applied | adsEnabled=$adsEnabled | cooldown=${InterstitialAdManager.cooldownSeconds}s")
    }

    /**
     * Apply per-placement Remote Config overrides. Three layered key conventions
     * are checked, in order:
     *
     *  1. Custom narrow keys: {@code remoteEnabledKey} / {@code remoteAdUnitsKey} —
     *     legacy app-side opt-in for separate boolean + ad-list RC keys.
     *  2. Auto-derived narrow keys: {@code ad_{type}_{position}_enabled} /
     *     {@code _ads} (position from {@link #toShortPosition}).
     *  3. Full-JSON RC value at the placement key (or {@code pc.remoteConfigKey}
     *     when explicitly set). The RC value is parsed as a placement JSON
     *     object and every field is mirrored onto the placement —
     *     {@code carousel}, {@code carousel_*}, {@code bypass_cooldown_check},
     *     {@code smart_refresh}, {@code collapsible_anchor},
     *     {@code is_set_aspect_ratio}, {@code media_aspect_ratio},
     *     {@code preload_waterfall}, plus
     *     {@code enabled} and {@code ad_ids}. This is the only path that lets
     *     remote config toggle behaviour fields that the narrow keys cannot express.
     *
     * Steps 1+2 set {@code enabled} / {@code ad_units}; step 3 overrides on top.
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

            // Step 3: full-JSON merge. Mutates the existing PlacementConfig in place,
            // so the override survives any subsequent populateFromConfig() call (both
            // maps reference the same PC object).
            val fullJsonKey = if (pc.hasRemoteConfigKey()) pc.remoteConfigKey else key
            val fullJson = rcm.getString(fullJsonKey, "")
            if (!fullJson.isNullOrBlank() && fullJson.trim().startsWith("{")) {
                mergeFullJsonOnto(pc, fullJson, key)
            }
        }
    }

    /**
     * Mirror a full placement JSON object onto [target] in place. Silently no-op on
     * parse failure (logs a warning); ignores unknown fields so future SDK additions
     * stay backward-compatible.
     */
    private fun mergeFullJsonOnto(target: PlacementConfig, json: String, placementKey: String) {
        val obj: JSONObject = try {
            JSONObject(json)
        } catch (e: JSONException) {
            Log.w(TAG, "Full-JSON RC merge failed for $placementKey: ${e.message}")
            return
        }
        if (obj.has("enabled")) target.isEnabled = obj.optBoolean("enabled", target.isEnabled)
        if (obj.has("ad_ids")) {
            val arr = obj.optJSONArray("ad_ids")
            if (arr != null) {
                val ids = RemoteAdUnit.toSortedAdIds(arr.toString())
                if (ids.isNotEmpty()) target.setAdUnitIds(ids)
            }
        }
        if (obj.has("carousel")) target.setCarousel(obj.optBoolean("carousel", target.isCarousel))
        if (obj.has("carousel_slide_interval_seconds")) {
            target.setCarouselSlideIntervalSeconds(
                obj.optInt("carousel_slide_interval_seconds", target.carouselSlideIntervalSeconds),
            )
        }
        if (obj.has("carousel_circular")) {
            target.setCarouselCircular(obj.optBoolean("carousel_circular", target.isCarouselCircular))
        }
        if (obj.has("carousel_auto_refresh_enabled")) {
            target.setCarouselAutoRefreshEnabled(
                obj.optBoolean("carousel_auto_refresh_enabled", target.isCarouselAutoRefreshEnabled),
            )
        }
        if (obj.has("carousel_refresh_interval_seconds")) {
            target.setCarouselRefreshIntervalSeconds(
                obj.optInt("carousel_refresh_interval_seconds", target.carouselRefreshIntervalSeconds),
            )
        }
        if (obj.has("carousel_progressive")) {
            target.setCarouselProgressive(
                obj.optBoolean("carousel_progressive", target.isCarouselProgressive),
            )
        }
        if (obj.has("carousel_max_ads")) {
            target.setCarouselMaxAds(obj.optInt("carousel_max_ads", target.carouselMaxAds))
        }
        if (obj.has("carousel_preload")) {
            target.setCarouselPreload(obj.optBoolean("carousel_preload", target.isCarouselPreload))
        }
        if (obj.has("bypass_cooldown_check")) {
            target.setBypassCooldownCheck(
                obj.optBoolean("bypass_cooldown_check", target.isBypassCooldownCheck),
            )
        }
        // Native media aspect ratio. Two fields so the constraint can be switched off without
        // losing which ratio the slot wants — flip is_set_aspect_ratio to false to restore
        // unconstrained (maximum-fill) requests while leaving media_aspect_ratio in place.
        if (obj.has("is_set_aspect_ratio")) {
            target.setSetAspectRatio(
                obj.optBoolean("is_set_aspect_ratio", target.isSetAspectRatio),
            )
        }
        if (obj.has("media_aspect_ratio")) {
            target.setMediaAspectRatio(
                obj.optString("media_aspect_ratio", target.mediaAspectRatio),
            )
        }
        // Let a preload walk the whole ad_ids waterfall instead of only the top floor. Remote so a
        // placement that starts no-filling on unit 1 can be switched over without a release.
        if (obj.has("preload_waterfall")) {
            target.setPreloadWaterfall(
                obj.optBoolean("preload_waterfall", target.isPreloadWaterfall),
            )
        }
        if (obj.has("smart_refresh")) {
            target.setSmartRefresh(obj.optBoolean("smart_refresh", target.isSmartRefresh))
        }
        // Per-placement "Sponsored" label override. Same shape as the global RC native_ad_label:
        //   "sponsored_label": { "show": true|false, "label": "Sponsored" }
        // Also accepts a bare boolean: "sponsored_label": true. Absent -> app-wide default stands.
        if (obj.has("sponsored_label")) {
            val slObj = obj.optJSONObject("sponsored_label")
            if (slObj != null) {
                if (slObj.has("show")) target.sponsoredLabelShow = slObj.optBoolean("show", false)
                val t = slObj.optString("label", "")
                if (t.isNotBlank()) target.sponsoredLabelText = t
            } else {
                target.sponsoredLabelShow = obj.optBoolean("sponsored_label", false)
            }
        }
        if (obj.has("collapsible_anchor")) {
            val raw = obj.optString("collapsible_anchor", "")
            if (raw.isNotEmpty()) {
                runCatching {
                    target.setCollapsibleAnchor(CollapsibleAnchor.valueOf(raw.trim().uppercase()))
                }
            }
        }
        Log.d(
            "AdsDebug",
            "[RC] full-JSON merged for $placementKey " +
                "| carousel=${target.isCarousel} enabled=${target.isEnabled} " +
                "units=${target.adUnitIds?.size ?: 0}",
        )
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

        /**
         * Normalize a placement key into the short "position" used in auto-derived
         * Remote Config keys (`ad_<type>_<position>_enabled` / `_ads`).
         *
         * Accepted input shapes (all collapse to the same position):
         *   - `NATIVE_HOME`               → `home`
         *   - `native_home`               → `home`
         *   - `ad_native_home_config`     → `home`   (app's convention)
         *   - `ad_inter_save_config`      → `save`
         *   - `home`                      → `home`   (already short)
         *
         * Without this normalization, app-side keys like `ad_native_home_config` would
         * be concatenated with the `ad_<type>_` prefix again, producing nonsense RC
         * keys like `ad_native_ad_native_home_config_enabled` that never match anything.
         */
        @JvmStatic
        fun toShortPosition(placementKey: String?): String {
            if (placementKey == null) return ""
            var s = placementKey.lowercase()
            // Strip the long-form `ad_<type>_` prefix first (app's convention).
            for (prefix in arrayOf("ad_native_", "ad_inter_", "ad_reward_", "ad_banner_")) {
                if (s.startsWith(prefix)) {
                    s = s.substring(prefix.length)
                    break
                }
            }
            // Then strip the short-form `<type>_` prefix (legacy convention).
            for (prefix in arrayOf("native_", "inter_", "reward_", "banner_")) {
                if (s.startsWith(prefix)) {
                    s = s.substring(prefix.length)
                    break
                }
            }
            // Drop the trailing `_config` suffix that the app's JSON uses.
            val configSuffix = "_config"
            if (s.endsWith(configSuffix) && s.length > configSuffix.length) {
                s = s.substring(0, s.length - configSuffix.length)
            }
            return s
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

            // Picture-in-Picture: register lifecycle callbacks so APPLICATION-scoped ads can be
            // shown/hidden per activity. The app supplies the placement via pipAds().configure().
            com.adoreapps.ai.ads.manager.PipAdManager.init(application)

            // --- Preloading ---
            if (config.isPreloadingEnabled) {
                startPreloading(application, config)
            }

            // --- Remote config auto-fetch ---
            // If the app already fetched + activated Remote Config before calling init()
            // (recommended pattern — guarantees first-install values are present BEFORE
            // placements are read), skip the redundant network fetch and just apply the
            // already-activated values once. Otherwise kick off the fetch ourselves.
            if (config.isRemoteConfigEnabled) {
                if (RemoteConfigManager.getInstance().isRemoteConfigReady) {
                    ads.applyRemoteConfig()
                } else {
                    ads.fetchRemoteConfig(null)
                }
            }
        }

        /**
         * Warm preload caches:
         *  - The **shared global Google InterstitialAdPreloader** (single ad
         *    unit, app-wide) if [AdoreAdsConfig.globalInterstitialPreloadAdId]
         *    is set. Placements with `PlacementConfig.preloadEnabled = true`
         *    consume from this queue (with DefaultAdPool as fallback).
         *  - Per-placement reward preloaders (existing behaviour).
         *  - Per-placement interstitial preloaders ONLY for placements that
         *    are NOT opted into the global preloader, so on-demand placements
         *    can still warm if the app sets them up explicitly. Splash and
         *    other placements with `preloadEnabled=false` default to no warm
         *    here — the app calls `loadAndShowByPlacement` on demand.
         */
        @JvmStatic
        private fun startPreloading(application: Application, config: AdoreAdsConfig) {
            val buffer = config.preloadBufferSize
            // 1) Shared global interstitial preloader (one ad unit, shared).
            val rawGlobalUnit = config.globalInterstitialPreloadAdId
            val globalUnit = if (config.isUseTestAdIds && !rawGlobalUnit.isNullOrEmpty()) {
                com.adoreapps.ai.ads.settings.AdConstants.TEST_INTERSTITIAL_AD_ID
            } else rawGlobalUnit
            if (!globalUnit.isNullOrEmpty()) {
                Log.i("AdsDebug", "[preload] global interstitial unit=$globalUnit (testIds=${config.isUseTestAdIds})")
                AdPreloadManager.startGlobalInterstitial(application, globalUnit, buffer)
            } else {
                Log.d("AdsDebug", "[preload] global interstitial preloader skipped — no globalInterstitialPreloadAdId set")
            }
            // 2) Reward preloaders (per-placement; unchanged).
            for ((key, pc) in config.rewardPlacements) {
                if (pc.isEnabled && pc.adUnitIds.isNotEmpty()) {
                    AdPreloadManager.startReward(application, key, pc.adUnitIds[0], buffer)
                }
            }
            Log.i("AdsDebug", "[preload] startPreloading complete | globalInter=${if (!globalUnit.isNullOrEmpty()) "on" else "off"} reward=${config.rewardPlacements.size} buffer=$buffer")
        }
    }
}
