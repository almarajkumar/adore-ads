package com.adoreapps.ai.ads;

import android.content.Context;

import androidx.annotation.RawRes;
import androidx.annotation.XmlRes;

import com.adoreapps.ai.ads.model.PurchaseModel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable configuration for the Adore Ads library — shared by both
 * {@code :ads} (legacy GMA) and {@code :ads-nextgen} (GMA Next-Gen) modules.
 *
 * <p>Build via {@link Builder}. The next-gen SDK additionally requires
 * {@code setApplicationId(...)} (the legacy SDK reads it from the manifest).
 */
public class AdoreAdsConfig {

    // General
    private final boolean adsEnabled;
    private final boolean useTestAdIds;
    private final boolean showLoadingDialog;
    private final @RawRes int loadingAnimationRes;
    private final boolean nativeAutoRefreshEnabled;
    private final boolean testDeviceMode;
    private final List<String> testDeviceIds;

    // Application ID — required by the next-gen SDK at init time.
    // Legacy SDK reads this from the manifest meta-data and ignores this field.
    private final String applicationId;

    // Facebook
    private final boolean facebookEnabled;

    // Preloading
    private final boolean preloadingEnabled;
    private final int preloadBufferSize;
    /** v1.0.16 — single ad unit ID used by the app-wide Google
     *  InterstitialAdPreloader. All placements with
     *  {@code PlacementConfig.preloadEnabled = true} consume this shared
     *  preloaded ad. Splash and other on-demand placements ignore it. */
    private final String globalInterstitialPreloadAdId;

    // Remote Config
    private final boolean remoteConfigEnabled;
    private final @XmlRes int remoteConfigDefaultsResId;

    // Placements
    private final Map<String, PlacementConfig> nativePlacements;
    private final Map<String, PlacementConfig> interstitialPlacements;
    private final Map<String, PlacementConfig> rewardPlacements;
    private final Map<String, PlacementConfig> bannerPlacements;

    // App Open
    private final List<String> appOpenAdIds;

    // Default fallback pool
    private final String defaultNativeAdId;
    private final String defaultInterstitialAdId;
    private final String defaultRewardAdId;
    private final String defaultBannerAdId;
    private final String defaultAppOpenAdId;
    private final boolean enableDefaultNativePool;
    private final boolean enableDefaultInterstitialPool;
    private final boolean enableDefaultRewardPool;
    private final boolean enableDefaultBannerFallback;
    private final boolean enableDefaultAppOpenFallback;

    // Timings
    private final long interstitialCooldownSeconds;
    private final long nativeRefreshIntervalSeconds;
    private final long adExpiryMinutes;

    // Billing
    private final List<PurchaseModel> purchaseProducts;

    // Consent
    private final String consentTestDeviceHashedId;

    // Adjust
    private final String adjustToken;
    private final String adjustEventAdImpression;
    private final String adjustEventPurchase;

    private AdoreAdsConfig(Builder builder) {
        this.adsEnabled = builder.adsEnabled;
        this.useTestAdIds = builder.useTestAdIds;
        this.showLoadingDialog = builder.showLoadingDialog;
        this.loadingAnimationRes = builder.loadingAnimationRes;
        this.nativeAutoRefreshEnabled = builder.nativeAutoRefreshEnabled;
        this.testDeviceMode = builder.testDeviceMode;
        this.testDeviceIds = builder.testDeviceIds;
        this.applicationId = builder.applicationId;
        this.facebookEnabled = builder.facebookEnabled;
        this.preloadingEnabled = builder.preloadingEnabled;
        this.preloadBufferSize = builder.preloadBufferSize;
        this.globalInterstitialPreloadAdId = builder.globalInterstitialPreloadAdId;
        this.remoteConfigEnabled = builder.remoteConfigEnabled;
        this.remoteConfigDefaultsResId = builder.remoteConfigDefaultsResId;
        this.nativePlacements = builder.nativePlacements;
        this.interstitialPlacements = builder.interstitialPlacements;
        this.rewardPlacements = builder.rewardPlacements;
        this.bannerPlacements = builder.bannerPlacements;
        this.appOpenAdIds = builder.appOpenAdIds;
        this.defaultNativeAdId = builder.defaultNativeAdId;
        this.defaultInterstitialAdId = builder.defaultInterstitialAdId;
        this.defaultRewardAdId = builder.defaultRewardAdId;
        this.defaultBannerAdId = builder.defaultBannerAdId;
        this.defaultAppOpenAdId = builder.defaultAppOpenAdId;
        this.enableDefaultNativePool = builder.enableDefaultNativePool;
        this.enableDefaultInterstitialPool = builder.enableDefaultInterstitialPool;
        this.enableDefaultRewardPool = builder.enableDefaultRewardPool;
        this.enableDefaultBannerFallback = builder.enableDefaultBannerFallback;
        this.enableDefaultAppOpenFallback = builder.enableDefaultAppOpenFallback;
        this.interstitialCooldownSeconds = builder.interstitialCooldownSeconds;
        this.nativeRefreshIntervalSeconds = builder.nativeRefreshIntervalSeconds;
        this.adExpiryMinutes = builder.adExpiryMinutes;
        this.purchaseProducts = builder.purchaseProducts;
        this.consentTestDeviceHashedId = builder.consentTestDeviceHashedId;
        this.adjustToken = builder.adjustToken;
        this.adjustEventAdImpression = builder.adjustEventAdImpression;
        this.adjustEventPurchase = builder.adjustEventPurchase;
    }

    public boolean isAdsEnabled() { return adsEnabled; }
    public boolean isUseTestAdIds() { return useTestAdIds; }
    public boolean isShowLoadingDialog() { return showLoadingDialog; }
    public @RawRes int getLoadingAnimationRes() { return loadingAnimationRes; }
    public boolean isNativeAutoRefreshEnabled() { return nativeAutoRefreshEnabled; }
    public boolean isTestDeviceMode() { return testDeviceMode; }
    public List<String> getTestDeviceIds() { return testDeviceIds; }

    public String getApplicationId() { return applicationId; }

    public boolean isFacebookEnabled() { return facebookEnabled; }

    public boolean isPreloadingEnabled() { return preloadingEnabled; }
    public int getPreloadBufferSize() { return preloadBufferSize; }
    public String getGlobalInterstitialPreloadAdId() { return globalInterstitialPreloadAdId; }

    public boolean isRemoteConfigEnabled() { return remoteConfigEnabled; }
    public @XmlRes int getRemoteConfigDefaultsResId() { return remoteConfigDefaultsResId; }

    public Map<String, PlacementConfig> getNativePlacements() { return nativePlacements; }
    public Map<String, PlacementConfig> getInterstitialPlacements() { return interstitialPlacements; }
    public Map<String, PlacementConfig> getRewardPlacements() { return rewardPlacements; }
    public Map<String, PlacementConfig> getBannerPlacements() { return bannerPlacements; }

    public PlacementConfig getNativePlacement(String key) { return nativePlacements.get(key); }
    public PlacementConfig getInterstitialPlacement(String key) { return interstitialPlacements.get(key); }
    public PlacementConfig getRewardPlacement(String key) { return rewardPlacements.get(key); }
    public PlacementConfig getBannerPlacement(String key) { return bannerPlacements.get(key); }

    public List<String> getAppOpenAdIds() { return appOpenAdIds; }

    public String getDefaultNativeAdId() { return defaultNativeAdId; }
    public String getDefaultInterstitialAdId() { return defaultInterstitialAdId; }
    public String getDefaultRewardAdId() { return defaultRewardAdId; }
    public String getDefaultBannerAdId() { return defaultBannerAdId; }
    public String getDefaultAppOpenAdId() { return defaultAppOpenAdId; }
    public boolean isEnableDefaultNativePool() { return enableDefaultNativePool; }
    public boolean isEnableDefaultInterstitialPool() { return enableDefaultInterstitialPool; }
    public boolean isEnableDefaultRewardPool() { return enableDefaultRewardPool; }
    public boolean isEnableDefaultBannerFallback() { return enableDefaultBannerFallback; }
    public boolean isEnableDefaultAppOpenFallback() { return enableDefaultAppOpenFallback; }

    public long getInterstitialCooldownSeconds() { return interstitialCooldownSeconds; }
    public long getNativeRefreshIntervalSeconds() { return nativeRefreshIntervalSeconds; }
    public long getAdExpiryMinutes() { return adExpiryMinutes; }

    public List<PurchaseModel> getPurchaseProducts() { return purchaseProducts; }

    public String getConsentTestDeviceHashedId() { return consentTestDeviceHashedId; }

    public String getAdjustToken() { return adjustToken; }
    public String getAdjustEventAdImpression() { return adjustEventAdImpression; }
    public String getAdjustEventPurchase() { return adjustEventPurchase; }

    public static class Builder {
        private final Context context;

        private boolean adsEnabled = true;
        private boolean useTestAdIds = false;
        private boolean showLoadingDialog = true;
        private @RawRes int loadingAnimationRes = 0;
        private boolean nativeAutoRefreshEnabled = true;
        private boolean testDeviceMode = false;
        private List<String> testDeviceIds = new ArrayList<>();

        private String applicationId = "";

        private boolean facebookEnabled = true;

        private boolean preloadingEnabled = false;
        private int preloadBufferSize = 2;
        private String globalInterstitialPreloadAdId = "";

        private boolean remoteConfigEnabled = false;
        private @XmlRes int remoteConfigDefaultsResId = 0;

        private final Map<String, PlacementConfig> nativePlacements = new HashMap<>();
        private final Map<String, PlacementConfig> interstitialPlacements = new HashMap<>();
        private final Map<String, PlacementConfig> rewardPlacements = new HashMap<>();
        private final Map<String, PlacementConfig> bannerPlacements = new HashMap<>();

        private List<String> appOpenAdIds = new ArrayList<>();

        private String defaultNativeAdId = "";
        private String defaultInterstitialAdId = "";
        private String defaultRewardAdId = "";
        private String defaultBannerAdId = "";
        private String defaultAppOpenAdId = "";
        private boolean enableDefaultNativePool = true;
        private boolean enableDefaultInterstitialPool = true;
        private boolean enableDefaultRewardPool = true;
        private boolean enableDefaultBannerFallback = true;
        private boolean enableDefaultAppOpenFallback = true;

        private long interstitialCooldownSeconds = 30;
        private long nativeRefreshIntervalSeconds = 20;
        private long adExpiryMinutes = 55;

        private List<PurchaseModel> purchaseProducts = new ArrayList<>();

        private String consentTestDeviceHashedId = "";

        private String adjustToken = "";
        private String adjustEventAdImpression = "";
        private String adjustEventPurchase = "";

        public Builder(Context context) {
            this.context = context.getApplicationContext();
        }

        public Builder setAdsEnabled(boolean enabled) { this.adsEnabled = enabled; return this; }
        public Builder setUseTestAdIds(boolean useTest) { this.useTestAdIds = useTest; return this; }
        public Builder setShowLoadingDialog(boolean show) { this.showLoadingDialog = show; return this; }
        public Builder setLoadingAnimationRes(@RawRes int res) { this.loadingAnimationRes = res; return this; }
        public Builder setNativeAutoRefreshEnabled(boolean enabled) { this.nativeAutoRefreshEnabled = enabled; return this; }

        public Builder setTestDeviceMode(boolean enabled) { this.testDeviceMode = enabled; return this; }

        public Builder setTestDeviceIds(List<String> ids) {
            this.testDeviceIds = ids != null ? new ArrayList<>(ids) : new ArrayList<>();
            return this;
        }

        public Builder addTestDeviceId(String id) {
            if (id != null && !id.isEmpty()) this.testDeviceIds.add(id);
            return this;
        }

        /**
         * Set the AdMob application ID — required by the GMA Next-Gen SDK at
         * init time (e.g. {@code "ca-app-pub-XXXX~YYYY"}). The legacy GMA SDK
         * reads this from the manifest meta-data and ignores this field.
         */
        public Builder setApplicationId(String appId) {
            this.applicationId = appId != null ? appId : "";
            return this;
        }

        public Builder setFacebookEnabled(boolean enabled) { this.facebookEnabled = enabled; return this; }

        public Builder setPreloadingEnabled(boolean enabled) { this.preloadingEnabled = enabled; return this; }

        /** v1.0.16 — single ad unit ID for the app-wide Google
         *  InterstitialAdPreloader. Empty = disable the global preloader (every
         *  placement uses on-demand load). */
        public Builder setGlobalInterstitialPreloadAdId(String adUnitId) {
            this.globalInterstitialPreloadAdId = adUnitId != null ? adUnitId : "";
            return this;
        }

        public Builder setPreloadBufferSize(int size) {
            this.preloadBufferSize = Math.max(1, Math.min(4, size));
            return this;
        }

        public Builder setRemoteConfigEnabled(boolean enabled) { this.remoteConfigEnabled = enabled; return this; }
        public Builder setRemoteConfigDefaultsResId(@XmlRes int resId) { this.remoteConfigDefaultsResId = resId; return this; }

        public Builder addNativePlacement(String key, PlacementConfig config) {
            nativePlacements.put(key, config);
            return this;
        }
        public Builder addInterstitialPlacement(String key, PlacementConfig config) {
            interstitialPlacements.put(key, config);
            return this;
        }
        public Builder addRewardPlacement(String key, PlacementConfig config) {
            rewardPlacements.put(key, config);
            return this;
        }
        public Builder addBannerPlacement(String key, PlacementConfig config) {
            bannerPlacements.put(key, config);
            return this;
        }

        public Builder setAppOpenAdIds(List<String> ids) {
            this.appOpenAdIds = ids != null ? new ArrayList<>(ids) : new ArrayList<>();
            return this;
        }

        public Builder setDefaultNativeAdId(String id) { this.defaultNativeAdId = id; return this; }
        public Builder setDefaultInterstitialAdId(String id) { this.defaultInterstitialAdId = id; return this; }
        public Builder setDefaultRewardAdId(String id) { this.defaultRewardAdId = id; return this; }
        public Builder setDefaultBannerAdId(String id) { this.defaultBannerAdId = id; return this; }
        public Builder setDefaultAppOpenAdId(String id) { this.defaultAppOpenAdId = id; return this; }
        public Builder setEnableDefaultNativePool(boolean enable) { this.enableDefaultNativePool = enable; return this; }
        public Builder setEnableDefaultInterstitialPool(boolean enable) { this.enableDefaultInterstitialPool = enable; return this; }
        public Builder setEnableDefaultRewardPool(boolean enable) { this.enableDefaultRewardPool = enable; return this; }
        public Builder setEnableDefaultBannerFallback(boolean enable) { this.enableDefaultBannerFallback = enable; return this; }
        public Builder setEnableDefaultAppOpenFallback(boolean enable) { this.enableDefaultAppOpenFallback = enable; return this; }

        public Builder setInterstitialCooldownSeconds(long seconds) { this.interstitialCooldownSeconds = seconds; return this; }
        public Builder setNativeRefreshIntervalSeconds(long seconds) { this.nativeRefreshIntervalSeconds = seconds; return this; }
        public Builder setAdExpiryMinutes(long minutes) { this.adExpiryMinutes = minutes; return this; }

        public Builder setPurchaseProducts(List<PurchaseModel> products) {
            this.purchaseProducts = products != null ? new ArrayList<>(products) : new ArrayList<>();
            return this;
        }

        public Builder setConsentTestDeviceHashedId(String id) { this.consentTestDeviceHashedId = id; return this; }

        public Builder setAdjustToken(String token) { this.adjustToken = token; return this; }
        public Builder setAdjustEventAdImpression(String event) { this.adjustEventAdImpression = event; return this; }
        public Builder setAdjustEventPurchase(String event) { this.adjustEventPurchase = event; return this; }

        public AdoreAdsConfig build() {
            return new AdoreAdsConfig(this);
        }
    }
}
