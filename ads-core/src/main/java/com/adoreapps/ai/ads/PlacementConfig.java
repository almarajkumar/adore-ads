package com.adoreapps.ai.ads;

import com.adoreapps.ai.ads.settings.CollapsibleAnchor;
import com.adoreapps.ai.ads.settings.LoadMode;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for a single ad placement (native, interstitial, reward, or banner).
 *
 * <h3>Simple usage:</h3>
 * <pre>
 * new PlacementConfig(Arrays.asList("ca-app-pub-.../high"), true)
 * </pre>
 *
 * <h3>Full configuration:</h3>
 * <pre>
 * new PlacementConfig.Builder()
 *     .setAdUnitIds(Arrays.asList("high_floor", "low_floor"))
 *     .setLoadMode(LoadMode.WATERFALL)
 *     .setBackupNativePlacementKey("NATIVE_BACKUP")
 *     .setBackupCountdownSeconds(5)
 *     .setEnabled(true)
 *     .build()
 * </pre>
 */
public class PlacementConfig {
    private List<String> adUnitIds;
    private boolean enabled;
    private final String viewEventName;
    private final String clickEventName;

    private LoadMode loadMode = LoadMode.WATERFALL;
    private String backupNativePlacementKey = "";
    private int backupCountdownSeconds = 5;

    private int carouselSlideIntervalSeconds = 5;
    private boolean carouselCircular = true;
    private boolean carouselAutoRefreshEnabled = false;
    private boolean carousel = false;
    // Progressive carousel: request ONE ad, show it, and only fetch the next unit after the
    // user has stayed long enough for that ad to have been seen. Page 1 is seeded from the
    // single-ad preload cache when one is warm, so it costs no request at all. Built for
    // short-dwell screens (onboarding, language) where firing every unit in parallel would
    // buy impressions the user is never on screen long enough to see.
    private boolean carouselProgressive = false;
    // Hard cap on carousel size. 0 = every configured unit. Set this below the unit count on a
    // screen the user leaves quickly — an ad that never gets its slide is a wasted request.
    private int carouselMaxAds = 0;
    // Warm the whole carousel set ahead of the show. Costs N requests for a screen the user may
    // never reach, so enable only where the show point is near-certain.
    private boolean carouselPreload = false;
    // Seconds between full carousel reloads when carouselAutoRefreshEnabled is on.
    private int carouselRefreshIntervalSeconds = 60;
    private boolean smartRefresh = false;

    // Per-placement "Sponsored" label override. null = NOT specified for this placement, so the
    // app-wide default (Remote Config native_ad_label) is used. Non-null forces show/hide here.
    // sponsoredLabelText null -> use the default text.
    private Boolean sponsoredLabelShow = null;
    private String sponsoredLabelText = null;
    // v1.0.16 — when true, the placement consumes the shared global
    // InterstitialAdPreloader queue (one ad unit, app-wide). When false,
    // the placement does an on-demand waterfall over its own adUnitIds.
    // Either way, an exhausted/empty result falls back to DefaultAdPool.
    private boolean preloadEnabled = false;

    private CollapsibleAnchor collapsibleAnchor = CollapsibleAnchor.NONE;

    private String remoteEnabledKey = "";
    private String remoteAdUnitsKey = "";
    private String remoteConfigKey = "";

    private boolean bypassCooldownCheck = false;

    // Native media aspect ratio. Opt-in per placement, because constraining the ratio narrows
    // the pool of eligible creatives and costs fill — leave it off unless the slot's shape
    // genuinely needs it. Held as a token string rather than the SDK enum so ads-core stays
    // free of any ads-SDK dependency; NativeAdManager maps it when building the request.
    // One of: any | landscape | portrait | square (see MEDIA_ASPECT_* below).
    // When true, a PRELOAD for this placement walks the full ad_ids waterfall instead of
    // requesting only the highest-priority unit — a NO_FILL on unit 1 then tries unit 2, and so
    // on, caching whichever fills. Off by default because it turns one preload request into up
    // to N, and a placement the user may never reach would multiply the waste. Turn it on where
    // the top floor no-fills often AND the show point is near-certain.
    private boolean preloadWaterfall = false;
    private boolean setAspectRatio = false;
    private String mediaAspectRatio = MEDIA_ASPECT_ANY;

    public static final String MEDIA_ASPECT_ANY = "any";
    public static final String MEDIA_ASPECT_LANDSCAPE = "landscape";
    public static final String MEDIA_ASPECT_PORTRAIT = "portrait";
    public static final String MEDIA_ASPECT_SQUARE = "square";

    public PlacementConfig(List<String> adUnitIds, boolean enabled,
                           String viewEventName, String clickEventName) {
        this.adUnitIds = adUnitIds != null ? new ArrayList<>(adUnitIds) : new ArrayList<>();
        this.enabled = enabled;
        this.viewEventName = viewEventName;
        this.clickEventName = clickEventName;
    }

    public PlacementConfig(List<String> adUnitIds, boolean enabled) {
        this(adUnitIds, enabled, "", "");
    }

    public PlacementConfig(List<String> adUnitIds) {
        this(adUnitIds, true, "", "");
    }

    private PlacementConfig(Builder b) {
        this.adUnitIds = b.adUnitIds != null ? new ArrayList<>(b.adUnitIds) : new ArrayList<>();
        this.enabled = b.enabled;
        this.viewEventName = b.viewEventName;
        this.clickEventName = b.clickEventName;
        this.loadMode = b.loadMode != null ? b.loadMode : LoadMode.WATERFALL;
        this.backupNativePlacementKey = b.backupNativePlacementKey != null ? b.backupNativePlacementKey : "";
        this.backupCountdownSeconds = b.backupCountdownSeconds;
        this.carouselSlideIntervalSeconds = b.carouselSlideIntervalSeconds;
        this.carouselCircular = b.carouselCircular;
        this.carouselAutoRefreshEnabled = b.carouselAutoRefreshEnabled;
        this.carousel = b.carousel;
        this.carouselProgressive = b.carouselProgressive;
        this.carouselMaxAds = b.carouselMaxAds;
        this.carouselPreload = b.carouselPreload;
        this.carouselRefreshIntervalSeconds = b.carouselRefreshIntervalSeconds;
        this.smartRefresh = b.smartRefresh;
        this.preloadEnabled = b.preloadEnabled;
        this.collapsibleAnchor = b.collapsibleAnchor != null ? b.collapsibleAnchor : CollapsibleAnchor.NONE;
        this.remoteEnabledKey = b.remoteEnabledKey != null ? b.remoteEnabledKey : "";
        this.remoteAdUnitsKey = b.remoteAdUnitsKey != null ? b.remoteAdUnitsKey : "";
        this.remoteConfigKey = b.remoteConfigKey != null ? b.remoteConfigKey : "";
        this.bypassCooldownCheck = b.bypassCooldownCheck;
        this.preloadWaterfall = b.preloadWaterfall;
        this.setAspectRatio = b.setAspectRatio;
        this.mediaAspectRatio = b.mediaAspectRatio != null ? b.mediaAspectRatio : MEDIA_ASPECT_ANY;
    }

    public List<String> getAdUnitIds() { return adUnitIds; }
    public boolean isEnabled() { return enabled; }
    public String getViewEventName() { return viewEventName; }
    public String getClickEventName() { return clickEventName; }
    public LoadMode getLoadMode() { return loadMode; }
    public String getBackupNativePlacementKey() { return backupNativePlacementKey; }
    public int getBackupCountdownSeconds() { return backupCountdownSeconds; }
    public int getCarouselSlideIntervalSeconds() { return carouselSlideIntervalSeconds; }
    public boolean isCarouselCircular() { return carouselCircular; }
    public boolean isCarouselAutoRefreshEnabled() { return carouselAutoRefreshEnabled; }
    public boolean isCarousel() { return carousel; }
    public boolean isCarouselProgressive() { return carouselProgressive; }
    public int getCarouselMaxAds() { return carouselMaxAds; }
    public boolean isCarouselPreload() { return carouselPreload; }
    public int getCarouselRefreshIntervalSeconds() { return carouselRefreshIntervalSeconds; }
    public boolean isSmartRefresh() { return smartRefresh; }
    /** null = not specified for this placement (use app-wide default). */
    public Boolean getSponsoredLabelShow() { return sponsoredLabelShow; }
    public String getSponsoredLabelText() { return sponsoredLabelText; }
    public boolean isPreloadEnabled() { return preloadEnabled; }
    public CollapsibleAnchor getCollapsibleAnchor() { return collapsibleAnchor; }
    public String getRemoteEnabledKey() { return remoteEnabledKey; }
    public String getRemoteAdUnitsKey() { return remoteAdUnitsKey; }
    public String getRemoteConfigKey() { return remoteConfigKey; }
    public boolean hasRemoteEnabledKey() { return remoteEnabledKey != null && !remoteEnabledKey.isEmpty(); }
    public boolean hasRemoteAdUnitsKey() { return remoteAdUnitsKey != null && !remoteAdUnitsKey.isEmpty(); }
    public boolean hasRemoteConfigKey() { return remoteConfigKey != null && !remoteConfigKey.isEmpty(); }
    public boolean isBypassCooldownCheck() { return bypassCooldownCheck; }
    public boolean isPreloadWaterfall() { return preloadWaterfall; }
    public boolean isSetAspectRatio() { return setAspectRatio; }
    public String getMediaAspectRatio() { return mediaAspectRatio; }

    public boolean hasBackupNative() {
        return backupNativePlacementKey != null && !backupNativePlacementKey.isEmpty();
    }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public void setLoadMode(LoadMode loadMode) { this.loadMode = loadMode != null ? loadMode : LoadMode.WATERFALL; }
    public void setBackupNativePlacementKey(String key) { this.backupNativePlacementKey = key != null ? key : ""; }
    public void setBackupCountdownSeconds(int seconds) { this.backupCountdownSeconds = Math.max(0, seconds); }
    public void setCarouselSlideIntervalSeconds(int seconds) { this.carouselSlideIntervalSeconds = Math.max(1, seconds); }
    public void setCarouselCircular(boolean circular) { this.carouselCircular = circular; }
    public void setCarouselAutoRefreshEnabled(boolean enabled) { this.carouselAutoRefreshEnabled = enabled; }
    public void setCarousel(boolean carousel) { this.carousel = carousel; }
    public void setCarouselProgressive(boolean enabled) { this.carouselProgressive = enabled; }
    public void setCarouselMaxAds(int max) { this.carouselMaxAds = Math.max(0, max); }
    public void setCarouselPreload(boolean enabled) { this.carouselPreload = enabled; }
    public void setCarouselRefreshIntervalSeconds(int seconds) { this.carouselRefreshIntervalSeconds = Math.max(10, seconds); }
    public void setSmartRefresh(boolean enabled) { this.smartRefresh = enabled; }
    public void setSponsoredLabelShow(Boolean show) { this.sponsoredLabelShow = show; }
    public void setSponsoredLabelText(String text) { this.sponsoredLabelText = text; }
    public void setPreloadEnabled(boolean enabled) { this.preloadEnabled = enabled; }
    public void setCollapsibleAnchor(CollapsibleAnchor anchor) {
        this.collapsibleAnchor = anchor != null ? anchor : CollapsibleAnchor.NONE;
    }
    public void setRemoteEnabledKey(String key) { this.remoteEnabledKey = key != null ? key : ""; }
    public void setRemoteAdUnitsKey(String key) { this.remoteAdUnitsKey = key != null ? key : ""; }
    public void setRemoteConfigKey(String key) { this.remoteConfigKey = key != null ? key : ""; }
    public void setBypassCooldownCheck(boolean bypass) { this.bypassCooldownCheck = bypass; }
    public void setPreloadWaterfall(boolean enabled) { this.preloadWaterfall = enabled; }
    public void setSetAspectRatio(boolean set) { this.setAspectRatio = set; }
    public void setMediaAspectRatio(String ratio) {
        this.mediaAspectRatio = ratio != null && !ratio.trim().isEmpty() ? ratio.trim() : MEDIA_ASPECT_ANY;
    }

    public void setAdUnitIds(List<String> ids) {
        this.adUnitIds.clear();
        if (ids != null) {
            this.adUnitIds.addAll(ids);
        }
    }

    public static class Builder {
        private List<String> adUnitIds = new ArrayList<>();
        private boolean enabled = true;
        private String viewEventName = "";
        private String clickEventName = "";
        private LoadMode loadMode = LoadMode.WATERFALL;
        private String backupNativePlacementKey = "";
        private int backupCountdownSeconds = 5;
        private int carouselSlideIntervalSeconds = 5;
        private boolean carouselCircular = true;
        private boolean carouselAutoRefreshEnabled = false;
        private boolean carousel = false;
        private boolean carouselProgressive = false;
        private int carouselMaxAds = 0;
        private boolean carouselPreload = false;
        private int carouselRefreshIntervalSeconds = 60;
        private boolean smartRefresh = false;
        private boolean preloadEnabled = false;
        private CollapsibleAnchor collapsibleAnchor = CollapsibleAnchor.NONE;
        private String remoteEnabledKey = "";
        private String remoteAdUnitsKey = "";
        private String remoteConfigKey = "";
        private boolean bypassCooldownCheck = false;
        private boolean preloadWaterfall = false;
        private boolean setAspectRatio = false;
        private String mediaAspectRatio = MEDIA_ASPECT_ANY;

        public Builder setAdUnitIds(List<String> ids) {
            this.adUnitIds = ids != null ? new ArrayList<>(ids) : new ArrayList<>();
            return this;
        }
        public Builder setEnabled(boolean enabled) { this.enabled = enabled; return this; }
        public Builder setViewEventName(String name) { this.viewEventName = name != null ? name : ""; return this; }
        public Builder setClickEventName(String name) { this.clickEventName = name != null ? name : ""; return this; }
        public Builder setLoadMode(LoadMode mode) { this.loadMode = mode; return this; }
        public Builder setBackupNativePlacementKey(String key) { this.backupNativePlacementKey = key; return this; }
        public Builder setBackupCountdownSeconds(int seconds) { this.backupCountdownSeconds = seconds; return this; }
        public Builder setCarouselSlideIntervalSeconds(int seconds) { this.carouselSlideIntervalSeconds = Math.max(1, seconds); return this; }
        public Builder setCarouselCircular(boolean circular) { this.carouselCircular = circular; return this; }
        public Builder setCarouselAutoRefreshEnabled(boolean enabled) { this.carouselAutoRefreshEnabled = enabled; return this; }
        public Builder setCarousel(boolean carousel) { this.carousel = carousel; return this; }
        public Builder setCarouselProgressive(boolean enabled) { this.carouselProgressive = enabled; return this; }
        public Builder setCarouselMaxAds(int max) { this.carouselMaxAds = Math.max(0, max); return this; }
        public Builder setCarouselPreload(boolean enabled) { this.carouselPreload = enabled; return this; }
        public Builder setCarouselRefreshIntervalSeconds(int seconds) { this.carouselRefreshIntervalSeconds = Math.max(10, seconds); return this; }
        public Builder setSmartRefresh(boolean enabled) { this.smartRefresh = enabled; return this; }
        public Builder setPreloadEnabled(boolean enabled) { this.preloadEnabled = enabled; return this; }
        public Builder setCollapsibleAnchor(CollapsibleAnchor anchor) {
            this.collapsibleAnchor = anchor != null ? anchor : CollapsibleAnchor.NONE;
            return this;
        }
        public Builder setRemoteEnabledKey(String key) {
            this.remoteEnabledKey = key != null ? key : "";
            return this;
        }
        public Builder setRemoteAdUnitsKey(String key) {
            this.remoteAdUnitsKey = key != null ? key : "";
            return this;
        }
        public Builder setRemoteConfigKey(String key) {
            this.remoteConfigKey = key != null ? key : "";
            return this;
        }
        public Builder setBypassCooldownCheck(boolean bypass) {
            this.bypassCooldownCheck = bypass;
            return this;
        }
        public Builder setPreloadWaterfall(boolean enabled) {
            this.preloadWaterfall = enabled;
            return this;
        }
        public Builder setSetAspectRatio(boolean set) {
            this.setAspectRatio = set;
            return this;
        }
        public Builder setMediaAspectRatio(String ratio) {
            this.mediaAspectRatio = ratio != null && !ratio.trim().isEmpty() ? ratio.trim() : MEDIA_ASPECT_ANY;
            return this;
        }

        public PlacementConfig build() {
            return new PlacementConfig(this);
        }
    }
}
