package com.adoreapps.ai.ads.manager;

import com.adoreapps.ai.ads.AdoreAdsConfig;
import com.adoreapps.ai.ads.PlacementConfig;
import com.adoreapps.ai.ads.settings.AdUnitsConfig;
import com.adoreapps.ai.ads.settings.AdConstants;
import com.adoreapps.ai.ads.settings.AdSettingsStore;
import com.adoreapps.ai.ads.settings.AdsConfig;
import com.adoreapps.ai.ads.settings.BannerSize;
import com.adoreapps.ai.ads.settings.CollapsibleAnchor;
import com.adoreapps.ai.ads.core.AdsMobileAdsManager;
import com.google.android.gms.ads.AdSize;

import android.app.Activity;
import android.view.View;
import android.widget.FrameLayout;

import com.adoreapps.ai.ads.core.AdsMobileAdsManager;

import com.adoreapps.ai.ads.consent.ConsentManager;
import com.adoreapps.ai.ads.billing.PurchaseManager;
// v1.5.43 — banner preload cache lookup before falling through to waterfall.
import com.adoreapps.ai.ads.manager.AdPreloadManager;
import com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents;
import com.adoreapps.ai.ads.event.AdjustEvents;
import com.adoreapps.ai.ads.event.AdType;
import android.view.ViewGroup;
import androidx.annotation.NonNull;

import com.google.android.gms.ads.AdError;
import com.google.android.gms.ads.AdListener;
import com.google.android.gms.ads.AdRequest;
import com.google.android.gms.ads.AdValue;
import com.google.android.gms.ads.AdView;
import com.google.android.gms.ads.LoadAdError;
import com.google.android.gms.ads.OnPaidEventListener;
import com.google.android.gms.ads.ResponseInfo;
import com.google.android.ads.googlebannerrefresh.AdSource;
import com.google.android.ads.googlebannerrefresh.BannerRefreshConfiguration;
import com.google.android.ads.googlebannerrefresh.BannerRefreshView;

import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class BannerAdManager {

    // v1.5.6 — concurrent maps; managers are singletons accessed from load callbacks + UI
    private final Map<String, AdUnitsConfig> bannerAdMap = new ConcurrentHashMap<>();
    private final Map<String, BannerSize> bannerSizeMap = new ConcurrentHashMap<>();
    private final Map<String, CollapsibleAnchor> collapsibleAnchorMap = new ConcurrentHashMap<>();
    // v1.5.20 — keep the live PlacementConfig so callers can inspect post-RC state.
    private final Map<String, PlacementConfig> placementConfigMap = new ConcurrentHashMap<>();
    // v1.5.6 — track active AdViews per placement for lifecycle pause/resume/destroy
    private final Map<String, WeakReference<AdView>> activeBannerViews = new ConcurrentHashMap<>();
    private BannerSize defaultBannerSize = BannerSize.ADAPTIVE_LARGE;

    // v1.5.18 — values match Remote Config config-key naming.
    public static final String BANNER_SPLASH = "ad_banner_splash_config";
    public static final String BANNER_EDIT = "ad_banner_edit_config";
    public static final String BANNER_SETTING = "ad_banner_setting_config";

    public BannerAdManager() {

    }

    /**
     * Set the default banner size used for all placements that don't have
     * a per-placement size override.
     */
    public void setDefaultBannerSize(BannerSize size) {
        if (size != null) this.defaultBannerSize = size;
    }

    public BannerSize getDefaultBannerSize() {
        return defaultBannerSize;
    }

    /**
     * Set a banner size for a specific placement. Overrides the default size.
     */
    public void setBannerSize(String placement, BannerSize size) {
        if (placement != null && size != null) {
            bannerSizeMap.put(placement, size);
        }
    }

    public BannerSize getBannerSize(String placement) {
        BannerSize size = bannerSizeMap.get(placement);
        return size != null ? size : defaultBannerSize;
    }

    /**
     * Set the collapsible banner anchor for a placement. Pass
     * {@link CollapsibleAnchor#NONE} (or null) to disable.
     */
    public void setCollapsibleAnchor(String placement, CollapsibleAnchor anchor) {
        if (placement == null) return;
        if (anchor == null || anchor == CollapsibleAnchor.NONE) {
            collapsibleAnchorMap.remove(placement);
        } else {
            collapsibleAnchorMap.put(placement, anchor);
        }
    }

    public CollapsibleAnchor getCollapsibleAnchor(String placement) {
        CollapsibleAnchor a = collapsibleAnchorMap.get(placement);
        return a != null ? a : CollapsibleAnchor.NONE;
    }

    // =========================================================
    // v1.5.6 — LIFECYCLE WIRING (pause/resume/destroy)
    // =========================================================

    /** Locate the AdView nested inside a banner FrameLayout, or null if none. */
    private AdView findAdView(FrameLayout container) {
        if (container == null) return null;
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child instanceof AdView) return (AdView) child;
        }
        return null;
    }

    /**
     * Locate the {@link BannerRefreshView} nested inside a banner FrameLayout, or null
     * if none. Smart-refresh placements wrap the AdView in a BannerRefreshView so the
     * library can drive lifecycle pause/resume/destroy on that wrapper instead.
     * @since 1.5.30
     */
    private BannerRefreshView findRefreshView(FrameLayout container) {
        if (container == null) return null;
        for (int i = 0; i < container.getChildCount(); i++) {
            View child = container.getChildAt(i);
            if (child instanceof BannerRefreshView) return (BannerRefreshView) child;
        }
        return null;
    }

    /**
     * Bind a banner placement to a {@link LifecycleOwner} (Activity / Fragment).
     * Automatically calls {@code pause()} on STOP, {@code resume()} on START, and
     * {@code destroy()} on DESTROY — preventing memory leaks and invalid impressions
     * from offscreen banners. Works for both the legacy {@link AdView} path and the
     * smart-refresh {@link BannerRefreshView} wrapper.
     *
     * <p>Call this once after {@link #loadAndShowBannerAd} for each
     * banner-hosting screen.
     */
    public void bindLifecycle(LifecycleOwner owner, String placement, FrameLayout bannerAdView) {
        if (owner == null || placement == null || bannerAdView == null) return;
        final WeakReference<FrameLayout> containerRef = new WeakReference<>(bannerAdView);
        final String key = placement;
        owner.getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override public void onStart(LifecycleOwner o) {
                FrameLayout c = containerRef.get();
                BannerRefreshView rv = findRefreshView(c);
                if (rv != null) { rv.resume(); return; }
                AdView v = findAdView(c);
                if (v != null) v.resume();
            }
            @Override public void onStop(LifecycleOwner o) {
                FrameLayout c = containerRef.get();
                BannerRefreshView rv = findRefreshView(c);
                if (rv != null) { rv.pause(); return; }
                AdView v = findAdView(c);
                if (v != null) v.pause();
            }
            @Override public void onDestroy(LifecycleOwner o) {
                FrameLayout c = containerRef.get();
                BannerRefreshView rv = findRefreshView(c);
                if (rv != null) {
                    rv.destroy();
                    if (c != null) c.removeView(rv);
                } else {
                    AdView v = findAdView(c);
                    if (v != null) {
                        v.destroy();
                        if (c != null) c.removeView(v);
                    }
                }
                activeBannerViews.remove(key);
                o.getLifecycle().removeObserver(this);
            }
        });
        AdView existing = findAdView(bannerAdView);
        if (existing != null) {
            activeBannerViews.put(placement, new WeakReference<>(existing));
        }
    }

    /** Pause all tracked banner AdViews (call from Activity.onPause for non-lifecycle hosts). */
    public void pauseAll() {
        for (WeakReference<AdView> ref : activeBannerViews.values()) {
            AdView v = ref.get();
            if (v != null) v.pause();
        }
    }

    /** Resume all tracked banner AdViews. */
    public void resumeAll() {
        for (WeakReference<AdView> ref : activeBannerViews.values()) {
            AdView v = ref.get();
            if (v != null) v.resume();
        }
    }

    /** Destroy all tracked banner AdViews and clear the registry. */
    public void destroyAll() {
        for (WeakReference<AdView> ref : activeBannerViews.values()) {
            AdView v = ref.get();
            if (v != null) v.destroy();
        }
        activeBannerViews.clear();
    }

    private static volatile BannerAdManager instance;
    public static synchronized BannerAdManager getInstance() {
        if (instance == null) {
            instance = new BannerAdManager();
        }
        return instance;
    }
    // =========================================================
    // RUNTIME PLACEMENT MANAGEMENT
    // =========================================================

    /**
     * Add or replace a single banner ad placement at runtime.
     */
    public void addPlacement(String key, PlacementConfig config) {
        if (key == null || config == null) return;
        // Always retain the live PlacementConfig so getPlacementConfig() reflects
        // the post-RC state — even when the placement is currently disabled (in
        // which case we still don't register the AdUnits map below).
        placementConfigMap.put(key, config);
        if (config.isEnabled() && !config.getAdUnitIds().isEmpty()) {
            bannerAdMap.put(key, new AdUnitsConfig(
                    config.getAdUnitIds(),
                    config.getViewEventName(),
                    config.getClickEventName()
            ));
            setCollapsibleAnchor(key, config.getCollapsibleAnchor());
        }
    }

    /**
     * Remove a banner ad placement.
     */
    public void removePlacement(String key) {
        if (key != null) {
            bannerAdMap.remove(key);
            placementConfigMap.remove(key);
        }
    }

    /**
     * Check if a placement is registered.
     */
    public boolean hasPlacement(String key) {
        return bannerAdMap.containsKey(key);
    }

    /**
     * Returns the live {@link PlacementConfig} for the given placement key — the
     * same instance the manager uses internally, with any Remote Config override
     * already applied. Returns {@code null} if not registered.
     * @since 1.5.20
     */
    public PlacementConfig getPlacementConfig(String key) {
        return key == null ? null : placementConfigMap.get(key);
    }

    // =========================================================
    // LEGACY POPULATE (from AdSettingsStore)
    // =========================================================

    public void populateAdUnitMap(Activity activity) {
        AdSettingsStore settings = AdSettingsStore.getInstance(activity);

        // SPLASH
        List<String> splashAds = new ArrayList<>();

        if (!settings.getBoolean("splash_banner_change")) {
            if (settings.getBoolean("show_101_spl_a_banner_high_new"))
                splashAds.add(AdsConfig.banner_splash_1);
            if (settings.getBoolean("show_101_spl_a_banner_new"))
                splashAds.add(AdsConfig.banner_splash_2);
        }

        bannerAdMap.put(BANNER_SPLASH, new AdUnitsConfig(splashAds, "splash_ad_banner_view", "splash_ad_banner_click"));

        List<String> editAds = new ArrayList<>();
            if (settings.getBoolean("show_701_banner_edit"))
                editAds.add(AdsConfig.banner_edit_701);

        bannerAdMap.put(BANNER_EDIT, new AdUnitsConfig(editAds, "edit_ad_banner_view", "edit_ad_banner_click"));


        List<String> settingAds = new ArrayList<>();
        if (settings.getBoolean("show_406_banner_setting"))
            settingAds.add(AdsConfig.banner_setting_406);

        bannerAdMap.put(BANNER_SETTING, new AdUnitsConfig(settingAds, "setting_ad_banner_view", "setting_ad_banner_click"));


    }

    /**
     * Populate banner placements from AdoreAdsConfig (builder-based).
     */
    public void populateFromConfig(AdoreAdsConfig config) {
        bannerAdMap.clear();
        collapsibleAnchorMap.clear();
        placementConfigMap.clear();
        for (java.util.Map.Entry<String, PlacementConfig> entry : config.getBannerPlacements().entrySet()) {
            PlacementConfig pc = entry.getValue();
            // Retain every registered PlacementConfig regardless of enabled state so
            // getPlacementConfig() can report the current post-RC condition.
            placementConfigMap.put(entry.getKey(), pc);
            if (pc.isEnabled() && !pc.getAdUnitIds().isEmpty()) {
                bannerAdMap.put(entry.getKey(), new AdUnitsConfig(
                        pc.getAdUnitIds(),
                        pc.getViewEventName(),
                        pc.getClickEventName()
                ));
                setCollapsibleAnchor(entry.getKey(), pc.getCollapsibleAnchor());
            }
        }
    }

    public void loadAndShowBannerAd(Activity activity, String placement, FrameLayout bannerAdView) {
        loadAndShowBannerAd(activity, placement, bannerAdView, getBannerSize(placement), null);
    }

    public void loadAndShowBannerAd(Activity activity, String placement,
                                     FrameLayout bannerAdView, BannerSize size) {
        loadAndShowBannerAd(activity, placement, bannerAdView, size, null);
    }

    /**
     * Load and show a banner ad with a specific size and a completion
     * callback. The callback's {@code onAdLoaded()} fires when any unit in the
     * waterfall succeeds; {@code onAdFailedToLoad(...)} fires once when every
     * unit has failed OR the load is blocked (premium / no consent / no units).
     * Apps typically use this to hide a sibling shimmer placeholder.
     */
    public void loadAndShowBannerAd(Activity activity, String placement,
                                     FrameLayout bannerAdView, BannerSize size,
                                     final com.adoreapps.ai.ads.AdCallback callback) {
        if (PurchaseManager.getInstance().isPurchased()) {
            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logShowBlocked(
                    activity, placement, com.adoreapps.ai.ads.event.AdType.BANNER, "premium");
            bannerAdView.setVisibility(View.GONE);
            if (callback != null) {
                callback.onAdFailedToLoad(
                        new com.adoreapps.ai.ads.wrapper.ApAdError(null));
            }
            return;
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logShowBlocked(
                    activity, placement, com.adoreapps.ai.ads.event.AdType.BANNER, "no_consent");
            bannerAdView.setVisibility(View.GONE);
            if (callback != null) {
                callback.onAdFailedToLoad(
                        new com.adoreapps.ai.ads.wrapper.ApAdError(null));
            }
            return;
        }
        AdUnitsConfig bannerAdConfig = bannerAdMap.get(placement);
        List<String> bannerAdIds = new ArrayList<>();
        if (bannerAdConfig != null) {
            bannerAdIds.addAll(bannerAdConfig.adUnitIds);
        }
        // Append default banner as last fallback if enabled
        if (AdSettingsStore.getInstance(activity).getBoolean("fallback_default_banner", true)) {
            String defaultId = AdsMobileAdsManager.getInstance().isUseTestAdIds()
                    ? AdConstants.TEST_BANNER_AD_ID : AdsConfig.bannerDefaultId;
            if (!bannerAdIds.contains(defaultId)) {
                bannerAdIds.add(defaultId);
            }
        }
        if (!bannerAdIds.isEmpty()) {
            // Fire request event
            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logRequest(activity,
                    placement, bannerAdIds.get(0), com.adoreapps.ai.ads.event.AdType.BANNER);

            BannerSize finalSize = size != null ? size : defaultBannerSize;
            CollapsibleAnchor anchor = getCollapsibleAnchor(placement);

            // v1.5.34 — Size guard: collapsible banner format is NOT compatible
            // with `getLargeAnchoredAdaptiveBannerAdSize` per AdMob docs
            // (https://developers.google.com/ad-manager/mobile-ads-sdk/android/banner/collapsible#limitations).
            // If a caller doesn't pass a size and the library default is
            // ADAPTIVE_LARGE, the collapsible request silently fails to serve.
            // Downgrade to the standard anchored adaptive size and log a warning.
            if (anchor != CollapsibleAnchor.NONE && finalSize == BannerSize.ADAPTIVE_LARGE) {
                android.util.Log.w("BannerAdManager",
                        "Placement '" + placement + "' is collapsible but size="
                      + finalSize + " — AdMob does not serve collapsible for large "
                      + "anchored adaptive banners. Downgrading to BannerSize.ADAPTIVE.");
                finalSize = BannerSize.ADAPTIVE;
            }

            AdSize adSize = finalSize.toAdSize(activity);
            final long loadStart = System.currentTimeMillis();
            final String firstId = bannerAdIds.get(0);

            // v1.5.30 — Smart-refresh branch (BannerRefreshView). When a placement
            // opts in via PlacementConfig.smartRefresh / `smart_refresh: true`,
            // build the Google BannerRefreshView wrapper around an AdView and let
            // it drive adaptive refresh, ads-buffer preload, and viewability-aware
            // timing. The legacy AdView path below stays the default for everyone
            // else. Test ad IDs are still honored via AdsMobileAdsManager.
            PlacementConfig pc = placementConfigMap.get(placement);
            if (pc != null && pc.isSmartRefresh()) {
                // v1.5.33 — Guard rail: collapsible + auto-refresh is explicitly
                // discouraged by AdMob (every refresh would re-show the expanded
                // overlay, hurting UX and potentially flagging the placement).
                // Drop the collapsible request on smart-refresh placements and
                // log a warning so the JSON / Remote Config can be cleaned up.
                if (anchor != null && anchor != CollapsibleAnchor.NONE) {
                    android.util.Log.w("BannerAdManager",
                            "Placement '" + placement + "' has both smart_refresh=true "
                          + "and collapsible_anchor=" + anchor.name()
                          + " — dropping collapsible (AdMob discourages collapsible on "
                          + "every auto-refresh). Remove collapsible_anchor to silence.");
                    anchor = CollapsibleAnchor.NONE;
                }
                // v1.5.45 — smart-refresh preload cache check. If preloadSmartRefreshBanner
                // was called earlier (typically from Home's preloadAds), reuse that
                // pre-warmed BannerRefreshView instead of creating + loading a new one.
                SmartRefreshHolder cached = smartRefreshCache.remove(placement);
                if (cached != null) {
                    Activity host = cached.hostActivity.get();
                    boolean hostAlive = host != null && !host.isFinishing() && !host.isDestroyed();
                    // v1.5.46 — size sanity check: if the cached BannerRefreshView
                    // was built for a different AdSize than what the consume site
                    // requests, the served banner would render at the wrong height
                    // and clip/overflow the container. Invalidate the cache and
                    // fall through to a fresh load with the correct size.
                    AdSize cachedSize = cached.view.getAdSize();
                    boolean sizeMatches = cachedSize != null && cachedSize.equals(adSize);
                    if (hostAlive && sizeMatches) {
                        attachPreloadedSmartRefresh(activity, placement,
                                bannerAdView, cached, callback);
                        return;
                    } else {
                        if (!sizeMatches) {
                            android.util.Log.w("BannerAdManager",
                                    "Smart-refresh preload cache size mismatch for "
                                  + placement + ": cached=" + cachedSize
                                  + " requested=" + adSize
                                  + " — destroying and reloading. Set "
                                  + "BannerAdManager.setBannerSize(" + placement
                                  + ", ...) before preload to keep them in sync.");
                        }
                        destroySmartRefreshHolder(cached);
                    }
                }

                // v1.5.44 — smart-refresh forwards the caller's callback to the
                // BannerRefreshView's AdListener so it fires on the FIRST real load
                // outcome (success or failure), not synchronously. v1.5.42's sync
                // firing was wrong: it hid the shimmer immediately while the actual
                // load was still in flight and could fail with infinite retries.
                loadAndShowWithSmartRefresh(activity, placement, bannerAdView,
                        bannerAdIds, adSize, anchor, callback);
                return;
            }

            // v1.5.43 — preload cache check. If AdPreloadManager has a pre-warmed
            // AdView for this placement (e.g. seeded from Home before the user
            // navigated here), reuse it instead of firing a cold network request.
            // Attach is instant — no shimmer wait, no Facebook-mediation roundtrip.
            AdView preloaded = AdPreloadManager.getInstance().pollBanner(placement);
            if (preloaded != null) {
                attachPreloadedBanner(activity, placement, bannerAdView, preloaded, callback);
                return;
            }

            // v1.5.42 — pass the caller's callback through so the final waterfall
            // outcome (success or terminal failure) reaches the app. Lets the app
            // hide a sibling ShimmerFrameLayout regardless of which floor resolves.
            AdsMobileAdsManager.getInstance().loadAlternateBanner(
                    activity,
                    bannerAdIds,
                    bannerAdView,
                    adSize,
                    anchor.value(),
                    callback
            );
        } else {
            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logShowBlocked(activity,
                    placement, com.adoreapps.ai.ads.event.AdType.BANNER, "no_ad_units");
            bannerAdView.setVisibility(View.GONE);
            if (callback != null) {
                callback.onAdFailedToLoad(
                        new com.adoreapps.ai.ads.wrapper.ApAdError(null));
            }
        }
    }

    // =========================================================
    // v1.5.43 — PRELOADED BANNER ATTACH HELPER
    // =========================================================

    /**
     * Attach a pre-warmed {@link AdView} returned by
     * {@link AdPreloadManager#pollBanner(String)} into the supplied container.
     *
     * <p>Wires fresh impression / click / paid-event analytics so the
     * consume-time placement gets its own attribution, detaches the view
     * from any prior parent, and fires {@code callback.onAdLoaded()}
     * synchronously since the ad is already loaded.
     */
    private void attachPreloadedBanner(final Activity activity,
                                        final String placement,
                                        final FrameLayout adContainer,
                                        final AdView preloaded,
                                        final com.adoreapps.ai.ads.AdCallback callback) {
        try {
            // Detach from any previous parent — the AdView may have been used
            // briefly elsewhere or been left attached during preload (it isn't,
            // but defensive removal is cheap and avoids "specified child
            // already has a parent" IllegalStateException).
            ViewGroup parent = (ViewGroup) preloaded.getParent();
            if (parent != null) {
                parent.removeView(preloaded);
            }

            // Re-wire analytics on the AdView so impression/click/paid events
            // get attributed to the placement currently being shown rather than
            // to whatever placement seeded the preload (typically the same key,
            // but be explicit).
            final String adUnitId = preloaded.getAdUnitId();
            preloaded.setAdListener(new AdListener() {
                @Override
                public void onAdImpression() {
                    super.onAdImpression();
                    FirebaseAnalyticsEvents.getInstance().logAdImpressionValue(
                            activity, adUnitId,
                            FirebaseAnalyticsEvents.AD_PLATFORM_ADMOB,
                            AdType.BANNER);
                }

                @Override
                public void onAdClicked() {
                    super.onAdClicked();
                    FirebaseAnalyticsEvents.getInstance().logClickAdsEvent(
                            activity, adUnitId);
                }
            });
            preloaded.setOnPaidEventListener(new OnPaidEventListener() {
                @Override
                public void onPaidEvent(@NonNull AdValue adValue) {
                    AdjustEvents.getInstance().pushTrackEventAdmob(adValue);
                    FirebaseAnalyticsEvents.getInstance().logPaidAdImpression(
                            activity, adValue, adUnitId,
                            preloaded.getResponseInfo(), AdType.BANNER);
                }
            });

            adContainer.removeAllViews();
            adContainer.setVisibility(View.VISIBLE);
            adContainer.addView(preloaded);
            activeBannerViews.put(placement, new WeakReference<>(preloaded));

            android.util.Log.i("BannerAdManager",
                    "Preload cache HIT for " + placement + " (unit=" + adUnitId + ")");

            if (callback != null) {
                callback.onAdLoaded();
            }
        } catch (Exception e) {
            // Anything goes wrong during attach (very unlikely): fall back to
            // a fresh load so the user still gets an ad.
            android.util.Log.w("BannerAdManager",
                    "Preload attach failed for " + placement + ", falling back to fresh load: "
                  + e.getMessage());
            try { preloaded.destroy(); } catch (Throwable ignored) {}
            // Re-enter the cold load path. Resolve the placement's units again.
            AdUnitsConfig cfg = bannerAdMap.get(placement);
            java.util.List<String> ids = (cfg != null)
                    ? new java.util.ArrayList<>(cfg.adUnitIds) : new java.util.ArrayList<String>();
            AdsMobileAdsManager.getInstance().loadAlternateBanner(
                    activity, ids, adContainer,
                    getBannerSize(placement).toAdSize(activity),
                    getCollapsibleAnchor(placement).value(),
                    callback);
        }
    }

    // =========================================================
    // v1.5.30 — SMART REFRESH (Google BannerRefreshView wrapper)
    // =========================================================

    /**
     * Cached BannerRefreshConfiguration shared across smart-refresh placements.
     * Defaults are tuned to the per-ad-source minimums Google publishes in the
     * "Refresh rate guidelines" section of the GoogleBannerRefresh docs — apps
     * using these defaults stay compliant out of the box. Buffer = 3,
     * fallback = 60s (well above the 10s floor for unspecified sources).
     *
     * <p>Apps can override via {@link #setSmartRefreshConfiguration} once at
     * init time before the first banner load.
     */
    private BannerRefreshConfiguration smartRefreshConfig = buildDefaultSmartRefreshConfig();

    /**
     * Build the library's default {@link BannerRefreshConfiguration}. Per-source
     * rates here are the minimums Google's docs publish (or 30s for sources with
     * "no recommendation specified" — comfortably above the 10s global floor).
     * Sources not listed fall back to {@code defaultRefreshRateInSeconds}.
     */
    private static BannerRefreshConfiguration buildDefaultSmartRefreshConfig() {
        java.util.Map<String, Integer> rates = new java.util.HashMap<>();
        // Published minimums — must comply or risk policy flag.
        rates.put(AdSource.ADMOB_NETWORK, 30);
        rates.put(AdSource.APPLOVIN, 30);
        rates.put(AdSource.APPLOVIN_BIDDING, 30);
        rates.put(AdSource.INMOBI, 30);
        rates.put(AdSource.INMOBI_BIDDING, 30);
        rates.put(AdSource.DT_EXCHANGE, 30);
        rates.put(AdSource.DT_EXCHANGE_BIDDING, 30);
        rates.put(AdSource.CHARTBOOST, 30);
        rates.put(AdSource.PUBMATIC_OPENWRAP, 30);
        rates.put(AdSource.PUBMATIC_OPENWRAP_BIDDING, 30);
        // No-recommendation sources — match the 30s floor used above so all
        // configured networks share a single refresh cadence by default.
        rates.put(AdSource.META_AUDIENCE_NETWORK, 30);
        rates.put(AdSource.META_AUDIENCE_NETWORK_BIDDING, 30);
        rates.put(AdSource.UNITY_ADS, 30);
        rates.put(AdSource.UNITY_ADS_BIDDING, 30);
        rates.put(AdSource.MINTEGRAL, 30);
        rates.put(AdSource.MINTEGRAL_BIDDING, 30);
        rates.put(AdSource.PANGLE, 30);
        rates.put(AdSource.PANGLE_BIDDING, 30);
        rates.put(AdSource.IRONSOURCE, 30);
        rates.put(AdSource.IRONSOURCE_ADS_BIDDING, 30);
        rates.put(AdSource.LIFTOFF_MONETIZE, 30);
        rates.put(AdSource.LIFTOFF_MONETIZE_BIDDING, 30);
        return new BannerRefreshConfiguration.Builder()
                .setAdsBufferSize(3)
                .setDefaultRefreshRateInSeconds(60)
                .setAdSourceRefreshRatesInSeconds(rates)
                .build();
    }

    /**
     * Override the default {@link BannerRefreshConfiguration} used by all
     * smart-refresh banner placements. Call once at app init, before banners
     * load. Pass {@code null} to reset to defaults.
     * @since 1.5.30
     */
    public void setSmartRefreshConfiguration(BannerRefreshConfiguration cfg) {
        this.smartRefreshConfig = cfg != null
                ? cfg
                : new BannerRefreshConfiguration.Builder().build();
    }

    public BannerRefreshConfiguration getSmartRefreshConfiguration() {
        return smartRefreshConfig;
    }

    // =========================================================
    // v1.5.45 — SMART-REFRESH PRELOAD
    // =========================================================
    //
    // Pre-warms a BannerRefreshView on a long-lived host activity (typically
    // Home) so smart-refresh placements get instant first paint on the
    // destination screen (Edit / Settings / etc) just like regular banners do
    // via AdPreloadManager.startBanner.
    //
    // Mechanism:
    //   1. preloadSmartRefreshBanner(homeActivity, placement) creates a
    //      BannerRefreshView with full analytics + listeners wired, calls
    //      load(...) without attaching to any visible parent. Stored in
    //      smartRefreshCache keyed by placement.
    //   2. loadAndShowBannerAd(destActivity, placement, container, ...)
    //      hits the cache, attaches the pre-warmed BannerRefreshView to the
    //      destination container, replays the terminal load outcome on the
    //      caller's AdCallback.
    //   3. BannerRefreshView continues its refresh cycle in the destination
    //      container — auto-refresh tick interval starts from attach time,
    //      not from load time, so the user gets the full refresh budget.
    //
    // Trade-off: the BannerRefreshView holds onto the Activity context of the
    // preload site (Home). If Home is destroyed before consume, the
    // pre-warmed view is invalidated and a fresh smart-refresh load runs at
    // consume time. Same caveat as the regular banner preload path.
    //
    /** Late-binding state for a pre-warmed smart-refresh banner. */
    private static final class SmartRefreshHolder {
        final BannerRefreshView view;
        final java.util.concurrent.atomic.AtomicBoolean terminalFired =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        // null = still loading; Boolean.TRUE = first load succeeded;
        // Boolean.FALSE = first load failed (error stored in firstFailure).
        volatile Boolean outcome = null;
        volatile LoadAdError firstFailure;
        // The Activity that created the BannerRefreshView. Smart-refresh view
        // holds an Activity context reference internally; we keep a weak ref
        // here so we can invalidate the cache when the host finishes.
        final java.lang.ref.WeakReference<Activity> hostActivity;
        // The currently-bound consume-time callback. Null when no consumer
        // has claimed this preloaded view yet; set in attachPreloadedSmartRefresh.
        volatile com.adoreapps.ai.ads.AdCallback consumeCallback;

        SmartRefreshHolder(BannerRefreshView v, Activity host) {
            this.view = v;
            this.hostActivity = new java.lang.ref.WeakReference<>(host);
        }
    }

    private final Map<String, SmartRefreshHolder> smartRefreshCache = new ConcurrentHashMap<>();

    /**
     * Preload the smart-refresh banner for {@code placement} on the given
     * {@code activity}. Call from a long-lived host (typically Home's
     * {@code preloadAds()}) so the destination screen renders with no
     * shimmer wait.
     *
     * <p>No-op if:
     * <ul>
     *   <li>placement is unregistered or disabled</li>
     *   <li>placement has {@code smart_refresh: false} (use
     *       {@link AdPreloadManager#startBanner} for those)</li>
     *   <li>already preloaded and not yet consumed</li>
     * </ul>
     *
     * <p>Returns immediately; the load happens in the background. Apps can
     * observe completion by passing a {@link com.adoreapps.ai.ads.AdCallback}
     * to the subsequent {@link #loadAndShowBannerAd} call.
     */
    public void preloadSmartRefreshBanner(Activity activity, String placement) {
        if (activity == null || placement == null) return;
        if (PurchaseManager.getInstance().isPurchased()) return;

        PlacementConfig pc = placementConfigMap.get(placement);
        if (pc == null || !pc.isEnabled() || !pc.isSmartRefresh()) return;

        AdUnitsConfig cfg = bannerAdMap.get(placement);
        if (cfg == null || cfg.adUnitIds.isEmpty()) return;

        // Already cached? Skip — avoids duplicate ad requests.
        SmartRefreshHolder existing = smartRefreshCache.get(placement);
        if (existing != null) {
            Activity host = existing.hostActivity.get();
            if (host != null && !host.isFinishing() && !host.isDestroyed()) {
                android.util.Log.d("BannerAdManager",
                        "preloadSmartRefreshBanner: cache hit for " + placement
                      + ", skipping duplicate preload");
                return;
            }
            // Stale entry — purge and re-create below.
            destroySmartRefreshHolder(existing);
            smartRefreshCache.remove(placement);
        }

        // Resolve size + anchor the same way loadAndShowBannerAd does.
        BannerSize sizeEnum = getBannerSize(placement);
        if (sizeEnum == null) sizeEnum = defaultBannerSize;
        CollapsibleAnchor anchor = getCollapsibleAnchor(placement);
        if (anchor == null) anchor = CollapsibleAnchor.NONE;
        // Smart-refresh dropped collapsible (see v1.5.33 guard rail); mirror here.
        anchor = CollapsibleAnchor.NONE;
        // ADAPTIVE_LARGE not served on collapsible, but anchor is NONE here so
        // we keep ADAPTIVE_LARGE if the placement asked for it.
        AdSize adSize = sizeEnum.toAdSize(activity);

        String adUnitId = AdsMobileAdsManager.getInstance().isUseTestAdIds()
                ? AdConstants.TEST_BANNER_AD_ID
                : cfg.adUnitIds.get(0);

        android.util.Log.i("BannerAdManager",
                "preloadSmartRefreshBanner: warming " + placement
              + " (unit=" + adUnitId + ", size=" + sizeEnum + ")");

        SmartRefreshHolder holder = buildSmartRefreshHolder(
                activity, placement, adUnitId, adSize);
        smartRefreshCache.put(placement, holder);
    }

    /**
     * Factory that creates a fully-configured {@link BannerRefreshView},
     * wires analytics + late-binding callback dispatch, and triggers
     * {@code load(...)}. The returned holder is NOT attached to any parent —
     * the caller must attach it before display.
     */
    private SmartRefreshHolder buildSmartRefreshHolder(final Activity activity,
                                                        final String placement,
                                                        final String adUnitId,
                                                        final AdSize adSize) {
        AdRequest.Builder requestBuilder = new AdRequest.Builder();
        // No collapsible on smart-refresh (already coerced to NONE upstream).

        final BannerRefreshView refreshView = new BannerRefreshView(activity);
        refreshView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        refreshView.setAdSize(adSize);
        refreshView.setAdUnitId(adUnitId);
        refreshView.setConfiguration(smartRefreshConfig);

        final SmartRefreshHolder holder = new SmartRefreshHolder(refreshView, activity);

        refreshView.setAdListener(new AdListener() {
            @Override
            public void onAdLoaded() {
                holder.outcome = Boolean.TRUE;
                com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logImpression(
                        activity, placement, adUnitId,
                        com.adoreapps.ai.ads.event.AdType.BANNER);
                // Fire terminal callback at most once. If the consumer
                // already attached this view, fire now. If consumer attaches
                // later, attachPreloadedSmartRefresh replays this outcome.
                com.adoreapps.ai.ads.AdCallback cb = holder.consumeCallback;
                if (cb != null && holder.terminalFired.compareAndSet(false, true)) {
                    cb.onAdLoaded();
                }
            }
            @Override
            public void onAdFailedToLoad(@NonNull LoadAdError error) {
                holder.outcome = Boolean.FALSE;
                holder.firstFailure = error;
                com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logAdEvent(
                        "ad_load_failed",
                        com.adoreapps.ai.ads.event.AdType.BANNER.name(),
                        adUnitId);
                com.adoreapps.ai.ads.AdCallback cb = holder.consumeCallback;
                if (cb != null && holder.terminalFired.compareAndSet(false, true)) {
                    cb.onAdFailedToLoad(
                            new com.adoreapps.ai.ads.wrapper.ApAdError(error));
                }
            }
            @Override
            public void onAdClicked() {
                com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logClick(
                        activity, placement, adUnitId,
                        com.adoreapps.ai.ads.event.AdType.BANNER);
            }
        });

        refreshView.setOnPaidEventListener(new OnPaidEventListener() {
            @Override
            public void onPaidEvent(@NonNull AdValue adValue) {
                ResponseInfo info = refreshView.getResponseInfo();
                if (info != null) {
                    try {
                        com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance()
                                .logPaidAdImpression(activity, adValue, adUnitId, info,
                                        com.adoreapps.ai.ads.event.AdType.BANNER);
                    } catch (Exception ignored) {}
                }
            }
        });

        refreshView.load(requestBuilder);
        return holder;
    }

    /**
     * Attach a pre-warmed smart-refresh banner into the supplied container
     * and replay its current load outcome on the caller's callback.
     *
     * <p>If the load is still in flight, the callback fires later from the
     * AdListener inside the holder (no double-fire — terminalFired guards).
     */
    private void attachPreloadedSmartRefresh(final Activity activity,
                                              final String placement,
                                              final FrameLayout container,
                                              final SmartRefreshHolder holder,
                                              final com.adoreapps.ai.ads.AdCallback callback) {
        try {
            BannerRefreshView refreshView = holder.view;
            // Detach from any prior parent before re-attaching.
            ViewGroup parent = (ViewGroup) refreshView.getParent();
            if (parent != null) parent.removeView(refreshView);

            container.removeAllViews();
            container.setVisibility(View.VISIBLE);
            container.addView(refreshView);

            // Bind consumer's callback. If load already resolved, fire now
            // (replay state). Otherwise the holder's AdListener will fire it
            // when load resolves.
            holder.consumeCallback = callback;
            if (callback != null) {
                if (holder.outcome == Boolean.TRUE
                        && holder.terminalFired.compareAndSet(false, true)) {
                    callback.onAdLoaded();
                } else if (holder.outcome == Boolean.FALSE
                        && holder.terminalFired.compareAndSet(false, true)) {
                    callback.onAdFailedToLoad(
                            new com.adoreapps.ai.ads.wrapper.ApAdError(
                                    holder.firstFailure));
                }
            }

            android.util.Log.i("BannerAdManager",
                    "Smart-refresh preload cache HIT for " + placement
                  + " (outcome=" + (holder.outcome == null ? "pending"
                                  : holder.outcome ? "loaded" : "failed") + ")");
        } catch (Exception e) {
            android.util.Log.w("BannerAdManager",
                    "Smart-refresh preload attach failed for " + placement
                  + ", falling back to fresh load: " + e.getMessage());
            destroySmartRefreshHolder(holder);
            // Fresh fallback — recurse into the standard smart-refresh path.
            AdUnitsConfig cfg = bannerAdMap.get(placement);
            java.util.List<String> ids = (cfg != null)
                    ? new java.util.ArrayList<>(cfg.adUnitIds)
                    : new java.util.ArrayList<String>();
            BannerSize sizeEnum = getBannerSize(placement);
            if (sizeEnum == null) sizeEnum = defaultBannerSize;
            loadAndShowWithSmartRefresh(activity, placement, container, ids,
                    sizeEnum.toAdSize(activity), CollapsibleAnchor.NONE, callback);
        }
    }

    private static void destroySmartRefreshHolder(SmartRefreshHolder holder) {
        if (holder == null || holder.view == null) return;
        try {
            ViewGroup p = (ViewGroup) holder.view.getParent();
            if (p != null) p.removeView(holder.view);
            holder.view.destroy();
        } catch (Throwable ignored) {}
    }

    /**
     * Smart-refresh load path. Wraps an AdView inside a {@link BannerRefreshView}
     * so Google's refresh module can drive adaptive refresh rate, ads-buffer
     * preload, and viewability-aware timing. The legacy AdView/loadAlternateBanner
     * path stays the default for placements that don't opt in.
     *
     * <p>Limitations vs the legacy path:
     * <ul>
     *   <li>BannerRefreshView accepts a single ad unit ID — uses the first/highest
     *       priority floor. Subsequent floors are NOT walked through on failure
     *       (the refresh module handles its own retry+backoff internally).</li>
     *   <li>The default-fallback banner ID is appended only if it's the single
     *       configured floor (i.e. placement had no other floors).</li>
     *   <li>Collapsible banner format is INCOMPATIBLE with client-side
     *       auto-refresh per AdMob's docs ("subsequent ad refreshes won't request
     *       collapsible banner ads"). The caller-side guard in
     *       {@link #loadAndShowBannerAd} drops the collapsible network extra
     *       before reaching this method on smart-refresh placements.</li>
     *   <li>Mediation: per AdMob docs, collapsible banners are only available
     *       for Google demand. Ads served through mediation render as standard
     *       non-collapsible banners regardless of the collapsible network extra.</li>
     * </ul>
     */
    private void loadAndShowWithSmartRefresh(Activity activity, String placement,
                                             FrameLayout bannerAdView,
                                             List<String> bannerAdIds,
                                             AdSize adSize,
                                             CollapsibleAnchor anchor,
                                             final com.adoreapps.ai.ads.AdCallback callback) {
        // BannerRefreshView only takes one ad unit ID — pick the top floor.
        String adUnitId;
        if (AdsMobileAdsManager.getInstance().isUseTestAdIds()) {
            // Test ad ID parity with the legacy path so debug builds always
            // hit a known-good unit even if the JSON list has only prod IDs.
            adUnitId = AdConstants.TEST_BANNER_AD_ID;
        } else {
            adUnitId = bannerAdIds.get(0);
        }

        // Build an AdRequest.Builder mirroring AdsMobileAdsManager#getAdRequest:
        // attach the AdMob collapsible network extras when the placement has a
        // BOTTOM/TOP anchor configured. BannerRefreshView's load(...) takes a
        // builder (not a built request), so we construct it inline here.
        AdRequest.Builder requestBuilder = new AdRequest.Builder();
        if (anchor != null && anchor != CollapsibleAnchor.NONE) {
            android.os.Bundle extras = new android.os.Bundle();
            extras.putString("collapsible", anchor.value());
            requestBuilder.addNetworkExtrasBundle(
                    com.google.ads.mediation.admob.AdMobAdapter.class, extras);
        }

        final Activity ctx = activity;
        final String pKey = placement;
        final String firstId = adUnitId;
        final FrameLayout container = bannerAdView;

        final BannerRefreshView refreshView = new BannerRefreshView(activity);
        refreshView.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT));
        refreshView.setAdSize(adSize);
        refreshView.setAdUnitId(adUnitId);
        refreshView.setConfiguration(smartRefreshConfig);

        // Per-refresh analytics: fire impression + click events on EVERY ad in
        // the refresh cycle (not just the first load). This is one of the wins
        // over the legacy AdView path — every refreshed impression is counted.
        // Tracks first-load so we only remove shimmer once. AdMob fires onAdLoaded
        // for every refresh tick — we only need the placeholder cleanup on the
        // first one. AtomicBoolean keeps this thread-safe across refresh callbacks.
        final java.util.concurrent.atomic.AtomicBoolean shimmerCleared =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        // v1.5.44 — terminal callback fires AT MOST ONCE: on the first real
        // load outcome (success OR failure). Subsequent refresh ticks
        // (whether they succeed or fail) do not re-notify the caller because
        // the app has already had its chance to hide the shimmer / show
        // fallback UI. This matches the legacy waterfall callback contract.
        final java.util.concurrent.atomic.AtomicBoolean terminalFired =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        refreshView.setAdListener(new AdListener() {
            @Override
            public void onAdLoaded() {
                // Mirror the legacy loadBanner path: on first successful load,
                // remove any sibling views in the container (typically the
                // layout_banner_control shimmer include from the app layout) so
                // the loaded banner is the only thing rendered. We DO NOT call
                // removeAllViews() — that would detach the BannerRefreshView
                // itself and trigger its auto-destroy via onDetachedFromWindow.
                if (shimmerCleared.compareAndSet(false, true)) {
                    for (int i = container.getChildCount() - 1; i >= 0; i--) {
                        View child = container.getChildAt(i);
                        if (child != refreshView) container.removeViewAt(i);
                    }
                }
                com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logImpression(
                        ctx, pKey, firstId, com.adoreapps.ai.ads.event.AdType.BANNER);
                // v1.5.44 — surface success exactly once so a sibling
                // ShimmerFrameLayout (outside `container`) can be hidden.
                if (terminalFired.compareAndSet(false, true) && callback != null) {
                    callback.onAdLoaded();
                }
            }
            @Override
            public void onAdFailedToLoad(@androidx.annotation.NonNull LoadAdError error) {
                // BannerRefreshView handles retry/backoff internally — we just
                // log the failure so dashboards can see fill issues per source.
                com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logAdEvent(
                        "ad_load_failed",
                        com.adoreapps.ai.ads.event.AdType.BANNER.name(),
                        firstId);
                // v1.5.44 — surface FIRST failure to caller so the app can
                // hide a shimmer placeholder when smart-refresh is unable to
                // serve. Without this, the wrapper retries indefinitely
                // (`1s → 2s → 4s → ...` backoff) and the app's loading state
                // hangs forever.
                if (terminalFired.compareAndSet(false, true) && callback != null) {
                    callback.onAdFailedToLoad(
                            new com.adoreapps.ai.ads.wrapper.ApAdError(error));
                }
            }
            @Override
            public void onAdClicked() {
                com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logClick(
                        ctx, pKey, firstId, com.adoreapps.ai.ads.event.AdType.BANNER);
            }
        });

        // Revenue tracking — paid event fires once per impression with the
        // realized value + ad source name (needed for LTV/eCPM reporting).
        refreshView.setOnPaidEventListener(new OnPaidEventListener() {
            @Override
            public void onPaidEvent(@androidx.annotation.NonNull AdValue adValue) {
                ResponseInfo info = refreshView.getResponseInfo();
                if (info != null) {
                    try {
                        com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance()
                                .logPaidAdImpression(ctx, adValue, firstId, info,
                                        com.adoreapps.ai.ads.event.AdType.BANNER);
                    } catch (Exception ignored) {
                        // logPaidAdImpression dereferences ResponseInfo internals
                        // that can be null during mediation edge cases — swallow
                        // rather than crash a paying impression.
                    }
                }
            }
        });

        // Clean any previous banner (shimmer placeholder include, prior AdView)
        // then attach the refresh wrapper. The shimmer FrameLayout child stays
        // visible behind the BannerRefreshView until the first ad is rendered;
        // BannerRefreshView's internal AdView covers it on first display.
        bannerAdView.setVisibility(View.VISIBLE);
        bannerAdView.addView(refreshView);

        refreshView.load(requestBuilder);
    }
}
