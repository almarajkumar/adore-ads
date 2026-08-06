package com.adoreapps.ai.ads.settings;

/**
 * Centralized constants for the Adore Ads library.
 * All timing, expiry, and test ad ID values live here.
 */
public final class AdConstants {

    private AdConstants() {}

    /** Ad expiry duration — AdMob invalidates ads after ~60 min; we expire at 55 min. */
    public static final long AD_EXPIRY_MS = 55 * 60 * 1000L;

    public static final long MIN_REFRESH_INTERVAL_SECONDS = 15L;
    public static final long DEFAULT_REFRESH_INTERVAL_SECONDS = 20L;
    public static final long DEFAULT_INTERSTITIAL_COOLDOWN_SECONDS = 30L;
    public static final long LOADING_DIALOG_TIMEOUT_MS = 15_000L;
    public static final long AD_LOAD_TIMEOUT_MS = 10_000L;

    public static final int POOL_MAX_RETRY_ATTEMPTS = 3;
    public static final long POOL_RETRY_BASE_DELAY_MS = 30_000L;
    /**
     * Warm-buffer size per default-ad-pool format (native / interstitial; reward pool is
     * disabled at the app level). Kept at 1 so the pool holds a single ready house ad
     * instead of continuously re-warming two — halves the request volume on the
     * default_* units (which showed high requests / low show-rate) while still providing
     * an instant fallback when a placement fails to fill.
     */
    public static final int POOL_MAX_CACHE_SIZE = 1;

    public static final long REFRESH_STAGGER_MAX_MS = 5_000L;
    /**
     * Overall budget (ms) for one interstitial placement request to produce a shown ad — the
     * whole waterfall (priority-1 → priority-2 → …) runs inside this single window, not per
     * attempt. When it elapses the request gives up (cached default-pool ad or navigate) and
     * any later fill is salvaged for the next placement. A ceiling, not a typical wait.
     */
    public static final long DEFAULT_INTERSTITIAL_TIMEOUT_MS = 60_000L;
    /**
     * Overall budget (ms) for one rewarded placement request to produce a shown ad — same
     * on-demand model as interstitial: the whole waterfall runs inside this single window,
     * a fill that lands after it is salvaged for the next request, and give-up surfaces a
     * load failure (the app shows an "Ad not available" toast). Never preloaded.
     */
    public static final long DEFAULT_REWARD_TIMEOUT_MS = 60_000L;

    public static final String PREF_INTERSTITIAL_COOLDOWN_END = "adore_interstitial_cooldown_end";

    public static final int FULL_SCREEN_COUNTDOWN_SECONDS = 5;

    // Google-provided sample ad unit IDs — same on legacy and next-gen SDK.
    public static final String TEST_BANNER_AD_ID = "ca-app-pub-3940256099942544/9214589741";
    public static final String TEST_INTERSTITIAL_AD_ID = "ca-app-pub-3940256099942544/1033173712";
    public static final String TEST_NATIVE_AD_ID = "ca-app-pub-3940256099942544/2247696110";
    public static final String TEST_REWARD_AD_ID = "ca-app-pub-3940256099942544/5224354917";
    public static final String TEST_APP_OPEN_AD_ID = "ca-app-pub-3940256099942544/9257395921";
}
