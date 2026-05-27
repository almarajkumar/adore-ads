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
 * <h3>Full configuration (v1.5.1):</h3>
 * <pre>
 * new PlacementConfig.Builder()
 *     .setAdUnitIds(Arrays.asList("high_floor", "low_floor"))
 *     .setLoadMode(LoadMode.WATERFALL)              // or SINGLE
 *     .setBackupNativePlacementKey("NATIVE_BACKUP") // fallback native for interstitial
 *     .setBackupCountdownSeconds(5)
 *     .setEnabled(true)
 *     .build()
 * </pre>
 */
public class PlacementConfig {
    private List<String> adUnitIds;
    private boolean enabled;
    // v1.5.16 — mutable so a full-placement Remote Config override can replace them.
    private String viewEventName;
    private String clickEventName;

    // v1.5.1 — loading strategy + fallback
    private LoadMode loadMode = LoadMode.WATERFALL;
    private String backupNativePlacementKey = "";
    private int backupCountdownSeconds = 5;

    // v1.5.2 — native ad carousel (slides through multiple ads)
    /**
     * When {@code true}, this native placement renders as a carousel that loads every
     * configured floor in parallel and slides through them. Calls to
     * {@link com.adoreapps.ai.ads.manager.NativeAdManager#showWithAutoRefresh} are
     * routed to {@code showCarousel} internally — clients keep a single entry point.
     * Defaults to {@code false} (single-ad waterfall behavior).
     */
    private boolean carousel = false;
    private int carouselSlideIntervalSeconds = 5;
    private boolean carouselCircular = true;
    private boolean carouselAutoRefreshEnabled = false;

    // v1.5.5 — collapsible banner anchor (banner placements only)
    private CollapsibleAnchor collapsibleAnchor = CollapsibleAnchor.NONE;

    // v1.5.7 — explicit Remote Config keys to override the auto-derived
    // "ad_{type}_{position}_enabled" / "ad_{type}_{position}_ads" pattern.
    // Set to a non-empty string to reuse existing app RC keys without renaming.
    // Empty string (default) => fall back to the auto-derived key.
    private String remoteEnabledKey = "";
    private String remoteAdUnitsKey = "";

    // v1.5.11 — bypass the global interstitial cooldown CHECK for this placement
    // (revenue-critical placements like splash should always show even if a previous
    // session's interstitial is still within the cooldown window). The post-show
    // cooldown is still applied normally — subsequent placements respect the gap.
    // Interstitial placements only.
    private boolean bypassCooldownCheck = false;

    // v1.5.30 — Opt into Google's BannerRefreshView for this placement instead of
    // the raw AdView-based loadAlternateBanner path. Smart refresh = adaptive
    // refresh rate per ad source, ads buffer cache, and viewability-aware timing.
    // Banner placements only. Defaults to false (existing AdView path).
    private boolean smartRefresh = false;

    // v1.5.16 — Remote Config key holding the COMPLETE placement JSON object.
    // When set and the value parses, every applicable field on this placement is
    // replaced. Empty (default) → fall back to auto-derived "ad_{type}_{position}_config".
    // Renamed v1.5.18: was "remotePlacementKey".
    private String remoteConfigKey = "";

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
        this.carousel = b.carousel;
        this.carouselSlideIntervalSeconds = b.carouselSlideIntervalSeconds;
        this.carouselCircular = b.carouselCircular;
        this.carouselAutoRefreshEnabled = b.carouselAutoRefreshEnabled;
        this.collapsibleAnchor = b.collapsibleAnchor != null ? b.collapsibleAnchor : CollapsibleAnchor.NONE;
        this.remoteEnabledKey = b.remoteEnabledKey != null ? b.remoteEnabledKey : "";
        this.remoteAdUnitsKey = b.remoteAdUnitsKey != null ? b.remoteAdUnitsKey : "";
        this.bypassCooldownCheck = b.bypassCooldownCheck;
        this.remoteConfigKey = b.remoteConfigKey != null ? b.remoteConfigKey : "";
        this.smartRefresh = b.smartRefresh;
    }

    // =========================================================
    // GETTERS
    // =========================================================

    public List<String> getAdUnitIds() { return adUnitIds; }
    public boolean isEnabled() { return enabled; }
    public String getViewEventName() { return viewEventName; }
    public String getClickEventName() { return clickEventName; }
    public LoadMode getLoadMode() { return loadMode; }
    public String getBackupNativePlacementKey() { return backupNativePlacementKey; }
    public int getBackupCountdownSeconds() { return backupCountdownSeconds; }
    public boolean isCarousel() { return carousel; }
    public int getCarouselSlideIntervalSeconds() { return carouselSlideIntervalSeconds; }
    public boolean isCarouselCircular() { return carouselCircular; }
    public boolean isCarouselAutoRefreshEnabled() { return carouselAutoRefreshEnabled; }
    public CollapsibleAnchor getCollapsibleAnchor() { return collapsibleAnchor; }
    public String getRemoteEnabledKey() { return remoteEnabledKey; }
    public String getRemoteAdUnitsKey() { return remoteAdUnitsKey; }
    public boolean hasRemoteEnabledKey() { return remoteEnabledKey != null && !remoteEnabledKey.isEmpty(); }
    public boolean hasRemoteAdUnitsKey() { return remoteAdUnitsKey != null && !remoteAdUnitsKey.isEmpty(); }
    public boolean isBypassCooldownCheck() { return bypassCooldownCheck; }
    public String getRemoteConfigKey() { return remoteConfigKey; }
    public boolean hasRemoteConfigKey() { return remoteConfigKey != null && !remoteConfigKey.isEmpty(); }
    public boolean isSmartRefresh() { return smartRefresh; }

    public boolean hasBackupNative() {
        return backupNativePlacementKey != null && !backupNativePlacementKey.isEmpty();
    }

    // =========================================================
    // SETTERS
    // =========================================================

    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public void setLoadMode(LoadMode loadMode) { this.loadMode = loadMode != null ? loadMode : LoadMode.WATERFALL; }
    public void setBackupNativePlacementKey(String key) { this.backupNativePlacementKey = key != null ? key : ""; }
    public void setBackupCountdownSeconds(int seconds) { this.backupCountdownSeconds = Math.max(0, seconds); }
    public void setCarousel(boolean carousel) { this.carousel = carousel; }
    public void setCarouselSlideIntervalSeconds(int seconds) { this.carouselSlideIntervalSeconds = Math.max(1, seconds); }
    public void setCarouselCircular(boolean circular) { this.carouselCircular = circular; }
    public void setCarouselAutoRefreshEnabled(boolean enabled) { this.carouselAutoRefreshEnabled = enabled; }
    public void setCollapsibleAnchor(CollapsibleAnchor anchor) {
        this.collapsibleAnchor = anchor != null ? anchor : CollapsibleAnchor.NONE;
    }
    public void setRemoteEnabledKey(String key) { this.remoteEnabledKey = key != null ? key : ""; }
    public void setRemoteAdUnitsKey(String key) { this.remoteAdUnitsKey = key != null ? key : ""; }
    public void setBypassCooldownCheck(boolean bypass) { this.bypassCooldownCheck = bypass; }
    public void setRemoteConfigKey(String key) { this.remoteConfigKey = key != null ? key : ""; }
    public void setSmartRefresh(boolean enabled) { this.smartRefresh = enabled; }
    public void setViewEventName(String name) { this.viewEventName = name != null ? name : ""; }
    public void setClickEventName(String name) { this.clickEventName = name != null ? name : ""; }

    /**
     * Replace the ad unit IDs list (e.g. from remote config override).
     */
    public void setAdUnitIds(List<String> ids) {
        this.adUnitIds.clear();
        if (ids != null) {
            this.adUnitIds.addAll(ids);
        }
    }

    // =========================================================
    // BUILDER
    // =========================================================

    public static class Builder {
        private List<String> adUnitIds = new ArrayList<>();
        private boolean enabled = true;
        private String viewEventName = "";
        private String clickEventName = "";
        private LoadMode loadMode = LoadMode.WATERFALL;
        private String backupNativePlacementKey = "";
        private int backupCountdownSeconds = 5;
        private boolean carousel = false;
        private int carouselSlideIntervalSeconds = 5;
        private boolean carouselCircular = true;
        private boolean carouselAutoRefreshEnabled = false;
        private CollapsibleAnchor collapsibleAnchor = CollapsibleAnchor.NONE;
        private String remoteEnabledKey = "";
        private String remoteAdUnitsKey = "";
        private boolean bypassCooldownCheck = false;
        private String remoteConfigKey = "";
        private boolean smartRefresh = false;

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
        /**
         * Render this native placement as a carousel that loads every configured floor in
         * parallel and slides through them. Clients keep calling
         * {@link com.adoreapps.ai.ads.manager.NativeAdManager#showWithAutoRefresh} —
         * routing happens internally based on this flag.
         */
        public Builder setCarousel(boolean carousel) { this.carousel = carousel; return this; }
        public Builder setCarouselSlideIntervalSeconds(int seconds) { this.carouselSlideIntervalSeconds = Math.max(1, seconds); return this; }
        public Builder setCarouselCircular(boolean circular) { this.carouselCircular = circular; return this; }
        public Builder setCarouselAutoRefreshEnabled(boolean enabled) { this.carouselAutoRefreshEnabled = enabled; return this; }
        /**
         * Enable collapsible banner mode (banner placements only).
         * <p>Collapsible banners render at a larger expanded size on the first
         * impression then collapse to the standard anchored size. Set the anchor
         * to control which edge the expanded portion grows from.
         * <p>See: <a href="https://developers.google.com/ad-manager/mobile-ads-sdk/android/banner/collapsible">Collapsible banners</a>
         */
        public Builder setCollapsibleAnchor(CollapsibleAnchor anchor) {
            this.collapsibleAnchor = anchor != null ? anchor : CollapsibleAnchor.NONE;
            return this;
        }
        /**
         * Override the auto-derived Remote Config "enabled" key (default
         * {@code "ad_{type}_{position}_enabled"}) with an explicit key from
         * your existing app — e.g. {@code "show_inter_save"}.
         * <p>Pass an empty string (default) to keep the auto-derived key.
         */
        public Builder setRemoteEnabledKey(String key) {
            this.remoteEnabledKey = key != null ? key : "";
            return this;
        }
        /**
         * Override the auto-derived Remote Config "ad units" key (default
         * {@code "ad_{type}_{position}_ads"}) with an explicit key from your
         * existing app — e.g. {@code "inter_save_ad_id"} (single ID) or
         * {@code "inter_save_ads"} (JSON array of {@code RemoteAdUnit}).
         * <p>The library auto-detects the value format:
         * <ul>
         *   <li>Starts with {@code "["} → JSON array of {@code RemoteAdUnit}
         *       objects (sorted by priority).</li>
         *   <li>Otherwise → comma- / whitespace-separated list of plain
         *       ad unit IDs (single ID is the common case).</li>
         * </ul>
         */
        public Builder setRemoteAdUnitsKey(String key) {
            this.remoteAdUnitsKey = key != null ? key : "";
            return this;
        }
        /**
         * Bypass the global interstitial cooldown CHECK for this placement.
         * <p>Use for revenue-critical placements like splash that must always show
         * even if a previous session's interstitial set a cooldown timestamp. The
         * post-show cooldown is still applied normally — subsequent interstitials
         * respect the configured spacing.
         * <p>Interstitial placements only.
         */
        public Builder setBypassCooldownCheck(boolean bypass) {
            this.bypassCooldownCheck = bypass;
            return this;
        }
        /**
         * Override the auto-derived Remote Config "full config" key (default
         * {@code "ad_{type}_{position}_config"}) with an explicit key. The value is a
         * JSON object mirroring the placement (ad_ids, enabled, view_event, click_event,
         * carousel, carousel_*, collapsible_anchor, bypass_cooldown_check). When present,
         * every applicable field on this placement is replaced at apply-time.
         * Renamed v1.5.18: was {@code setRemotePlacementKey}.
         */
        public Builder setRemoteConfigKey(String key) {
            this.remoteConfigKey = key != null ? key : "";
            return this;
        }
        /**
         * Enable Google's BannerRefreshView for this banner placement instead of
         * the library's AdView-based loadAlternateBanner. Smart refresh applies
         * an adaptive refresh rate per ad source, preloads an ads buffer, and
         * delays refresh while the banner is offscreen / app is backgrounded.
         * <p>Banner placements only. Defaults to {@code false} (existing AdView
         * path is preserved for placements that don't opt in).
         * @since 1.5.30
         */
        public Builder setSmartRefresh(boolean enabled) {
            this.smartRefresh = enabled;
            return this;
        }

        public PlacementConfig build() {
            return new PlacementConfig(this);
        }
    }

    // =========================================================
    // FULL-PLACEMENT JSON OVERRIDE (v1.5.16)
    // =========================================================

    /**
     * Apply a complete placement JSON blob to this instance — typically a Remote Config
     * value. Every recognized field in the JSON replaces the current value on this
     * placement; unspecified fields are left untouched.
     *
     * <p>Recognized fields (all optional):
     * <ul>
     *   <li>{@code ad_ids}: array of {@code {ad_id, priority, is_enabled, description}}
     *       entries. {@code priority} can be a number (lower wins) or one of
     *       {@code "high"|"medium"|"low"} (mapped to 0/1/2). Entries with
     *       {@code is_enabled: false} are skipped. {@code description} is informational.
     *       (Legacy field name {@code floors} is still accepted.)</li>
     *   <li>{@code enabled}: top-level on/off switch for the placement.</li>
     *   <li>{@code view_event}, {@code click_event}: analytics event names.</li>
     *   <li>{@code carousel}, {@code carousel_slide_interval_seconds},
     *       {@code carousel_circular}, {@code carousel_auto_refresh_enabled}: carousel.</li>
     *   <li>{@code collapsible_anchor}: {@code TOP} | {@code BOTTOM} | {@code NONE}.</li>
     *   <li>{@code bypass_cooldown_check}: interstitial cooldown bypass.</li>
     * </ul>
     *
     * <p>Returns {@code true} if the JSON was applied, {@code false} on parse error or
     * empty input. Errors are swallowed — invalid Remote Config values must not crash
     * the host app.
     */
    public boolean applyJsonOverride(String json) {
        if (json == null || json.trim().isEmpty()) return false;
        try {
            com.google.gson.JsonObject o = com.google.gson.JsonParser.parseString(json).getAsJsonObject();

            // v1.5.17 — primary key is "ad_ids"; "floors" still accepted for back-compat.
            com.google.gson.JsonArray adIdsArr = null;
            if (o.has("ad_ids") && o.get("ad_ids").isJsonArray()) {
                adIdsArr = o.get("ad_ids").getAsJsonArray();
            } else if (o.has("floors") && o.get("floors").isJsonArray()) {
                adIdsArr = o.get("floors").getAsJsonArray();
            }
            if (adIdsArr != null) {
                List<String> ids = parseAdIds(adIdsArr);
                setAdUnitIds(ids);
                if (ids.isEmpty()) {
                    setEnabled(false);
                }
            }
            if (o.has("enabled") && !o.get("enabled").isJsonNull()) {
                setEnabled(o.get("enabled").getAsBoolean());
            }
            if (o.has("view_event") && !o.get("view_event").isJsonNull()) {
                setViewEventName(o.get("view_event").getAsString());
            }
            if (o.has("click_event") && !o.get("click_event").isJsonNull()) {
                setClickEventName(o.get("click_event").getAsString());
            }
            if (o.has("carousel") && !o.get("carousel").isJsonNull()) {
                setCarousel(o.get("carousel").getAsBoolean());
            }
            if (o.has("carousel_slide_interval_seconds") && !o.get("carousel_slide_interval_seconds").isJsonNull()) {
                setCarouselSlideIntervalSeconds(o.get("carousel_slide_interval_seconds").getAsInt());
            }
            if (o.has("carousel_circular") && !o.get("carousel_circular").isJsonNull()) {
                setCarouselCircular(o.get("carousel_circular").getAsBoolean());
            }
            if (o.has("carousel_auto_refresh_enabled") && !o.get("carousel_auto_refresh_enabled").isJsonNull()) {
                setCarouselAutoRefreshEnabled(o.get("carousel_auto_refresh_enabled").getAsBoolean());
            }
            if (o.has("collapsible_anchor") && !o.get("collapsible_anchor").isJsonNull()) {
                setCollapsibleAnchor(parseAnchor(o.get("collapsible_anchor").getAsString()));
            }
            if (o.has("bypass_cooldown_check") && !o.get("bypass_cooldown_check").isJsonNull()) {
                setBypassCooldownCheck(o.get("bypass_cooldown_check").getAsBoolean());
            }
            if (o.has("smart_refresh") && !o.get("smart_refresh").isJsonNull()) {
                setSmartRefresh(o.get("smart_refresh").getAsBoolean());
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * Parse the {@code ad_ids} array: filter out disabled entries and sort by priority.
     * Stable sort — entries with equal priority keep their declaration order.
     */
    private static List<String> parseAdIds(com.google.gson.JsonArray arr) {
        List<AdIdEntry> entries = new ArrayList<>();
        for (com.google.gson.JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            com.google.gson.JsonObject f = el.getAsJsonObject();
            String adId = f.has("ad_id") && !f.get("ad_id").isJsonNull() ? f.get("ad_id").getAsString() : null;
            if (adId == null || adId.isEmpty()) continue;
            boolean enabled = !f.has("is_enabled") || f.get("is_enabled").isJsonNull()
                    || f.get("is_enabled").getAsBoolean();
            if (!enabled) continue;
            entries.add(new AdIdEntry(adId, extractPriority(f)));
        }
        java.util.Collections.sort(entries, (a, b) -> Integer.compare(a.priority, b.priority));
        List<String> ids = new ArrayList<>();
        for (AdIdEntry e : entries) ids.add(e.adId);
        return ids;
    }

    /** Priority can be numeric (used directly) or one of "high"/"medium"/"low". */
    private static int extractPriority(com.google.gson.JsonObject f) {
        if (!f.has("priority") || f.get("priority").isJsonNull()) return Integer.MAX_VALUE;
        com.google.gson.JsonElement p = f.get("priority");
        if (p.isJsonPrimitive()) {
            com.google.gson.JsonPrimitive prim = p.getAsJsonPrimitive();
            if (prim.isNumber()) return prim.getAsInt();
            if (prim.isString()) return rankString(prim.getAsString());
        }
        return Integer.MAX_VALUE;
    }

    private static int rankString(String priority) {
        if (priority == null) return Integer.MAX_VALUE;
        switch (priority.toLowerCase()) {
            case "high":   return 0;
            case "medium": return 1;
            case "low":    return 2;
            default:       return 3;
        }
    }

    private static CollapsibleAnchor parseAnchor(String value) {
        if (value == null) return CollapsibleAnchor.NONE;
        switch (value.trim().toUpperCase()) {
            case "TOP":    return CollapsibleAnchor.TOP;
            case "BOTTOM": return CollapsibleAnchor.BOTTOM;
            default:       return CollapsibleAnchor.NONE;
        }
    }

    private static final class AdIdEntry {
        final String adId;
        final int priority;
        AdIdEntry(String adId, int priority) { this.adId = adId; this.priority = priority; }
    }
}
