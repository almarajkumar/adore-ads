package com.adoreapps.ai.ads.manager;

import com.adoreapps.ai.ads.AdoreAdsConfig;
import com.adoreapps.ai.ads.PlacementConfig;
import com.adoreapps.ai.ads.settings.AdStatus;
import com.adoreapps.ai.ads.settings.AdUnitsConfig;
import com.adoreapps.ai.ads.settings.AdConstants;
import com.adoreapps.ai.ads.settings.AdSettingsStore;
import com.adoreapps.ai.ads.settings.AdsConfig;
import com.adoreapps.ai.ads.core.AdsMobileAdsManager;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.adoreapps.ai.ads.AdCallback;
import com.adoreapps.ai.ads.core.AdsMobileAdsManager;
import com.adoreapps.ai.ads.core.NetworkUtils;

import com.adoreapps.ai.ads.model.AdsResponse;
import com.adoreapps.ai.ads.wrapper.ApAdError;
import com.adoreapps.ai.ads.wrapper.ApAdNative;

import androidx.annotation.NonNull;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import com.adoreapps.ai.ads.consent.ConsentManager;
import com.adoreapps.ai.ads.billing.PurchaseManager;

import com.facebook.shimmer.ShimmerFrameLayout;

import com.google.android.gms.ads.nativead.NativeAd;


import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public class NativeAdManager {

    private static final String TAG = "NativeAdRefresh";

    // Position constants — values match the Remote Config config-key naming
    // (ad_native_<position>_config). v1.5.18: renamed from short codes like
    // "NATIVE_SPLASH" so JSON, code constants, and RC keys all share one identifier.
    public static final String NATIVE_SPLASH = "ad_native_splash_config";
    public static final String NATIVE_SPLASH_FULL = "ad_native_splash_full_config";
    public static final String LANGUAGE_ONE_NATIVE_AD = "ad_native_lfo1_config";
    public static final String LANGUAGE_TWO_NATIVE_AD = "ad_native_lfo2_config";
    public static final String OB_ONE_NATIVE_AD = "ad_native_ob1_config";
    public static final String OB_TWO_NATIVE_AD = "ad_native_ob2_config";
    public static final String OB_THREE_NATIVE_AD = "ad_native_ob3_config";
    public static final String OB_FOUR_NATIVE_AD = "ad_native_ob4_config";
    public static final String NATIVE_ASK = "ad_native_ask_config";
    public static final String NATIVE_OLD_ONB1 = "ad_native_old_onb1_config";
    public static final String NATIVE_HOME = "ad_native_home_config";
    public static final String NATIVE_CATEGORY = "ad_native_category_config";
    public static final String NATIVE_STORE = "ad_native_store_config";
    public static final String NATIVE_FACE_SWAP = "ad_native_face_swap_config";
    public static final String NATIVE_FILTER = "ad_native_filter_config";
    public static final String NATIVE_TEMPLATE = "ad_native_template_config";
    public static final String NATIVE_GALLERY = "ad_native_gallery_config";
    public static final String NATIVE_SHARE = "ad_native_share_config";
    public static final String NATIVE_EXIT = "ad_native_exit_config";
    public static final String NATIVE_EDIT = "ad_native_edit_config";
    public static final String NATIVE_CROP = "ad_native_crop_config";
    public static final String NATIVE_POPUP_BACK_EDIT = "ad_native_popup_back_edit_config";
    public static final String NATIVE_POPUP_BACK_SHARE = "ad_native_popup_back_share_config";
    public static final String NATIVE_GENERATE_CROP = "ad_native_generate_crop_config";
    public static final String NATIVE_GENERATE_PROCESSING = "ad_native_generate_processing_config";
    public static final String NATIVE_GENERATE_BACK = "ad_native_generate_back_config";
    public static final String NATIVE_REASON_UNINSTALL = "ad_native_reason_uninstall_config";

    // Default refresh interval (seconds), updated from AdSettingsStore
    private static final long DEFAULT_REFRESH_INTERVAL = AdConstants.DEFAULT_REFRESH_INTERVAL_SECONDS;
    private static final long MIN_REFRESH_INTERVAL = AdConstants.MIN_REFRESH_INTERVAL_SECONDS;

    // Auto-refresh toggle (can be disabled via config or remote config)
    private volatile boolean autoRefreshEnabled = true;

    // =========================================================
    // SINGLETON (private constructor)
    // =========================================================

    private static volatile NativeAdManager instance;

    private NativeAdManager() {}

    public static synchronized NativeAdManager getInstance() {
        if (instance == null) {
            instance = new NativeAdManager();
        }
        return instance;
    }

    public void setAutoRefreshEnabled(boolean enabled) {
        this.autoRefreshEnabled = enabled;
        if (!enabled) {
            stopAllAutoRefresh();
        }
    }

    public boolean isAutoRefreshEnabled() {
        return autoRefreshEnabled;
    }

    // =========================================================
    // AD CONFIG & CACHE
    // =========================================================

    private final Map<String, AdUnitsConfig> nativeAdMap = new ConcurrentHashMap<>();
    private final Map<String, PlacementConfig> placementConfigMap = new ConcurrentHashMap<>();
    private final Map<String, AdsResponse<NativeAd>> preloadedAds = new ConcurrentHashMap<>();
    private final Map<String, Long> adLoadTimestamps = new ConcurrentHashMap<>();
    // v1.5.6 — parallel index by unitID so show-time TTL checks (which only know
    // the AdsResponse) can resolve a load timestamp without the position key.
    private final Map<String, Long> adLoadTimestampsByUnit = new ConcurrentHashMap<>();
    private final Map<String, AdStatus> adStatusMap = new ConcurrentHashMap<>();

    private static final long AD_EXPIRY_MS = AdConstants.AD_EXPIRY_MS;

    private boolean isAdExpired(String position) {
        Long loadTime = adLoadTimestamps.get(position);
        if (loadTime == null) return true;
        return (System.currentTimeMillis() - loadTime) > AD_EXPIRY_MS;
    }

    /** v1.5.6 — record load time under both keys so all callers can resolve TTL. */
    private void recordLoadTime(String position, String unitId) {
        long now = System.currentTimeMillis();
        if (position != null) adLoadTimestamps.put(position, now);
        if (unitId != null) adLoadTimestampsByUnit.put(unitId, now);
    }

    /**
     * Populates the ad unit map from unified AdSettingsStore config.
     * Call once during app startup (e.g. SplashScreenActivity).
     */
    public void populateAdUnitMap(Activity activity) {
        AdSettingsStore settings = AdSettingsStore.getInstance(activity);

        // SPLASH
        List<String> splashAds = new ArrayList<>();
        if (settings.getBoolean("splash_banner_change")) {
            splashAds.add(AdsConfig.native_splash_1);
            splashAds.add(AdsConfig.native_splash_2);
        }
        nativeAdMap.put(NATIVE_SPLASH, new AdUnitsConfig(splashAds, "splash_ad_native_view", "splash_ad_native_click"));

        // SPLASH FULL Screen
        List<String> splashFullAds = new ArrayList<>();
        if (settings.getBoolean("splash_inter_change")) {
            splashFullAds.add(AdsConfig.native_splash_full_screen_1);
            splashFullAds.add(AdsConfig.native_splash_full_screen_2);
        }
        nativeAdMap.put(NATIVE_SPLASH_FULL, new AdUnitsConfig(splashFullAds, "splash_full_ad_native_view", "splash_full_ad_native_click"));

        // LanguageOne
        List<String> lfo1Ads = new ArrayList<>();
        if (settings.getBoolean("show_201_lfo1_n_native_high_new", true)) lfo1Ads.add(AdsConfig.native_lfo1_1);
        if (settings.getBoolean("show_201_lfo1_n_native_new", true)) lfo1Ads.add(AdsConfig.native_lfo1_2);
        nativeAdMap.put(LANGUAGE_ONE_NATIVE_AD, new AdUnitsConfig(lfo1Ads, "lfo1_ad_native_view", "lfo1_ad_native_click"));

        // LanguageTwo
        List<String> lfo2Ads = new ArrayList<>();
        if (settings.getBoolean("show_202_lfo2_n_native_high_new", true)) lfo2Ads.add(AdsConfig.native_lfo2_1);
        if (settings.getBoolean("show_202_lfo2_n_native_new", true)) lfo2Ads.add(AdsConfig.native_lfo2_2);
        nativeAdMap.put(LANGUAGE_TWO_NATIVE_AD, new AdUnitsConfig(lfo2Ads, "lfo2_ad_native_view", "lfo2_ad_native_click"));

        // ONB1
        List<String> onb1 = new ArrayList<>();
        if (settings.getBoolean("show_301_onb1_n_native_high_new", true)) onb1.add(AdsConfig.native_ob1_1);
        if (settings.getBoolean("show_301_onb1_n_native_new", true)) onb1.add(AdsConfig.native_ob1_2);
        nativeAdMap.put(OB_ONE_NATIVE_AD, new AdUnitsConfig(onb1, "onb1_ad_native_view", "onb1_ad_native_click"));

        // ONB2
        List<String> onb2 = new ArrayList<>();
        if (settings.getBoolean("show_302_onb2_n_native_high_new", true)) onb2.add(AdsConfig.native_ob2_1);
        if (settings.getBoolean("show_302_onb2_n_native_new", true)) onb2.add(AdsConfig.native_ob2_2);
        nativeAdMap.put(OB_TWO_NATIVE_AD, new AdUnitsConfig(onb2, "onb2_ad_native_view", "onb2_ad_native_click"));

        // ONB3
        List<String> onb3 = new ArrayList<>();
        if (settings.getBoolean("show_303_onb3_n_native_high_new", true)) onb3.add(AdsConfig.native_ob3_1);
        if (settings.getBoolean("show_303_onb3_n_native_new", true)) onb3.add(AdsConfig.native_ob3_2);
        nativeAdMap.put(OB_THREE_NATIVE_AD, new AdUnitsConfig(onb3, "onb3_ad_native_view", "onb3_ad_native_click"));

        // ONB4
        List<String> onb4 = new ArrayList<>();
        if (settings.getBoolean("show_304_onb4_n_native_high_new", true)) onb4.add(AdsConfig.native_ob4_1);
        if (settings.getBoolean("show_304_onb4_n_native_new", true)) onb4.add(AdsConfig.native_ob4_2);
        nativeAdMap.put(OB_FOUR_NATIVE_AD, new AdUnitsConfig(onb4, "onb4_ad_native_view", "onb4_ad_native_click"));

        // Question / Ask
        List<String> question = new ArrayList<>();
        if (settings.getBoolean("show_native_ask_1", true)) question.add(AdsConfig.native_ask_1);
        if (settings.getBoolean("show_native_ask_2", true)) question.add(AdsConfig.native_ask_2);
        nativeAdMap.put(NATIVE_ASK, new AdUnitsConfig(question, "question_ad_native_view", "question_ad_native_click"));

        // Home
        List<String> home = new ArrayList<>();
        if (settings.getBoolean("show_401_native_home_1", true)) home.add(AdsConfig.native_home_401_1);
        if (settings.getBoolean("show_401_native_home_2", true)) home.add(AdsConfig.native_home_401_2);
        nativeAdMap.put(NATIVE_HOME, new AdUnitsConfig(home, "home_ad_native_view", "home_ad_native_click"));

        // Edit (own ad unit IDs, configurable via remote config, defaults to home IDs)
        List<String> edit = new ArrayList<>();
        if (settings.getBoolean("show_601_native_edit_1", true)) edit.add(AdsConfig.native_edit_601_1);
        if (settings.getBoolean("show_601_native_edit_2", true)) edit.add(AdsConfig.native_edit_601_2);
        nativeAdMap.put(NATIVE_EDIT, new AdUnitsConfig(edit, "edit_ad_native_view", "edit_ad_native_click"));

        // Category
        List<String> category = new ArrayList<>();
        if (settings.getBoolean("show_402_native_category_1", true)) category.add(AdsConfig.native_category_402_1);
        if (settings.getBoolean("show_402_native_category_2", true)) category.add(AdsConfig.native_category_402_2);
        nativeAdMap.put(NATIVE_CATEGORY, new AdUnitsConfig(category, "category_ad_native_view", "category_ad_native_click"));

        // Store (default: true)
        List<String> store = new ArrayList<>();
        if (settings.getBoolean("show_501_native_store_1", true)) store.add(AdsConfig.native_store_501_1);
        if (settings.getBoolean("show_501_native_store_2", true)) store.add(AdsConfig.native_store_501_2);
        nativeAdMap.put(NATIVE_STORE, new AdUnitsConfig(store, "store_ad_native_view", "store_ad_native_click"));

        // FaceSwap (default: true)
        List<String> faceswap = new ArrayList<>();
        if (settings.getBoolean("show_601_native_faceswap_1", true)) faceswap.add(AdsConfig.native_faceswap_601_1);
        if (settings.getBoolean("show_601_native_faceswap_2", true)) faceswap.add(AdsConfig.native_faceswap_601_2);
        nativeAdMap.put(NATIVE_FACE_SWAP, new AdUnitsConfig(faceswap, "faceswap_ad_native_view", "faceswap_ad_native_click"));

        // Filter (default: true)
        List<String> filter = new ArrayList<>();
        if (settings.getBoolean("show_601_native_filter_1", true)) filter.add(AdsConfig.native_filter_601_1);
        if (settings.getBoolean("show_601_native_filter_2", true)) filter.add(AdsConfig.native_filter_601_2);
        nativeAdMap.put(NATIVE_FILTER, new AdUnitsConfig(filter, "filter_ad_native_view", "filter_ad_native_click"));

        // Template (default: true)
        List<String> template = new ArrayList<>();
        if (settings.getBoolean("show_601_native_template_1", true)) template.add(AdsConfig.native_template_601_1);
        if (settings.getBoolean("show_601_native_template_2", true)) template.add(AdsConfig.native_template_601_2);
        nativeAdMap.put(NATIVE_TEMPLATE, new AdUnitsConfig(template, "template_ad_native_view", "template_ad_native_click"));

        // Gallery (default: true)
        List<String> gallery = new ArrayList<>();
        if (settings.getBoolean("show_602_native_gallery_1", true)) gallery.add(AdsConfig.native_gallery_602_1);
        if (settings.getBoolean("show_602_native_gallery_2", true)) gallery.add(AdsConfig.native_gallery_602_2);
        nativeAdMap.put(NATIVE_GALLERY, new AdUnitsConfig(gallery, "gallery_ad_native_view", "gallery_ad_native_click"));

        // Crop (default: true)
        List<String> crop = new ArrayList<>();
        if (settings.getBoolean("show_native_crop", true)) {
            crop.add(AdsConfig.inapp_native_802_1);
            crop.add(AdsConfig.inapp_native_802_2);
            crop.add(AdsConfig.inapp_native_802_3);
        }
        nativeAdMap.put(NATIVE_CROP, new AdUnitsConfig(crop, "crop_ad_native_view", "crop_ad_native_click"));

        // Share (default: true)
        List<String> share = new ArrayList<>();
        if (settings.getBoolean("show_native_share", true)) {
            share.add(AdsConfig.native_share_801);
        }
        nativeAdMap.put(NATIVE_SHARE, new AdUnitsConfig(share, "share_ad_native_view", "share_ad_native_click"));

        // Exit (default: true)
        List<String> exit = new ArrayList<>();
        if (settings.getBoolean("show_native_exit", true)) {
            exit.add(AdsConfig.native_exit_803);
        }
        nativeAdMap.put(NATIVE_EXIT, new AdUnitsConfig(exit, "exit_ad_native_view", "exit_ad_native_click"));

        // Popup Back Edit (default: true)
        List<String> popupBackEdit = new ArrayList<>();
        if (settings.getBoolean("show_native_popup_back_edit", true)) {
            popupBackEdit.add(AdsConfig.native_popup_801_1);
            popupBackEdit.add(AdsConfig.native_popup_801_2);
            popupBackEdit.add(AdsConfig.native_popup_801_3);
        }
        nativeAdMap.put(NATIVE_POPUP_BACK_EDIT, new AdUnitsConfig(popupBackEdit, "popup_back_edit_ad_native_view", "popup_back_edit_ad_native_click"));

        // Popup Back Share (default: true)
        List<String> popupBackShare = new ArrayList<>();
        if (settings.getBoolean("show_native_popup_back_share", true)) {
            popupBackShare.add(AdsConfig.native_popup_801_1);
            popupBackShare.add(AdsConfig.native_popup_801_2);
            popupBackShare.add(AdsConfig.native_popup_801_3);
        }
        nativeAdMap.put(NATIVE_POPUP_BACK_SHARE, new AdUnitsConfig(popupBackShare, "popup_back_share_ad_native_view", "popup_back_share_ad_native_click"));

        // Old Onboarding 1
        List<String> oldOnb1 = new ArrayList<>();
        if (settings.getBoolean("show_native_old_onb1_1", true)) oldOnb1.add(AdsConfig.native_old_onb1_1);
        if (settings.getBoolean("show_native_old_onb1_2", true)) oldOnb1.add(AdsConfig.native_old_onb1_2);
        nativeAdMap.put(NATIVE_OLD_ONB1, new AdUnitsConfig(oldOnb1, "old_onb1_ad_native_view", "old_onb1_ad_native_click"));

        // Reason Uninstall (default: true)
        List<String> reasonUninstall = new ArrayList<>();
        if (settings.getBoolean("show_native_reason_uninstall_1", true)) reasonUninstall.add(AdsConfig.native_reason_uninstall_1);
        if (settings.getBoolean("show_native_reason_uninstall_2", true)) reasonUninstall.add(AdsConfig.native_reason_uninstall_2);
        nativeAdMap.put(NATIVE_REASON_UNINSTALL, new AdUnitsConfig(reasonUninstall, "reason_uninstall_ad_native_view", "reason_uninstall_ad_native_click"));

        // Generate/Processing — Crop screen
        List<String> genCrop = new ArrayList<>();
        if (settings.getBoolean("show_native_generate_crop_1", true)) genCrop.add(AdsConfig.native_generate_crop_1);
        if (settings.getBoolean("show_native_generate_crop_2", true)) genCrop.add(AdsConfig.native_generate_crop_2);
        nativeAdMap.put(NATIVE_GENERATE_CROP, new AdUnitsConfig(genCrop, "generate_crop_ad_native_view", "generate_crop_ad_native_click"));

        // Generate/Processing — Processing screen
        List<String> genProcessing = new ArrayList<>();
        if (settings.getBoolean("show_native_generate_processing_1", true)) genProcessing.add(AdsConfig.native_generate_processing_1);
        if (settings.getBoolean("show_native_generate_processing_2", true)) genProcessing.add(AdsConfig.native_generate_processing_2);
        nativeAdMap.put(NATIVE_GENERATE_PROCESSING, new AdUnitsConfig(genProcessing, "generate_processing_ad_native_view", "generate_processing_ad_native_click"));

        // Generate/Processing — Back dialog
        List<String> genBack = new ArrayList<>();
        if (settings.getBoolean("show_native_generate_back_1", true)) genBack.add(AdsConfig.native_generate_back_1);
        if (settings.getBoolean("show_native_generate_back_2", true)) genBack.add(AdsConfig.native_generate_back_2);
        nativeAdMap.put(NATIVE_GENERATE_BACK, new AdUnitsConfig(genBack, "generate_back_ad_native_view", "generate_back_ad_native_click"));
    }

    /**
     * Populate native ad placements from AdoreAdsConfig (builder-based).
     * This is the preferred method for the reusable module.
     * Each placement key maps to a PlacementConfig with ad unit IDs and enabled flag.
     */
    public void populateFromConfig(AdoreAdsConfig config) {
        nativeAdMap.clear();
        placementConfigMap.clear();
        for (Map.Entry<String, PlacementConfig> entry : config.getNativePlacements().entrySet()) {
            PlacementConfig pc = entry.getValue();
            if (pc.isEnabled() && !pc.getAdUnitIds().isEmpty()) {
                nativeAdMap.put(entry.getKey(), new AdUnitsConfig(
                        pc.getAdUnitIds(),
                        pc.getViewEventName(),
                        pc.getClickEventName()
                ));
                placementConfigMap.put(entry.getKey(), pc);
            }
        }
    }

    // =========================================================
    // RUNTIME PLACEMENT MANAGEMENT
    // =========================================================

    /**
     * Add or replace a single native ad placement at runtime.
     * Does not affect other existing placements.
     */
    public void addPlacement(String key, PlacementConfig config) {
        if (key == null || config == null) return;
        if (config.isEnabled() && !config.getAdUnitIds().isEmpty()) {
            nativeAdMap.put(key, new AdUnitsConfig(
                    config.getAdUnitIds(),
                    config.getViewEventName(),
                    config.getClickEventName()
            ));
            placementConfigMap.put(key, config);
        }
    }

    /**
     * Remove a native ad placement and clean up its cached ad.
     */
    public void removePlacement(String key) {
        if (key == null) return;
        clear(key);
        nativeAdMap.remove(key);
        placementConfigMap.remove(key);
        stopAutoRefresh(key);
    }

    /**
     * Check if a placement is registered.
     */
    public boolean hasPlacement(String key) {
        return nativeAdMap.containsKey(key);
    }

    // =========================================================
    // BATCH PRELOAD (Funswap optimization: preload multiple positions at once)
    // =========================================================

    /**
     * Preload multiple native ad positions in one call.
     * Useful during splash to preload all positions the user will see.
     *
     * @param activity   Current activity
     * @param positions  List of placement keys to preload
     */
    public void preloadMultiple(Activity activity, List<String> positions) {
        if (positions == null) return;
        for (String position : positions) {
            load(activity, position, new AdCallback() {});
        }
    }

    /**
     * Preload multiple positions with a delay between each to avoid request flooding.
     *
     * @param activity     Current activity
     * @param positions    List of placement keys to preload
     * @param delayMs      Delay between each preload (e.g. 500ms)
     */
    public void preloadMultipleStaggered(Activity activity, List<String> positions, long delayMs) {
        if (positions == null) return;
        Handler handler = new Handler(Looper.getMainLooper());
        for (int i = 0; i < positions.size(); i++) {
            String position = positions.get(i);
            handler.postDelayed(() -> load(activity, position, new AdCallback() {}), delayMs * i);
        }
    }

    // =========================================================
    // PRELOAD (for loading ads ahead of time)
    // =========================================================

    public void load(Activity activity, String position, AdCallback adCallback) {
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            return;
        }
        AdsResponse<NativeAd> response = preloadedAds.get(position);
        if (response != null && !isAdExpired(position)) {
            return; // Already cached and not expired
        }
        if (Objects.equals(adStatusMap.get(position), AdStatus.LOADING)) {
            return; // Already loading
        }
        // Clear expired ad before reloading
        if (response != null) {
            clear(position);
        }
        adStatusMap.put(position, AdStatus.LOADING);
        AdUnitsConfig config = nativeAdMap.get(position);
        List<String> nativeAdIds = new ArrayList<>();
        if (config != null && !config.adUnitIds.isEmpty()) {
            nativeAdIds = config.adUnitIds;
        }
        if (!NetworkUtils.isNetworkAvailable(activity)
                || !AdSettingsStore.getInstance(activity).getBoolean("enable_all_ads", true)
                || nativeAdIds.isEmpty()) {
            adStatusMap.put(position, AdStatus.FAILED);
            return;
        }

        // Parallel preload: fire all floors simultaneously, keep the first (highest priority) success
        parallelLoadNative(activity, nativeAdIds, position, adCallback);
    }

    /**
     * Parallel preload: fires all ad unit IDs simultaneously.
     * The first response wins (index 0 = highest floor = highest eCPM).
     * If a higher-floor ad loads after a lower one already cached, it replaces it
     * (since higher floor = more revenue). All failures = final failure callback.
     */
    private void parallelLoadNative(Activity activity, List<String> adIds,
                                     String position, AdCallback adCallback) {
        if (adIds.size() <= 1) {
            // Single ID — use sequential (no benefit from parallel)
            AdsMobileAdsManager.getInstance().loadAlternateNative(activity, adIds, new AdCallback() {
                @Override
                public void onNativeAds(ApAdNative nativeAd, String unitID) {
                    adStatusMap.put(position, AdStatus.LOADED);
                    preloadedAds.put(position, new AdsResponse<>(nativeAd.getNativeAd(), unitID));
                    recordLoadTime(position, unitID);
                    adCallback.onNativeAds(nativeAd, unitID);
                }

                @Override
                public void onAdFailedToLoad(@NonNull ApAdError error) {
                    adStatusMap.put(position, AdStatus.FAILED);
                    preloadedAds.remove(position);
                    adCallback.onAdFailedToLoad(error);
                }
            });
            return;
        }

        // Multiple IDs — fire all in parallel
        final int totalIds = adIds.size();
        final int[] failCount = {0};
        final boolean[] highFloorFilled = {false};
        final boolean[] callbackFired = {false};

        for (int i = 0; i < totalIds; i++) {
            final int priority = i; // 0 = highest floor
            final String adId = adIds.get(i);
            String loadId = AdsMobileAdsManager.getInstance().isUseTestAdIds()
                    ? AdConstants.TEST_NATIVE_AD_ID : adId;

            AdsMobileAdsManager.getInstance().loadUnifiedNativeAd(activity, loadId, new AdCallback() {
                @Override
                public void onNativeAds(ApAdNative nativeAd) {
                    super.onNativeAds(nativeAd);
                    synchronized (failCount) {
                        if (priority == 0) {
                            // Highest floor won — always cache it
                            AdsResponse<NativeAd> prev = preloadedAds.get(position);
                            if (prev != null && prev.getAds() != null) {
                                prev.getAds().destroy();
                            }
                            highFloorFilled[0] = true;
                            adStatusMap.put(position, AdStatus.LOADED);
                            preloadedAds.put(position, new AdsResponse<>(nativeAd.getNativeAd(), adId));
                            recordLoadTime(position, adId);
                            if (!callbackFired[0]) {
                                callbackFired[0] = true;
                                adCallback.onNativeAds(nativeAd, adId);
                            }
                        } else if (!highFloorFilled[0] && !preloadedAds.containsKey(position)) {
                            // Lower floor filled first — use as fallback until high floor responds
                            adStatusMap.put(position, AdStatus.LOADED);
                            preloadedAds.put(position, new AdsResponse<>(nativeAd.getNativeAd(), adId));
                            recordLoadTime(position, adId);
                            if (!callbackFired[0]) {
                                callbackFired[0] = true;
                                adCallback.onNativeAds(nativeAd, adId);
                            }
                        } else {
                            // Already have a higher-priority ad cached — destroy this one
                            nativeAd.getNativeAd().destroy();
                        }
                    }
                }

                @Override
                public void onAdFailedToLoad(@NonNull ApAdError error) {
                    super.onAdFailedToLoad(error);
                    synchronized (failCount) {
                        failCount[0]++;
                        if (priority == 0) {
                            Log.d(TAG, "High floor failed for " + position + ", waiting for fallback");
                        }
                        if (failCount[0] >= totalIds && !callbackFired[0]) {
                            // All floors failed
                            callbackFired[0] = true;
                            adStatusMap.put(position, AdStatus.FAILED);
                            preloadedAds.remove(position);
                            adCallback.onAdFailedToLoad(error);
                        }
                    }
                }
            });
        }
    }

    // =========================================================
    // SHOW WITH AUTO-REFRESH (primary API for activities/fragments)
    // Uses callback-based loading — no retry polling.
    // Checks preloaded cache first, loads fresh if not available.
    // =========================================================

    /**
     * Shows a native ad and registers for automatic refresh.
     * If a preloaded ad exists in cache, shows immediately.
     * Otherwise loads fresh via callback and shows when ready.
     * Call stopAutoRefresh(tag) in onDestroy/onDestroyView.
     *
     * @param tag Unique tag per caller (e.g. "HomeFragment", "SplashActivity")
     */
    public void showWithAutoRefresh(Activity activity, FrameLayout placeHolder,
                                     ShimmerFrameLayout shimmer, int layoutId,
                                     String position, String tag) {
        showWithAutoRefresh(activity, placeHolder, shimmer, layoutId, position, tag, null, null);
    }

    public void showWithAutoRefresh(Activity activity, FrameLayout placeHolder,
                                     ShimmerFrameLayout shimmer, int layoutId,
                                     String position, String tag,
                                     LifecycleOwner lifecycleOwner) {
        showWithAutoRefresh(activity, placeHolder, shimmer, layoutId, position, tag, lifecycleOwner, null);
    }

    /**
     * Same as the other overloads but with a {@link com.adoreapps.ai.ads.interfaces.NativeShowCallback}
     * so the caller can detect whether any ad (placement floor OR default-pool
     * fallback) was actually rendered. Use this when the host wants to swap in
     * alternative content on total failure — e.g. an onboarding screen
     * substituting its standard slide content when the ad placement (and the
     * default pool) don't fill.
     *
     * @since 1.5.37
     */
    public void showWithAutoRefresh(Activity activity, FrameLayout placeHolder,
                                     ShimmerFrameLayout shimmer, int layoutId,
                                     String position, String tag,
                                     LifecycleOwner lifecycleOwner,
                                     com.adoreapps.ai.ads.interfaces.NativeShowCallback showCallback) {
        if (activity == null || placeHolder == null) {
            if (showCallback != null) showCallback.onAdNotAvailable();
            return;
        }
        if (PurchaseManager.getInstance().isPurchased()) {
            hideAdViews(placeHolder, shimmer);
            if (showCallback != null) showCallback.onAdNotAvailable();
            return;
        }

        // v1.5.15 — single-entry routing. If the placement opted into carousel mode
        // (PlacementConfig.setCarousel(true)), delegate to the carousel renderer so
        // every floor is loaded in parallel and slid through. Clients only ever call
        // this method — they don't need to know which mode the placement uses.
        // v1.5.25 — pass the shimmer through; the carousel keeps it visible while
        // ads load in parallel and hides it the moment the first ad attaches,
        // matching the single-ad path's UX (no blank gap before ads appear).
        PlacementConfig pc = placementConfigMap.get(position);
        if (pc != null && pc.isCarousel()) {
            // Carousel placements have their own load path; the show-outcome
            // callback is best-effort here (always reports onAdShown since the
            // carousel sets up its own load even if it might fail later).
            showCarousel(activity, placeHolder, shimmer, layoutId, position, tag, lifecycleOwner);
            if (showCallback != null) showCallback.onAdShown();
            return;
        }

        // Clear FAILED status so preload retries
        if (Objects.equals(adStatusMap.get(position), AdStatus.FAILED)) {
            adStatusMap.remove(position);
        }

        // Check preloaded cache — show immediately if available and not expired
        AdsResponse<NativeAd> existing = preloadedAds.get(position);
        if (existing != null && !isAdExpired(position)) {
            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logCacheHit(activity,
                    position, existing.getUnitID(), com.adoreapps.ai.ads.event.AdType.NATIVE);
            showNativeAd(activity, existing, placeHolder, layoutId, shimmer);
            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logShow(activity,
                    position, existing.getUnitID(), com.adoreapps.ai.ads.event.AdType.NATIVE);
            if (showCallback != null) showCallback.onAdShown();
        } else {
            // Cache miss — v1.5.38 Pattern B: fill the placeholder with the
            // default-pool ad immediately if one is available, then load the
            // placement-specific ad in parallel. On placement-load success the
            // fresh ad replaces the fallback. On placement-load failure the
            // fallback stays visible (do nothing). Net result: user sees an
            // ad almost instantly instead of staring at a shimmer for several
            // seconds while the placement load resolves.
            if (existing != null) {
                clear(position);
            }

            // 1) Try the default pool synchronously — if it has an ad, show it
            //    immediately so the slot is never empty during the placement load.
            final boolean[] fallbackShown = { false };
            AdsResponse<NativeAd> immediateFallback = DefaultAdPool.getInstance().getDefaultNativeAd(activity);
            if (immediateFallback != null) {
                com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logFallbackUsed(
                        activity, position, immediateFallback.getUnitID(),
                        com.adoreapps.ai.ads.event.AdType.NATIVE, "default_pool_immediate");
                showNativeAd(activity, immediateFallback, placeHolder, layoutId, shimmer);
                if (showCallback != null) showCallback.onAdShown();
                fallbackShown[0] = true;
            }

            // 2) Trigger the placement-specific fresh load.
            AdUnitsConfig config = nativeAdMap.get(position);
            List<String> adIds = (config != null && !config.adUnitIds.isEmpty()) ? config.adUnitIds : new ArrayList<>();
            if (!canLoadAd(activity, adIds)) {
                if (!fallbackShown[0]) {
                    hideAdViews(placeHolder, shimmer);
                    if (showCallback != null) showCallback.onAdNotAvailable();
                }
                return;
            }
            adStatusMap.put(position, AdStatus.LOADING);
            final long loadStart = System.currentTimeMillis();
            if (!adIds.isEmpty()) {
                com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logRequest(activity,
                        position, adIds.get(0), com.adoreapps.ai.ads.event.AdType.NATIVE);
            }
            AdsMobileAdsManager.getInstance().loadAlternateNative(
                    activity, adIds,
                    new AdCallback() {
                        @Override
                        public void onNativeAds(ApAdNative nativeAd, String unitID) {
                            long latency = System.currentTimeMillis() - loadStart;
                            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                                    activity, position, unitID, com.adoreapps.ai.ads.event.AdType.NATIVE, latency);
                            if (activity.isFinishing() || activity.isDestroyed()) {
                                if (!fallbackShown[0] && showCallback != null) showCallback.onAdNotAvailable();
                                return;
                            }
                            AdsResponse<NativeAd> ad = new AdsResponse<>(nativeAd.getNativeAd(), unitID);
                            preloadedAds.put(position, ad);
                            recordLoadTime(position, unitID);
                            adStatusMap.put(position, AdStatus.LOADED);
                            // Replaces the fallback if one was shown above.
                            showNativeAd(activity, ad, placeHolder, layoutId, shimmer);
                            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logShow(activity,
                                    position, unitID, com.adoreapps.ai.ads.event.AdType.NATIVE);
                            // Only fire onAdShown if we didn't already (the fallback path fired it).
                            if (!fallbackShown[0] && showCallback != null) showCallback.onAdShown();
                        }

                        @Override
                        public void onAdFailedToLoad(@NonNull ApAdError error) {
                            long latency = System.currentTimeMillis() - loadStart;
                            int code = error.getLoadAdError() != null ? error.getLoadAdError().getCode() : -1;
                            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                                    activity, position,
                                    !adIds.isEmpty() ? adIds.get(0) : null,
                                    com.adoreapps.ai.ads.event.AdType.NATIVE,
                                    code, error.getMessage(), latency);
                            adStatusMap.put(position, AdStatus.FAILED);
                            if (!fallbackShown[0]) {
                                // No fallback was shown earlier — nothing to keep.
                                hideAdViews(placeHolder, shimmer);
                                if (showCallback != null) showCallback.onAdNotAvailable();
                            }
                            // Fallback already on screen — keep it. Do nothing visually.
                        }
                    }
            );
        }

        // Register for auto-refresh
        autoRefreshPlacements.put(tag, new ActiveAdPlacement(activity, placeHolder, shimmer, layoutId, position));
        startGlobalRefreshIfNeeded();
        Log.d(TAG, "Registered auto-refresh: " + tag + " [" + position + "]");

        // Auto-stop refresh when lifecycle is destroyed
        if (lifecycleOwner != null) {
            lifecycleOwner.getLifecycle().addObserver(new DefaultLifecycleObserver() {
                @Override
                public void onDestroy(@NonNull LifecycleOwner owner) {
                    stopAutoRefresh(tag);
                    owner.getLifecycle().removeObserver(this);
                }
            });
        }
    }

    // =========================================================
    // LOAD AND SHOW (for adapters / one-off — no cache, no refresh)
    // Each call loads a fresh ad independently.
    // =========================================================

    public void loadAndShow(Activity activity, FrameLayout placeHolder,
                             ShimmerFrameLayout shimmer, int layoutId, String position) {
        loadAndShow(activity, placeHolder, shimmer, layoutId, position, null);
    }

    public void loadAndShow(Activity activity, FrameLayout placeHolder,
                             ShimmerFrameLayout shimmer, int layoutId,
                             String position, AdCallback externalCallback) {
        if (activity == null || placeHolder == null) return;
        if (PurchaseManager.getInstance().isPurchased()) {
            hideAdViews(placeHolder, shimmer);
            return;
        }

        AdUnitsConfig config = nativeAdMap.get(position);
        List<String> adIds = (config != null && !config.adUnitIds.isEmpty()) ? config.adUnitIds : new ArrayList<>();
        if (!canLoadAd(activity, adIds)) {
            hideAdViews(placeHolder, shimmer);
            return;
        }

        final long loadStart = System.currentTimeMillis();
        if (!adIds.isEmpty()) {
            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logRequest(activity,
                    position, adIds.get(0), com.adoreapps.ai.ads.event.AdType.NATIVE);
        }

        AdsMobileAdsManager.getInstance().loadAlternateNative(
                activity, adIds,
                new AdCallback() {
                    @Override
                    public void onNativeAds(ApAdNative nativeAd, String unitID) {
                        long latency = System.currentTimeMillis() - loadStart;
                        com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logLoadSuccess(
                                activity, position, unitID, com.adoreapps.ai.ads.event.AdType.NATIVE, latency);
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        AdsResponse<NativeAd> ad = new AdsResponse<>(nativeAd.getNativeAd(), unitID);
                        showNativeAd(activity, ad, placeHolder, layoutId, shimmer);
                        com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logShow(activity,
                                position, unitID, com.adoreapps.ai.ads.event.AdType.NATIVE);
                        if (externalCallback != null) externalCallback.onNativeAds(nativeAd, unitID);
                    }

                    @Override
                    public void onAdFailedToLoad(@NonNull ApAdError error) {
                        long latency = System.currentTimeMillis() - loadStart;
                        int code = error.getLoadAdError() != null ? error.getLoadAdError().getCode() : -1;
                        com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logLoadFailed(
                                activity, position,
                                !adIds.isEmpty() ? adIds.get(0) : null,
                                com.adoreapps.ai.ads.event.AdType.NATIVE,
                                code, error.getMessage(), latency);
                        // Try default fallback pool
                        AdsResponse<NativeAd> defaultAd = DefaultAdPool.getInstance().getDefaultNativeAd(activity);
                        if (defaultAd != null) {
                            com.adoreapps.ai.ads.event.FirebaseAnalyticsEvents.getInstance().logFallbackUsed(
                                    activity, position, defaultAd.getUnitID(),
                                    com.adoreapps.ai.ads.event.AdType.NATIVE, "default_pool");
                            showNativeAd(activity, defaultAd, placeHolder, layoutId, shimmer);
                        } else {
                            hideAdViews(placeHolder, shimmer);
                        }
                        if (externalCallback != null) externalCallback.onAdFailedToLoad(error);
                    }
                }
        );
    }

    // =========================================================
    // SHOW / RENDER
    // =========================================================

    public void showNativeAd(Activity activity, AdsResponse<NativeAd> adsResponse,
                              FrameLayout placeHolder, int layoutId) {
        showNativeAd(activity, adsResponse, placeHolder, layoutId, null);
    }

    public void showNativeAd(Activity activity, AdsResponse<NativeAd> adsResponse,
                              FrameLayout placeHolder, int layoutId,
                              ShimmerFrameLayout shimmer) {
        if (PurchaseManager.getInstance().isPurchased()) {
            hideAdViews(placeHolder, shimmer);
            return;
        }
        if (adsResponse != null && adsResponse.getAds() != null) {
            // v1.5.6 — Check if the ad has expired before showing (lookup by unit ID)
            Long loadTime = adLoadTimestampsByUnit.get(adsResponse.getUnitID());
            if (loadTime != null && (System.currentTimeMillis() - loadTime) > AD_EXPIRY_MS) {
                Log.d(TAG, "Ad expired at show time, destroying: " + adsResponse.getUnitID());
                adsResponse.getAds().destroy();
                hideAdViews(placeHolder, shimmer);
                return;
            }
            placeHolder.setVisibility(View.VISIBLE);
            if (shimmer != null) {
                shimmer.stopShimmer();
                shimmer.setVisibility(View.GONE);
            }
            AdsMobileAdsManager.getInstance().showNative(activity, adsResponse, placeHolder, layoutId);
        } else {
            placeHolder.setVisibility(View.GONE);
        }
    }

    // =========================================================
    // CACHE MANAGEMENT
    // =========================================================

    /**
     * Returns the ad unit config for a given position.
     * Useful when callers need to load ads directly (e.g. full-screen native on splash).
     */
    public AdUnitsConfig getNativeAdConfig(String position) {
        return nativeAdMap.get(position);
    }

    /**
     * Returns the live {@link PlacementConfig} for the given placement key — the
     * same instance the manager uses internally, with any Remote Config override
     * already applied (via {@code AdoreAds.applyPlacementOverrides}).
     * <p>
     * Use this to inspect the post-RC state of a placement (e.g. whether the
     * placement is currently enabled or has any active ad_ids) before deciding
     * to show it in UI. Returns {@code null} if the placement isn't registered.
     * @since 1.5.19
     */
    public PlacementConfig getPlacementConfig(String key) {
        return key == null ? null : placementConfigMap.get(key);
    }

    public void clear(String position) {
        AdsResponse<NativeAd> ad = preloadedAds.get(position);
        if (ad != null && ad.getAds() != null) {
            ad.getAds().destroy();
        }
        preloadedAds.remove(position);
        adLoadTimestamps.remove(position);
        adStatusMap.remove(position);
    }

    public void reload(Activity activity, String position, AdCallback adCallback) {
        clear(position);
        load(activity, position, adCallback);
    }

    // =========================================================
    // GLOBAL AUTO-REFRESH (swap-on-success — old ad stays visible until new one loads)
    // =========================================================

    private static class ActiveAdPlacement {
        final WeakReference<Activity> activityRef;
        final WeakReference<FrameLayout> placeHolderRef;
        final WeakReference<ShimmerFrameLayout> shimmerRef;
        final int layoutId;
        final String position;

        ActiveAdPlacement(Activity activity, FrameLayout placeHolder,
                          ShimmerFrameLayout shimmer, int layoutId, String position) {
            this.activityRef = new WeakReference<>(activity);
            this.placeHolderRef = new WeakReference<>(placeHolder);
            this.shimmerRef = new WeakReference<>(shimmer);
            this.layoutId = layoutId;
            this.position = position;
        }
    }

    private final Map<String, ActiveAdPlacement> autoRefreshPlacements = new ConcurrentHashMap<>();
    private final Handler globalRefreshHandler = new Handler(Looper.getMainLooper());
    private boolean isGlobalRefreshRunning = false;

    private final Runnable globalRefreshRunnable = () -> {
        refreshAllActivePlacements();
        if (!autoRefreshPlacements.isEmpty()) {
            scheduleGlobalRefresh();
        }
    };

    public void stopAutoRefresh(String tag) {
        autoRefreshPlacements.remove(tag);
        Log.d(TAG, "Stopped auto-refresh: " + tag);
        if (autoRefreshPlacements.isEmpty()) {
            stopGlobalRefresh();
        }
        // v1.5.29 — same tag may identify a carousel session. Tear it down too
        // so existing REMOVE_ADS receivers that only call stopAutoRefresh(tag)
        // also stop the carousel and free its native ad references.
        if (activeCarousels.containsKey(tag)) {
            stopCarousel(tag);
        }
    }

    public void stopAllAutoRefresh() {
        autoRefreshPlacements.clear();
        stopGlobalRefresh();
        Log.d(TAG, "Stopped ALL auto-refresh");
    }

    // =========================================================
    // NATIVE AD CAROUSEL (v1.5.2)
    // =========================================================

    /**
     * Set the carousel ViewPager2's height to match the inflated ad layout's natural
     * height. The pages themselves must stay MATCH_PARENT (ViewPager2 contract), so
     * the pager's own height drives the visible carousel size.
     *
     * <p>If the container hasn't been laid out yet, falls back to the screen width
     * for measurement and re-measures via a {@code post()} once width is known.
     */
    private static void sizePagerToAdLayout(android.app.Activity activity,
                                            androidx.viewpager2.widget.ViewPager2 pager,
                                            FrameLayout container,
                                            @androidx.annotation.LayoutRes int adLayoutId) {
        Runnable measure = () -> {
            int targetWidth = container.getWidth();
            if (targetWidth <= 0) {
                targetWidth = activity.getResources().getDisplayMetrics().widthPixels;
            }
            View sample = android.view.LayoutInflater.from(activity).inflate(adLayoutId, container, false);
            sample.measure(
                    View.MeasureSpec.makeMeasureSpec(targetWidth, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int h = sample.getMeasuredHeight();
            if (h > 0) {
                ViewGroup.LayoutParams lp = pager.getLayoutParams();
                if (lp.height != h) {
                    lp.height = h;
                    pager.setLayoutParams(lp);
                }
            }
        };
        // Run synchronously first (using screen width as fallback), then again after
        // the container has its real width so we use the most accurate measurement.
        measure.run();
        container.post(measure);
    }

    private final Map<String, CarouselSession> activeCarousels = new ConcurrentHashMap<>();

    private static class CarouselSession {
        // v1.5.24 — slow, smooth slide duration. Default ViewPager2 smooth scroll
        // is ~250ms which feels snappy; 700ms reads as a deliberate transition.
        private static final long SLIDE_DURATION_MS = 700L;

        final java.lang.ref.WeakReference<android.app.Activity> activityRef;
        final java.lang.ref.WeakReference<FrameLayout> containerRef;
        // v1.5.25 — shimmer that should stay visible while the carousel is
        // loading. Hidden the moment the first ad arrives (or when every ad
        // fails to load). Null when the caller didn't pass one.
        java.lang.ref.WeakReference<ShimmerFrameLayout> shimmerRef;
        final String placementKey;
        // v1.5.29 — tag used to look up this session in activeCarousels, kept
        // here so the slide/refresh runnables can self-stop on premium-detected.
        final String tag;
        final int adLayoutId;
        final NativeAdCarouselAdapter adapter;
        final androidx.viewpager2.widget.ViewPager2 pager;
        final long slideIntervalMs;
        final Handler slideHandler;
        private final Runnable slideRunnable;
        private android.animation.ValueAnimator slideAnimator;
        boolean isSliding = false;
        boolean firstAdAttachHandled = false;

        CarouselSession(android.app.Activity activity, FrameLayout container, String placementKey,
                        String tag, int adLayoutId, NativeAdCarouselAdapter adapter,
                        androidx.viewpager2.widget.ViewPager2 pager, long slideIntervalMs) {
            this.activityRef = new java.lang.ref.WeakReference<>(activity);
            this.containerRef = new java.lang.ref.WeakReference<>(container);
            this.placementKey = placementKey;
            this.tag = tag;
            this.adLayoutId = adLayoutId;
            this.adapter = adapter;
            this.pager = pager;
            this.slideIntervalMs = slideIntervalMs;
            this.slideHandler = new Handler(Looper.getMainLooper());
            this.slideRunnable = new Runnable() {
                @Override
                public void run() {
                    // v1.5.29 — self-stop if the user upgraded to premium while
                    // the carousel was running. Hide the container + shimmer
                    // and tear down the session so the next slide tick never
                    // fires (which would otherwise keep the shimmer animating).
                    if (PurchaseManager.getInstance().isPurchased()) {
                        FrameLayout c = containerRef.get();
                        if (c != null) c.setVisibility(View.GONE);
                        hideCarouselShimmer(CarouselSession.this);
                        NativeAdManager.getInstance().stopCarousel(tag);
                        return;
                    }
                    if (adapter.getItemCount() == 0) return;
                    int current = pager.getCurrentItem();
                    if (adapter.isCircular()) {
                        int proposed = current + 1;
                        if (proposed >= adapter.getItemCount() - 1) {
                            // Wrap: jump silently to the middle so the user never
                            // sees a long animated rewind.
                            pager.setCurrentItem(adapter.getStartPosition(), false);
                        } else {
                            animateSlide(proposed);
                        }
                    } else {
                        int proposed = current + 1;
                        if (proposed >= adapter.getItemCount()) {
                            // Non-circular wrap: instant jump back to first.
                            pager.setCurrentItem(0, false);
                        } else {
                            animateSlide(proposed);
                        }
                    }
                    slideHandler.postDelayed(this, slideIntervalMs);
                }
            };
        }

        /**
         * Animate to {@code targetItem} with a custom duration + easing curve via
         * {@code fakeDrag}. Falls back to ViewPager2's default smooth scroll if
         * fake-drag can't begin (e.g. pager not laid out, already animating).
         */
        private void animateSlide(int targetItem) {
            int current = pager.getCurrentItem();
            if (current == targetItem) return;
            int pageWidth = pager.getWidth();
            // Only animate adjacent slides — bigger jumps fall back to instant.
            if (Math.abs(targetItem - current) != 1 || pageWidth <= 0) {
                pager.setCurrentItem(targetItem, false);
                return;
            }
            // Cancel any in-flight animation before starting a new one.
            if (slideAnimator != null && slideAnimator.isRunning()) {
                slideAnimator.cancel();
            }
            if (!pager.beginFakeDrag()) {
                // Pager rejected fake drag (e.g. mid-layout); fall back.
                pager.setCurrentItem(targetItem, true);
                return;
            }
            // Forward = page content moves left = negative drag delta.
            float totalDx = (float) -((targetItem - current) * pageWidth);
            slideAnimator = android.animation.ValueAnimator.ofFloat(0f, totalDx);
            slideAnimator.setDuration(SLIDE_DURATION_MS);
            slideAnimator.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
            final float[] last = {0f};
            slideAnimator.addUpdateListener(va -> {
                float v = (float) va.getAnimatedValue();
                try { pager.fakeDragBy(v - last[0]); } catch (IllegalStateException ignored) {}
                last[0] = v;
            });
            slideAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator animation) {
                    try { pager.endFakeDrag(); } catch (Exception ignored) {}
                }
                @Override public void onAnimationCancel(android.animation.Animator animation) {
                    try { pager.endFakeDrag(); } catch (Exception ignored) {}
                }
            });
            slideAnimator.start();
        }

        void startSliding() {
            if (isSliding || adapter.getItemCount() <= 1) return;
            isSliding = true;
            slideHandler.postDelayed(slideRunnable, slideIntervalMs);
        }

        void stopSliding() {
            isSliding = false;
            slideHandler.removeCallbacks(slideRunnable);
            if (slideAnimator != null && slideAnimator.isRunning()) {
                slideAnimator.cancel();
            }
        }
    }

    /**
     * Show a native ad carousel in the given FrameLayout.
     * <p>
     * All ad unit IDs registered for this placement are loaded in parallel and shown
     * as a swipeable carousel. The carousel auto-slides every
     * {@link PlacementConfig#getCarouselSlideIntervalSeconds()} seconds.
     * <p>
     * The ads are also auto-refreshed at the global native refresh interval — on refresh,
     * all ads reload in parallel and the carousel is repopulated.
     *
     * @param activity       host activity
     * @param container      FrameLayout where the carousel will be inflated
     * @param adLayoutId     layout resource for each ad page (e.g. {@code AdoreLayouts.NATIVE_LARGE})
     * @param placementKey   placement key registered via {@code addNativePlacement()}
     * @param tag            unique tag for auto-refresh tracking (e.g. "HomeFragment")
     * @param lifecycleOwner optional LifecycleOwner — auto-stops carousel on destroy
     */
    public void showCarousel(final android.app.Activity activity,
                              final FrameLayout container,
                              @androidx.annotation.LayoutRes final int adLayoutId,
                              final String placementKey,
                              final String tag,
                              @androidx.annotation.Nullable androidx.lifecycle.LifecycleOwner lifecycleOwner) {
        showCarousel(activity, container, null, adLayoutId, placementKey, tag, lifecycleOwner);
    }

    /**
     * Show a native ad carousel and keep a shimmer visible until the first ad arrives.
     * <p>
     * Same as the other {@code showCarousel} overload but also accepts a
     * {@link ShimmerFrameLayout} that's already in the container hierarchy. The
     * shimmer is left running while ads load in parallel and is hidden the
     * moment the first ad attaches — matching the UX of the single-ad
     * {@code showWithAutoRefresh} path. Pass {@code null} to skip shimmer
     * handling (the carousel container will still be cleared as before).
     *
     * @since 1.5.25
     */
    public void showCarousel(final android.app.Activity activity,
                              final FrameLayout container,
                              @androidx.annotation.Nullable final ShimmerFrameLayout shimmer,
                              @androidx.annotation.LayoutRes final int adLayoutId,
                              final String placementKey,
                              final String tag,
                              @androidx.annotation.Nullable androidx.lifecycle.LifecycleOwner lifecycleOwner) {
        Log.d(TAG, "showCarousel called: tag=" + tag + " placement=" + placementKey);
        if (activity == null || container == null || placementKey == null) {
            Log.w(TAG, "Carousel aborted: null args (activity=" + activity + " container=" + container + " key=" + placementKey + ")");
            return;
        }
        if (PurchaseManager.getInstance().isPurchased()) {
            Log.d(TAG, "Carousel aborted: user is premium");
            container.setVisibility(View.GONE);
            return;
        }
        AdUnitsConfig config = nativeAdMap.get(placementKey);
        if (config == null || config.adUnitIds.isEmpty()) {
            Log.w(TAG, "Carousel aborted: no placement config for '" + placementKey
                    + "' (registered keys=" + nativeAdMap.keySet() + ")");
            container.setVisibility(View.GONE);
            return;
        }
        if (!ConsentManager.getInstance(activity).canRequestAds()) {
            Log.w(TAG, "Carousel aborted: consent not granted");
            container.setVisibility(View.GONE);
            return;
        }
        if (!NetworkUtils.isNetworkAvailable(activity)) {
            Log.w(TAG, "Carousel aborted: no network");
            container.setVisibility(View.GONE);
            return;
        }
        Log.d(TAG, "Carousel proceeding: " + placementKey + " has " + config.adUnitIds.size() + " ad IDs");

        // Stop existing carousel for this tag
        stopCarousel(tag);

        // v1.5.25 — when a shimmer was passed in, we keep the existing children
        // (including the shimmer) so it stays visible while ads are loading.
        // The carousel ViewPager2 is added on top; while its adapter is empty,
        // the viewport is transparent so the shimmer underneath shows through.
        // Without a shimmer we wipe the container as before to avoid stacking.
        if (shimmer == null) {
            container.removeAllViews();
        }
        if (shimmer != null) {
            shimmer.setVisibility(View.VISIBLE);
            try { shimmer.startShimmer(); } catch (Exception ignored) {}
        }
        View carouselRoot = android.view.LayoutInflater.from(activity)
                .inflate(com.adoreapps.ai.ads.R.layout.adore_native_carousel, container, false);
        container.addView(carouselRoot);

        androidx.viewpager2.widget.ViewPager2 pager =
                carouselRoot.findViewById(com.adoreapps.ai.ads.R.id.ad_carousel_pager);

        // Resolve settings from PlacementConfig
        PlacementConfig pc = placementConfigMap.get(placementKey);
        long slideIntervalMs = (pc != null ? pc.getCarouselSlideIntervalSeconds() : 5) * 1000L;
        boolean circular = pc == null || pc.isCarouselCircular();

        NativeAdCarouselAdapter adapter = new NativeAdCarouselAdapter(adLayoutId);
        adapter.setCircular(circular);
        pager.setAdapter(adapter);
        // v1.5.21 — disable manual swipe; only the auto-slide handler advances pages.
        pager.setUserInputEnabled(false);
        // v1.5.22 — size the pager to the inflated ad layout so the carousel matches
        // the ad's natural height (small/medium/large layouts all fit). Pages stay
        // MATCH_PARENT (required by ViewPager2); the pager height drives the visible
        // carousel size.
        sizePagerToAdLayout(activity, pager, container, adLayoutId);
        // v1.5.24 — polished slide. Keep the default horizontal translation
        // (so pages slide left/right) and add a subtle zoom-out + alpha dip at
        // the edges so cards feel like they're passing by rather than snapping.
        pager.setPageTransformer((page, position) -> {
            float absPos = Math.abs(position);
            if (absPos > 1f) {
                page.setAlpha(0f);
            } else {
                // Scale dips from 1.0 (centered) to 0.92 (off-screen edge)
                float scale = 0.92f + 0.08f * (1f - absPos);
                page.setScaleX(scale);
                page.setScaleY(scale);
                // Alpha dips from 1.0 (centered) to 0.5 (off-screen edge)
                page.setAlpha(0.5f + 0.5f * (1f - absPos));
            }
        });

        final CarouselSession session = new CarouselSession(activity, container, placementKey,
                tag, adLayoutId, adapter, pager, slideIntervalMs);
        if (shimmer != null) {
            session.shimmerRef = new java.lang.ref.WeakReference<>(shimmer);
        }
        activeCarousels.put(tag, session);

        // Load all ads in parallel
        loadCarouselAds(activity, placementKey, config.adUnitIds, adapter, session);

        // Auto-stop on lifecycle destroy
        if (lifecycleOwner != null) {
            lifecycleOwner.getLifecycle().addObserver(new androidx.lifecycle.DefaultLifecycleObserver() {
                @Override
                public void onDestroy(@androidx.annotation.NonNull androidx.lifecycle.LifecycleOwner owner) {
                    stopCarousel(tag);
                    owner.getLifecycle().removeObserver(this);
                }
            });
        }
        Log.d(TAG, "Carousel started: " + tag + " [" + placementKey + "] slideMs=" + slideIntervalMs);
    }

    /**
     * Load all ad IDs in parallel, populate the adapter as each loads.
     * <p>
     * v1.5.26 — first checks {@code preloadedAds} for the placement. When a
     * non-expired ad is cached (e.g. via {@code load()} during splash) it's
     * consumed as the first carousel slide so the user sees an ad instantly
     * instead of staring at the shimmer while the parallel fetch runs. The
     * cached entry is removed (ownership transfers to the carousel adapter
     * which will destroy it on the next refresh) and the matching unit ID is
     * filtered out of the parallel fetch so we don't show the same creative
     * twice.
     */
    private void loadCarouselAds(android.app.Activity activity, String placementKey,
                                  List<String> adIds, NativeAdCarouselAdapter adapter,
                                  CarouselSession session) {
        final List<NativeAd> loaded = new ArrayList<>();

        // v1.5.26 — preload short-circuit
        AdsResponse<NativeAd> pre = preloadedAds.get(placementKey);
        final String preUnitId;
        if (pre != null && pre.getAds() != null && !isAdExpired(placementKey)) {
            preUnitId = pre.getUnitID();
            loaded.add(pre.getAds());
            // Take ownership — the adapter will destroy this ad on the next
            // refresh; leaving it in the cache would cause a use-after-destroy
            // when showWithAutoRefresh later tries to render it.
            preloadedAds.remove(placementKey);
            adLoadTimestamps.remove(placementKey);
            adStatusMap.remove(placementKey);

            final List<NativeAd> initial = new ArrayList<>(loaded);
            activity.runOnUiThread(() -> {
                adapter.setAds(initial);
                if (!session.firstAdAttachHandled) {
                    session.firstAdAttachHandled = true;
                    hideCarouselShimmer(session);
                }
            });
            Log.d(TAG, "Carousel seeded from preloaded cache for " + placementKey
                    + " (unit=" + preUnitId + ")");
        } else {
            preUnitId = null;
        }

        // Filter out the unit we already consumed so we don't double-up.
        final List<String> idsToFetch = new ArrayList<>();
        for (String id : adIds) {
            if (preUnitId != null && preUnitId.equals(id)) continue;
            idsToFetch.add(id);
        }

        final int total = idsToFetch.size();
        final int[] remaining = {total};

        // Edge case: every floor was covered by the preload. Nothing else to
        // fetch — register the auto-refresh tick directly so the carousel still
        // refreshes per the placement config.
        if (total == 0) {
            activity.runOnUiThread(() -> registerCarouselRefresh(session));
            return;
        }

        for (String adId : idsToFetch) {
            String loadId = AdsMobileAdsManager.getInstance().isUseTestAdIds()
                    ? AdConstants.TEST_NATIVE_AD_ID : adId;

            AdsMobileAdsManager.getInstance().loadUnifiedNativeAd(activity, loadId, new AdCallback() {
                @Override
                public void onNativeAds(ApAdNative nativeAd) {
                    super.onNativeAds(nativeAd);
                    synchronized (loaded) {
                        if (nativeAd != null && nativeAd.getNativeAd() != null) {
                            loaded.add(nativeAd.getNativeAd());
                        }
                        remaining[0]--;
                        Log.d(TAG, "Carousel ad loaded for " + placementKey
                                + " (" + loaded.size() + " loaded, " + remaining[0] + " remaining)");
                        final boolean allDone = remaining[0] == 0;
                        final List<NativeAd> snapshot = new ArrayList<>(loaded);

                        android.app.Activity act = session.activityRef.get();
                        FrameLayout c = session.containerRef.get();
                        if (act == null || c == null || act.isFinishing() || act.isDestroyed()) {
                            for (NativeAd a : loaded) {
                                try { a.destroy(); } catch (Exception ignored) {}
                            }
                            loaded.clear();
                            return;
                        }
                        // Update adapter after every ad arrives (so user sees progress)
                        act.runOnUiThread(() -> {
                            adapter.setAds(snapshot);
                            // v1.5.25 — first ad has arrived; hide the shimmer so the
                            // newly-rendered ad is what the user sees.
                            if (!session.firstAdAttachHandled && !snapshot.isEmpty()) {
                                session.firstAdAttachHandled = true;
                                hideCarouselShimmer(session);
                            }
                            // Jump to middle of circular range so user can swipe backward
                            if (adapter.isCircular() && snapshot.size() >= 2) {
                                session.pager.setCurrentItem(adapter.getStartPosition(), false);
                            }
                            // Start sliding once we have at least 2 ads
                            if (snapshot.size() >= 2 && !session.isSliding) {
                                session.startSliding();
                                Log.d(TAG, "Carousel auto-slide started (size=" + snapshot.size()
                                        + ", interval=" + session.slideIntervalMs + "ms, circular=" + adapter.isCircular() + ")");
                            }
                            if (allDone) {
                                registerCarouselRefresh(session);
                            }
                        });
                    }
                }

                @Override
                public void onAdFailedToLoad(@androidx.annotation.NonNull ApAdError error) {
                    super.onAdFailedToLoad(error);
                    synchronized (loaded) {
                        remaining[0]--;
                        Log.w(TAG, "Carousel ad failed for " + placementKey
                                + " (" + loaded.size() + " loaded, " + remaining[0] + " remaining)");
                        if (remaining[0] == 0) {
                            android.app.Activity act = session.activityRef.get();
                            FrameLayout c = session.containerRef.get();
                            if (act == null || c == null) return;
                            final List<NativeAd> snapshot = new ArrayList<>(loaded);
                            act.runOnUiThread(() -> {
                                // v1.5.25 — every ad failed (or one succeeded but
                                // wasn't the first). Either way, the loading window
                                // is over, so hide the shimmer.
                                hideCarouselShimmer(session);
                                if (snapshot.isEmpty()) {
                                    c.setVisibility(View.GONE);
                                } else {
                                    adapter.setAds(snapshot);
                                    if (!session.firstAdAttachHandled) {
                                        session.firstAdAttachHandled = true;
                                    }
                                    if (snapshot.size() >= 2 && !session.isSliding) {
                                        session.startSliding();
                                    }
                                    registerCarouselRefresh(session);
                                }
                            });
                        }
                    }
                }
            });
        }
    }

    /**
     * Stop and hide the shimmer associated with the given carousel session, if any.
     * Safe to call multiple times — the {@code shimmerRef} is cleared after the
     * first hide so subsequent refresh cycles don't fight a (now-detached) shimmer.
     */
    private static void hideCarouselShimmer(CarouselSession session) {
        if (session == null || session.shimmerRef == null) return;
        ShimmerFrameLayout sh = session.shimmerRef.get();
        session.shimmerRef = null;
        if (sh == null) return;
        try { sh.stopShimmer(); } catch (Exception ignored) {}
        sh.setVisibility(View.GONE);
    }

    /**
     * Register the carousel with its own auto-refresh timer.
     * On each tick, all ads in the carousel reload in parallel.
     */
    private void registerCarouselRefresh(final CarouselSession session) {
        // Check per-placement carousel auto-refresh flag (default: false)
        PlacementConfig pc = placementConfigMap.get(session.placementKey);
        if (pc == null || !pc.isCarouselAutoRefreshEnabled()) {
            Log.d(TAG, "Carousel auto-refresh disabled for " + session.placementKey);
            return;
        }
        if (!autoRefreshEnabled) return;
        long refreshMs = getRefreshInterval() * 1000L;
        if (refreshMs < MIN_REFRESH_INTERVAL * 1000L) return;

        Runnable refreshTask = new Runnable() {
            @Override
            public void run() {
                // v1.5.29 — premium upgraded mid-carousel: tear down so the
                // shimmer + container stop showing.
                if (PurchaseManager.getInstance().isPurchased()) {
                    FrameLayout cc = session.containerRef.get();
                    if (cc != null) cc.setVisibility(View.GONE);
                    hideCarouselShimmer(session);
                    stopCarousel(session.tag);
                    return;
                }
                android.app.Activity act = session.activityRef.get();
                FrameLayout c = session.containerRef.get();
                if (act == null || c == null || act.isFinishing() || act.isDestroyed()
                        || !c.isAttachedToWindow()) {
                    return; // Stop refreshing
                }
                // v1.5.27/.28 — skip (but reschedule) when the carousel isn't
                // actually visible to the user. isShown() handles fragment hide()
                // (ancestor GONE); getWindowVisibility() handles activity stack
                // (host activity paused/stopped because another is in front).
                if (!c.isShown() || c.getWindowVisibility() != View.VISIBLE) {
                    Log.d(TAG, "Carousel skipped (not visible): " + session.placementKey);
                    session.slideHandler.postDelayed(this, refreshMs);
                    return;
                }
                AdUnitsConfig cfg = nativeAdMap.get(session.placementKey);
                if (cfg == null || cfg.adUnitIds.isEmpty()) return;
                Log.d(TAG, "Refreshing carousel: " + session.placementKey);
                loadCarouselAds(act, session.placementKey, cfg.adUnitIds, session.adapter, session);
                // Schedule next refresh
                session.slideHandler.postDelayed(this, refreshMs);
            }
        };
        session.slideHandler.postDelayed(refreshTask, refreshMs);
    }

    /**
     * Stop a running carousel and release its ads.
     */
    public void stopCarousel(String tag) {
        if (tag == null) return;
        CarouselSession session = activeCarousels.remove(tag);
        if (session != null) {
            session.stopSliding();
            // Cancel all scheduled refresh tasks on this handler
            session.slideHandler.removeCallbacksAndMessages(null);
            session.adapter.destroy();
            Log.d(TAG, "Carousel stopped: " + tag);
        }
    }

    /**
     * Stop every running carousel. v1.5.29 — also hides each container and
     * stops/hides its shimmer so any in-flight loading UI disappears
     * immediately (used by the premium-purchase cleanup path).
     */
    public void stopAllCarousels() {
        if (activeCarousels.isEmpty()) return;
        for (String tag : new ArrayList<>(activeCarousels.keySet())) {
            CarouselSession session = activeCarousels.get(tag);
            if (session != null) {
                FrameLayout c = session.containerRef.get();
                if (c != null) c.setVisibility(View.GONE);
                hideCarouselShimmer(session);
            }
            stopCarousel(tag);
        }
        Log.d(TAG, "Stopped ALL carousels");
    }

    private long getRefreshInterval() {
        long interval = AdSettingsStore.getRefreshInterval();
        return interval > 0 ? interval : DEFAULT_REFRESH_INTERVAL;
    }

    private void startGlobalRefreshIfNeeded() {
        if (!autoRefreshEnabled) {
            Log.d(TAG, "Auto-refresh disabled via config");
            return;
        }
        long interval = getRefreshInterval();
        if (interval < MIN_REFRESH_INTERVAL) {
            Log.d(TAG, "Auto-refresh disabled: interval " + interval + "s < " + MIN_REFRESH_INTERVAL + "s");
            return;
        }
        if (!isGlobalRefreshRunning) {
            isGlobalRefreshRunning = true;
            scheduleGlobalRefresh();
        }
    }

    private void scheduleGlobalRefresh() {
        globalRefreshHandler.removeCallbacks(globalRefreshRunnable);
        globalRefreshHandler.postDelayed(globalRefreshRunnable, getRefreshInterval() * 1000);
    }

    private void stopGlobalRefresh() {
        globalRefreshHandler.removeCallbacks(globalRefreshRunnable);
        isGlobalRefreshRunning = false;
    }

    /**
     * Refreshes all registered ad placements using swap-on-success:
     * - Loads a new ad for each placement
     * - Only replaces the old ad when the new one is ready
     * - If new ad fails to load, old ad stays visible
     */
    private void refreshAllActivePlacements() {
        if (PurchaseManager.getInstance().isPurchased()) {
            stopAllAutoRefresh();
            // v1.5.29 — also tear down active carousels so their shimmer +
            // container stop showing after purchase, even if the host fragment's
            // REMOVE_ADS receiver only knows about the single-ad tag.
            stopAllCarousels();
            return;
        }

        Iterator<Map.Entry<String, ActiveAdPlacement>> it = autoRefreshPlacements.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, ActiveAdPlacement> entry = it.next();
            ActiveAdPlacement placement = entry.getValue();

            Activity activity = placement.activityRef.get();
            FrameLayout placeHolder = placement.placeHolderRef.get();

            // Remove stale entries
            if (activity == null || activity.isFinishing() || activity.isDestroyed()
                    || placeHolder == null || !placeHolder.isAttachedToWindow()) {
                it.remove();
                Log.d(TAG, "Removed stale: " + entry.getKey());
                continue;
            }

            // v1.5.27/.28 — skip (don't remove) when the placeHolder isn't actually
            // visible to the user. Two cases need handling:
            //   1. Fragment.hide() / show() tab switching — the view stays attached
            //      but an ancestor is GONE → View.isShown() returns false.
            //   2. Activity stack — when another activity is in front, the host
            //      activity is paused/stopped but its view tree is still attached
            //      with VISIBLE flags, so isShown() returns true. The window itself
            //      is no longer visible — getWindowVisibility() reports INVISIBLE.
            // Skipping here means we stop burning impressions on background tabs
            // AND background activities while preserving the registration so the
            // next tick resumes refreshing once the user returns.
            if (!placeHolder.isShown()
                    || placeHolder.getWindowVisibility() != View.VISIBLE) {
                Log.d(TAG, "Skipped (not visible): " + entry.getKey() + " [" + placement.position + "]");
                continue;
            }

            // Swap-on-success with stagger to avoid thundering herd
            AdUnitsConfig config = nativeAdMap.get(placement.position);
            if (config == null || config.adUnitIds.isEmpty()) continue;

            String entryKey = entry.getKey();
            int layoutId = placement.layoutId;
            String position = placement.position;
            long stagger = (long) (Math.random() * AdConstants.REFRESH_STAGGER_MAX_MS);

            globalRefreshHandler.postDelayed(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                AdsMobileAdsManager.getInstance().loadAlternateNative(
                    activity, config.adUnitIds,
                    new AdCallback() {
                        @Override
                        public void onNativeAds(ApAdNative nativeAd, String unitID) {
                            if (activity.isFinishing() || activity.isDestroyed()) return;
                            AdsResponse<NativeAd> newAd = new AdsResponse<>(nativeAd.getNativeAd(), unitID);
                            preloadedAds.put(position, newAd);
                            recordLoadTime(position, unitID);
                            adStatusMap.put(position, AdStatus.LOADED);
                            showNativeAd(activity, newAd, placeHolder, layoutId);
                            Log.d(TAG, "Refreshed: " + entryKey + " [" + position + "]");
                        }

                        @Override
                        public void onAdFailedToLoad(@NonNull ApAdError error) {
                            // Keep old ad visible — do nothing
                            Log.d(TAG, "Refresh failed, keeping old: " + entryKey);
                        }
                    }
                );
            }, stagger);
        }

        if (autoRefreshPlacements.isEmpty()) {
            stopGlobalRefresh();
        }
    }

    // =========================================================
    // HELPERS
    // =========================================================

    private boolean canLoadAd(Activity activity, List<String> adIds) {
        return !adIds.isEmpty()
                && NetworkUtils.isNetworkAvailable(activity)
                && ConsentManager.getInstance(activity).canRequestAds();
    }

    private void hideAdViews(FrameLayout placeHolder, ShimmerFrameLayout shimmer) {
        if (placeHolder != null) placeHolder.setVisibility(View.GONE);
        if (shimmer != null) {
            shimmer.stopShimmer();
            shimmer.setVisibility(View.GONE);
        }
    }

}