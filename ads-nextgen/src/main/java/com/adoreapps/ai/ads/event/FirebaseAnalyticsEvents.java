package com.adoreapps.ai.ads.event;

import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import com.adoreapps.ai.ads.event.AdType;
import com.adoreapps.ai.ads.core.NetworkUtils;
import com.applovin.mediation.MaxAd;
import com.facebook.appevents.AppEventsConstants;
import com.facebook.appevents.AppEventsLogger;
import com.google.firebase.analytics.FirebaseAnalytics;

public class FirebaseAnalyticsEvents {
    private static FirebaseAnalyticsEvents instance;
    private AppEventsLogger appEventsLogger;
    private boolean facebookEnabled = true;

    public static final String AD_PLATFORM_ADMOB = "admob_sdk";
    Context context;

    private FirebaseAnalyticsEvents() {
    }

    public static synchronized FirebaseAnalyticsEvents getInstance() {
        if (instance == null) {
            instance = new FirebaseAnalyticsEvents();
        }
        return instance;
    }

    public void init(Context context) {
        // Always keep the Application context so getInstance() can survive
        // Activity restarts and host apps that don't extend AdoreAppsAdsApplication.
        this.context = context != null ? context.getApplicationContext() : null;
        if (facebookEnabled) {
            try {
                appEventsLogger = AppEventsLogger.newLogger(context);
            } catch (Exception e) {
                Log.w("FirebaseAnalyticsEvents", "Facebook SDK init failed: " + e.getMessage());
                appEventsLogger = null;
            }
        }
    }

    /**
     * Centralized null-safe access to {@link FirebaseAnalytics}. Returns {@code null}
     * (and logs once) when either the analytics helper was never initialized OR the
     * host app's FirebaseApp isn't configured. Every {@code logEvent}/etc. caller
     * routes through this — callers are written defensively as
     * {@code FirebaseAnalytics fa = firebaseSafe(); if (fa != null) fa.logEvent(...)}.
     *
     * <p>Why: prior to v1.5.35 the library's analytics helper assumed
     * {@link #init(Context)} would always be called by the host's Application class
     * (AdoreAppsAdsApplication did this; custom Application classes typically
     * didn't). Host apps with a custom Application crashed in
     * {@code FirebaseAnalytics.getInstance(null)} on the first logEvent. The
     * automatic init was added in {@code AdoreAds.init} in the same release, but
     * this guard remains as a safety net for any edge case where the Context still
     * isn't available (e.g. tests, weird init orders).
     */
    private FirebaseAnalytics firebaseSafe() {
        Context ctx = context;
        if (ctx == null) {
            Log.w("FirebaseAnalyticsEvents",
                    "Analytics helper not initialized — call AdoreAds.init(application, config) before logging events. Skipping event.");
            return null;
        }
        try {
            return FirebaseAnalytics.getInstance(ctx);
        } catch (Exception e) {
            Log.w("FirebaseAnalyticsEvents",
                    "FirebaseAnalytics.getInstance() threw — likely FirebaseApp not initialized for this package: " + e);
            return null;
        }
    }

    /**
     * Enable or disable Facebook event logging.
     * When disabled, only Firebase Analytics events are logged.
     */
    public void setFacebookEnabled(boolean enabled) {
        this.facebookEnabled = enabled;
        if (!enabled) {
            appEventsLogger = null;
        } else if (context != null && appEventsLogger == null) {
            try {
                appEventsLogger = AppEventsLogger.newLogger(context);
            } catch (Exception ignored) {}
        }
    }

    public boolean isFacebookEnabled() {
        return facebookEnabled;
    }

    private void logFbEvent(String eventName, Bundle params) {
        if (appEventsLogger != null) {
            appEventsLogger.logEvent(eventName, params);
        }
    }

    private void logFbEvent(String eventName, double value, Bundle params) {
        if (appEventsLogger != null) {
            appEventsLogger.logEvent(eventName, value, params);
        }
    }

    private void logFbEvent(String eventName) {
        if (appEventsLogger != null) {
            appEventsLogger.logEvent(eventName);
        }
    }

    public void logEvent(String eventName, String screenName) {
        Bundle bundle = new Bundle();
        bundle.putString(FirebaseAnalytics.Param.SCREEN_NAME, screenName);
        Log.i("picshiner_analytics_event", "Event: " + eventName);
        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent(eventName, bundle); }
    }

    public void logEvent(String eventName) {
        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent(eventName, null); }
        logFbEvent(eventName);
    }

    public void logAdEvent(String event, String adType, String adUnitId) {
        Bundle bundle = new Bundle();
        bundle.putString(FirebaseAnalytics.Param.AD_FORMAT, adType);
        bundle.putString(FirebaseAnalytics.Param.AD_SOURCE, "admob");
        bundle.putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId);
        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent(event, bundle); }

        Bundle fbBundle = new Bundle();
        fbBundle.putString(AppEventsConstants.EVENT_PARAM_AD_TYPE, adType);
        fbBundle.putString(FirebaseAnalytics.Param.AD_SOURCE, "admob");
        fbBundle.putString(FirebaseAnalytics.Param.AD_UNIT_NAME, adUnitId);
        logFbEvent(event, fbBundle);
    }

    public void logToolClickEvent(String toolName, String toolItem) {
        Bundle bundle = new Bundle();
        bundle.putString(FirebaseAnalytics.Param.ITEM_NAME, toolName);
        bundle.putString(FirebaseAnalytics.Param.ITEM_ID, toolItem);
        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("select_feature", bundle); }

        Bundle fbBundle = new Bundle();
        fbBundle.putString(AppEventsConstants.EVENT_PARAM_CONTENT, toolName);
        fbBundle.putString(AppEventsConstants.EVENT_PARAM_CONTENT_ID, toolItem);
        logFbEvent("select_feature", fbBundle);
    }

    /**
     * Backward-compatible overload without an explicit placement key.
     * Delegates to the placement-aware variant with {@code placementKey = null}.
     */
    public void logPaidAdImpression(
            Context context,
            long valueMicros,
            int precisionType,
            String currencyCode,
            String adUnitId,
            String adSourceName,
            AdType adType) {
        logPaidAdImpression(context, null, valueMicros, precisionType, currencyCode,
                adUnitId, adSourceName, adType);
    }

    /**
     * Next-gen variant of {@code logPaidAdImpression} that takes primitive paid-event
     * data instead of legacy GMA {@code AdValue}/{@code ResponseInfo} types (those are
     * not reliably available in the next-gen module).
     */
    public void logPaidAdImpression(
            Context context,
            String placementKey,
            long valueMicros,
            int precisionType,
            String currencyCode,
            String adUnitId,
            String adSourceName,
            AdType adType) {
        logPaidAdImpressionValue(
                context,
                placementKey,
                valueMicros,
                precisionType,
                currencyCode,
                adUnitId,
                null,
                AD_PLATFORM_ADMOB,
                null,
                adType,
                adSourceName
        );
    }

    private void logPaidAdImpressionValue(
            Context context,
            String placementKey,
            double value,
            int precision,
            String currencyCode,
            String adUnitId,
            String network,
            String mediationProvider,
            String adSourceUnitId,
            AdType adType,
            String adSource) {
        double valueData = value / 1000000.0;
        String currency = currencyCode != null && !currencyCode.isEmpty() ? currencyCode : "USD";

        // Ad revenue must reach Firebase exactly ONCE per impression: the automatic ad_impression the
        // Google Mobile Ads SDK logs through the AdMob <-> Firebase link. GA4 "Total ad revenue" and
        // Google Ads read value/currency, so these custom events carry the amount under other keys
        // (for BigQuery/BI only). Never put value/currency here and never log a manual ad_impression:
        // that doubled GA4 ad revenue in 1.0.67-1.0.73.
        Bundle params = new Bundle();
        params.putDouble("revenue", valueData);
        params.putString("revenue_currency", currency);
        params.putInt("precision", precision);
        params.putString("adunitid", adUnitId);
        params.putString("network", network);
        params.putString("ad_platform", mediationProvider);
        params.putString("ad_source_unit_id", adSourceUnitId);
        params.putString("ad_format", adType.toString());
        params.putString("ad_source", adSource);
        params.putString("placement_key", placementKey);

        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("paid_ad_impression_value", params); }
        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("paid_ad_impression", params); }

        Bundle fbParams = new Bundle();
        fbParams.putString(AppEventsConstants.EVENT_PARAM_CURRENCY, currency);
        fbParams.putString("ad_format", adType.toString());
        fbParams.putString("ad_source", adSource);
        fbParams.putString("ad_platform", mediationProvider);
        fbParams.putString("adunitid", adUnitId);
        fbParams.putString("network", network);
        fbParams.putString("placement_key", placementKey);
        logFbEvent("paid_ad_impression", valueData, fbParams);
    }

    public void logAdImpressionValue(
            Context context,
            String adUnitId,
            String network,
            AdType adType) {
        Bundle params = new Bundle();
        params.putString("adunitid", adUnitId);
        params.putString("network", network);
        params.putString("ad_format", adType.toString());
        logAdImpression(network, adUnitId, adType.toString());
        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("track_ad_impression", params); }
        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("ad_impression_custom", params); }
        logFbEvent("ad_impression_custom", params);
    }

    public void logAdImpression(String adPlatform, String adUnitId, String adFormat) {
        Bundle params = new Bundle();
        params.putString("ad_platform", adPlatform);
        params.putString("ad_format", adFormat);
        params.putString("ad_unit_id", adUnitId);
        logFbEvent("ad_impression", params);
    }

    public void trackAdRequest(
            Context context,
            String adPlatform,
            String adUnitId,
            AdType adType) {
        Log.i("FirebaseAnalyticsEvents",
                String.format("trackAdRequest adPlatform:%s  - adUnitId: %s  -  adType: %s",
                        adPlatform, logAdUnit(adUnitId), adType.toString()));

        Bundle bundle = new Bundle();
        bundle.putString("ad_platform", adPlatform);
        bundle.putString("adunitid", adUnitId);
        bundle.putBoolean("network_status", NetworkUtils.isNetworkAvailable(context));
        bundle.putString("ad_format", adType.toString());

        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("track_ad_request", bundle); }
        logFbEvent("track_ad_request", bundle);
    }

    public void trackAdMatchedRequest(
            Context context,
            String adPlatform,
            String adUnitId,
            AdType adType,
            String adSourceName) {
        Bundle bundle = new Bundle();
        bundle.putString("ad_platform", adPlatform);
        bundle.putString("adunitid", adUnitId);
        bundle.putBoolean("network_status", NetworkUtils.isNetworkAvailable(context));
        bundle.putString("ad_format", adType.toString());

        if (adSourceName != null) {
            Log.i("FirebaseAnalyticsEvents",
                    String.format("trackAdMatchedRequest adPlatform:%s  - adUnitId: %s  -  adType: %s  -  adSource: %s",
                            adPlatform, logAdUnit(adUnitId), adType.toString(),
                            adSourceName));
            bundle.putString("ad_source", adSourceName);
            bundle.putString("ad_source_unit_id", null);
        } else {
            Log.i("FirebaseAnalyticsEvents",
                    String.format("trackAdMatchedRequest adPlatform:%s  - adUnitId: %s  -  adType: %s  - adSourceName is null",
                            adPlatform, logAdUnit(adUnitId), adType.toString()));
        }

        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("track_ad_matched_request", bundle); }
        logFbEvent("track_ad_matched_request", bundle);
    }

    public void trackAdMatchedRequest(
            Context context,
            String adPlatform,
            String adUnitId,
            AdType adType,
            MaxAd adValue) {
        Log.i("FirebaseAnalyticsEvents",
                String.format("trackAdMatchedRequest adPlatform:%s  - adUnitId: %s  -  adType: %s  -  adSourceUnitId: %s  -  adSource: %s",
                        adPlatform, logAdUnit(adUnitId), adType.toString(),
                        adValue.getNetworkPlacement(), adValue.getNetworkName()));

        Bundle bundle = new Bundle();
        bundle.putString("ad_platform", adPlatform);
        bundle.putString("adunitid", adUnitId);
        bundle.putBoolean("network_status", NetworkUtils.isNetworkAvailable(context));
        bundle.putString("ad_format", adType.toString());
        bundle.putString("ad_source", adValue.getNetworkName());
        bundle.putString("ad_source_unit_id", adValue.getNetworkPlacement());

        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("track_ad_matched_request", bundle); }
    }

    public void logClickAdsEvent(Context context, String adUnitId) {
        Log.d("FirebaseAnalyticsEvents",
                String.format("User click ad for ad unit %s.", logAdUnit(adUnitId)));

        Bundle bundle = new Bundle();
        bundle.putString("ad_unit_id", adUnitId);
        { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("event_user_click_ads", bundle); }
        logFbEvent("event_user_click_ads", bundle);
    }

    // =========================================================
    // FILL-RATE ANALYTICS
    // =========================================================

    public void logAdRequestSent(Context ctx, String adUnitId, AdType adType) {
        Bundle bundle = new Bundle();
        bundle.putString("ad_unit_id", adUnitId);
        bundle.putString("ad_format", adType.toString());
        FirebaseAnalytics.getInstance(ctx != null ? ctx : context).logEvent("ad_request_sent", bundle);
    }

    public void logAdRequestFilled(Context ctx, String adUnitId, AdType adType) {
        Bundle bundle = new Bundle();
        bundle.putString("ad_unit_id", adUnitId);
        bundle.putString("ad_format", adType.toString());
        FirebaseAnalytics.getInstance(ctx != null ? ctx : context).logEvent("ad_request_filled", bundle);
    }

    public void logAdShowSuccess(Context ctx, String adUnitId, AdType adType) {
        Bundle bundle = new Bundle();
        bundle.putString("ad_unit_id", adUnitId);
        bundle.putString("ad_format", adType.toString());
        FirebaseAnalytics.getInstance(ctx != null ? ctx : context).logEvent("ad_show_success", bundle);
    }

    public void logAdShowFailed(Context ctx, String adUnitId, AdType adType, String reason) {
        Bundle bundle = new Bundle();
        bundle.putString("ad_unit_id", adUnitId != null ? adUnitId : "unknown");
        bundle.putString("ad_format", adType.toString());
        bundle.putString("failure_reason", reason != null ? reason : "unknown");
        if (ctx != null) {
            FirebaseAnalytics.getInstance(ctx).logEvent("ad_show_failed", bundle);
        } else if (context != null) {
            { FirebaseAnalytics __fa = firebaseSafe(); if (__fa != null) __fa.logEvent("ad_show_failed", bundle); }
        }
    }

    // =========================================================
    // PLACEMENT-AWARE ANALYTICS (v1.5.4)
    // Standard ad lifecycle events with placement_key for funnel analysis.
    // Filter Firebase Analytics by placement_key to see per-position metrics.
    // =========================================================

    public static final class AdEvent {
        public static final String REQUEST       = "ad_request";        // load started
        public static final String LOAD_SUCCESS  = "ad_load_success";   // load filled
        public static final String LOAD_FAILED   = "ad_load_failed";    // load error
        public static final String SHOW          = "ad_show";           // ad displayed
        public static final String SHOW_FAILED   = "ad_show_failed";    // show error
        public static final String IMPRESSION    = "ad_impression";     // viewable
        public static final String CLICK         = "ad_click";          // user clicked
        public static final String DISMISSED     = "ad_dismissed";      // user closed
        public static final String REWARD_EARNED = "ad_reward_earned";  // reward granted
        public static final String CACHE_HIT     = "ad_cache_hit";      // preload used
        public static final String FALLBACK_USED = "ad_fallback_used";  // pool/backup used
        public static final String SHOW_BLOCKED  = "ad_show_blocked";   // gated by cooldown/premium/etc.
        public static final String SKIPPED       = "ad_skipped";        // user skipped
        // A filled ad that was destroyed WITHOUT ever being displayed. Until this existed the
        // only way to spot a wasted fill was the absence of an ad_show after an ad_load_success,
        // which is ambiguous — a killed process looks identical. This makes the waste explicit
        // and, via wasted_reason, says which mechanism burned it.
        public static final String WASTED        = "ad_wasted";         // filled, never shown
        // Impression-level ad revenue, routed through the placement choke point so a single
        // listener sees earnings with the placement attached. The sink's onAdPaid still fires
        // independently (paid_ad_impression) — this is additive. In Firebase neither carries
        // value/currency: only the automatic ad_impression may (see firebaseParams).
        public static final String PAID          = "ad_paid";           // revenue reported
        private AdEvent() {}
    }

    /** Why a filled ad was thrown away unshown. Values for {@code wasted_reason}. */
    public static final class WastedReason {
        /** Sat in the preload cache past the expiry window. */
        public static final String EXPIRED       = "expired";
        /** The screen went away while the ad was in flight or still cached. */
        public static final String SCREEN_LEFT   = "screen_left";
        /** Cache dropped explicitly (clear()/placement reset). */
        public static final String CACHE_CLEARED = "cache_cleared";
        /** A concurrent load won the cache slot; this one had nowhere to go. */
        public static final String DUPLICATE     = "duplicate";
        /** A cached set was too small to use (carousel needs at least two). */
        public static final String INCOMPLETE_SET = "incomplete_set";
        private WastedReason() {}
    }

    /**
     * Log a placement-aware ad event with standard fields.
     * <p>
     * Common parameters logged:
     * <ul>
     *     <li>{@code placement_key} — e.g. "INTER_HOME"</li>
     *     <li>{@code ad_format} — INTERSTITIAL / NATIVE / REWARDED / BANNER / APP_OPEN</li>
     *     <li>{@code ad_unit_id} — actual AdMob ad unit ID</li>
     *     <li>{@code ad_platform} — admob_sdk</li>
     * </ul>
     * Use {@link #logPlacementEvent(Context, String, String, String, AdType, Bundle)} to add extras
     * (e.g. {@code error_code}, {@code latency_ms}, {@code fallback_type}, {@code block_reason}).
     */
    public void logPlacementEvent(Context ctx, String eventName, String placementKey,
                                   String adUnitId, AdType adFormat) {
        logPlacementEvent(ctx, eventName, placementKey, adUnitId, adFormat, null);
    }

    /**
     * Log a placement-aware event with custom extras (error_code, latency_ms, etc.).
     */
    public void logPlacementEvent(Context ctx, String eventName, String placementKey,
                                   String adUnitId, AdType adFormat, Bundle extras) {
        Context c = ctx != null ? ctx : context;
        if (c == null) return;
        Bundle params = new Bundle();
        if (extras != null) params.putAll(extras);
        params.putString("placement_key", placementKey != null ? placementKey : "unknown");
        params.putString("ad_format", adFormat != null ? adFormat.toString() : "unknown");
        params.putString("ad_unit_id", adUnitId != null ? adUnitId : "unknown");
        params.putString("ad_platform", AD_PLATFORM_ADMOB);
        FirebaseAnalytics fa = FirebaseAnalytics.getInstance(c);
        // Firebase gets a copy without value/currency on ad_paid; the listener below still gets the
        // full bundle (value_micros + currency feed the backend P&L and the Taichi events).
        Bundle fbParams = firebaseParams(eventName, params);
        fa.logEvent(firebaseName(eventName), fbParams);
        // The placement's own view / click event from its config (e.g. home_ad_banner_view,
        // home_ad_banner_click): logged on its impression / click, with the same parameters.
        String custom = customEventName(eventName, placementKey, adFormat);
        if (custom != null) fa.logEvent(custom, fbParams);

        // Tee to the host app, if it registered a listener. Every placement-aware ad event in the
        // SDK passes through here, so one listener sees the whole funnel — request, fill, cache
        // hit, show, impression, click, waste — already tagged with the placement. Firebase
        // logging above is unaffected: this is an addition, never a replacement.
        PlacementEventListener l = placementEventListener;
        if (l != null) {
            try {
                l.onPlacementEvent(eventName, placementKey, adUnitId,
                        adFormat != null ? adFormat.toString() : null, params);
            } catch (Throwable t) {
                // A misbehaving listener must never break ad delivery.
                android.util.Log.w("AdEvent", "placement event listener threw: " + t);
            }
        }

        if (BuildLog.ENABLED) {
            android.util.Log.d("AdEvent", eventName + " | placement=" + placementKey
                    + " format=" + adFormat + " unit=" + adUnitId);
        }
    }

    /**
     * Firebase name for an SDK event. {@code ad_click} is one of Firebase Analytics' reserved
     * event names (AdMob's automatic event): a manual logEvent with it is silently dropped, so
     * no ad click ever reached Analytics. It goes to Firebase as {@code ad_clicked}; the
     * placement listener (and so the host's own backend) still receives {@code ad_click}.
     */
    static String firebaseName(String eventName) {
        if (AdEvent.CLICK.equals(eventName)) return "ad_clicked";
        // ad_impression belongs to the Google Mobile Ads SDK: it logs it automatically, with the
        // revenue, through the AdMob <-> Firebase link. Ad revenue (and the impression count) must be
        // logged exactly once, so our own impression goes to Firebase under another name. The
        // listener still receives ad_impression.
        if (AdEvent.IMPRESSION.equals(eventName)) return "ad_impression_placement";
        return eventName;
    }

    /**
     * The Firebase copy of a placement event. For {@code ad_paid}: no {@code value} / {@code currency}
     * (only the automatic ad_impression may carry ad revenue, or GA4 and Google Ads count it twice);
     * the currency moves to {@code revenue_currency}, and {@code value_micros} stays for BigQuery.
     * Every other event is passed through unchanged.
     */
    static Bundle firebaseParams(String eventName, Bundle params) {
        if (!AdEvent.PAID.equals(eventName)) return params;
        Bundle b = new Bundle(params);
        b.remove("value");
        String currency = b.getString("currency");
        b.remove("currency");
        if (currency != null) b.putString("revenue_currency", currency);
        return b;
    }

    /** Custom event names Firebase accepts: letter first, then letters / digits / _, max 40. */
    private static final java.util.regex.Pattern VALID_EVENT_NAME =
            java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,39}");

    /**
     * The placement's configured view_event (on an impression) or click_event (on a click), or
     * null when it has none, it's not one of those two events, or the name isn't usable.
     * Before 1.0.73 only picture-in-picture ads logged these; every other format ignored them.
     */
    @androidx.annotation.Nullable
    private static String customEventName(String eventName, String placementKey, AdType adFormat) {
        boolean view = AdEvent.IMPRESSION.equals(eventName);
        boolean click = AdEvent.CLICK.equals(eventName);
        if ((!view && !click) || placementKey == null) return null;
        com.adoreapps.ai.ads.PlacementConfig pc = placementConfig(placementKey, adFormat);
        if (pc == null) return null;
        String name = view ? pc.getViewEventName() : pc.getClickEventName();
        if (name == null) return null;
        name = name.trim();
        if (!VALID_EVENT_NAME.matcher(name).matches()) return null;
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("firebase_") || lower.startsWith("google_") || lower.startsWith("ga_")) return null;
        // Never re-log one of the SDK's own funnel events under the custom name.
        if (lower.equals(eventName) || lower.equals("ad_click") || lower.equals("ad_impression")) return null;
        return name;
    }

    @androidx.annotation.Nullable
    private static com.adoreapps.ai.ads.PlacementConfig placementConfig(String key, AdType format) {
        try {
            if (format == AdType.BANNER) return com.adoreapps.ai.ads.manager.BannerAdManager.INSTANCE.getPlacementConfig(key);
            if (format == AdType.NATIVE) return com.adoreapps.ai.ads.manager.NativeAdManager.INSTANCE.getPlacementConfig(key);
            if (format == AdType.INTERSTITIAL) return com.adoreapps.ai.ads.manager.InterstitialAdManager.INSTANCE.getPlacementConfig(key);
            if (format == AdType.REWARDED) return com.adoreapps.ai.ads.manager.RewardAdManager.INSTANCE.getPlacementConfig(key);
        } catch (Throwable ignored) {
            // Analytics must never break ad delivery.
        }
        return null;
    }

    /**
     * Receives every placement-aware ad event the SDK emits. Register one to mirror the ad funnel
     * somewhere else — your own backend, a debug overlay, a session summary.
     *
     * <p>Called on whatever thread produced the event (ad callbacks arrive on background threads),
     * so implementations must be thread-safe and must not block: queue and batch, never do network
     * I/O inline.
     */
    public interface PlacementEventListener {
        /**
         * @param eventName  one of the {@link AdEvent} constants
         * @param placementKey placement the event belongs to, may be null for global events
         * @param adUnitId   ad unit involved, may be null (e.g. a blocked show)
         * @param adFormat   NATIVE / INTERSTITIAL / REWARDED / BANNER / APP_OPEN, may be null
         * @param params     the full parameter bundle, including any extras such as
         *                   {@code latency_ms}, {@code error_code}, {@code wasted_reason}
         */
        void onPlacementEvent(String eventName, String placementKey, String adUnitId,
                              String adFormat, Bundle params);
    }

    private volatile PlacementEventListener placementEventListener;

    /** Register (or clear, with null) the mirror for placement events. */
    public void setPlacementEventListener(PlacementEventListener listener) {
        this.placementEventListener = listener;
    }

    /**
     * A filled ad was destroyed without ever being displayed.
     *
     * @param reason one of the {@link WastedReason} constants — the mechanism that burned it
     */
    /**
     * Impression-level revenue for one ad, tagged with its placement.
     *
     * <p>Values are AdMob estimates — {@code precision} says how much to trust each one
     * (ESTIMATED / PUBLISHER_PROVIDED / PRECISE / UNKNOWN). Micros are 1/1,000,000 of the
     * currency unit, and {@code currency} is whatever AdMob reports for the account, so never
     * assume USD when summing.
     */
    public void logPaid(Context ctx, String placementKey, String adUnitId, AdType adFormat,
                        long valueMicros, String currencyCode, String precision, String adSource) {
        Bundle b = new Bundle();
        b.putLong("value_micros", valueMicros);
        b.putDouble("value", valueMicros / 1000000.0);
        b.putString("currency", currencyCode != null && !currencyCode.isEmpty() ? currencyCode : "USD");
        b.putString("precision", precision != null ? precision : "UNKNOWN");
        if (adSource != null) b.putString("ad_source", adSource);
        logPlacementEvent(ctx, AdEvent.PAID, placementKey, adUnitId, adFormat, b);
    }

    public void logWasted(Context ctx, String placementKey, String adUnitId,
                          AdType adFormat, String reason) {
        Bundle b = new Bundle();
        b.putString("wasted_reason", reason != null ? reason : "unknown");
        logPlacementEvent(ctx, AdEvent.WASTED, placementKey, adUnitId, adFormat, b);
    }

    public void logRequest(Context ctx, String placementKey, String adUnitId, AdType adFormat) {
        logPlacementEvent(ctx, AdEvent.REQUEST, placementKey, adUnitId, adFormat);
    }

    public void logLoadSuccess(Context ctx, String placementKey, String adUnitId, AdType adFormat, long latencyMs) {
        Bundle b = new Bundle();
        if (latencyMs >= 0) b.putLong("latency_ms", latencyMs);
        logPlacementEvent(ctx, AdEvent.LOAD_SUCCESS, placementKey, adUnitId, adFormat, b);
    }

    public void logLoadFailed(Context ctx, String placementKey, String adUnitId, AdType adFormat,
                               int errorCode, String errorMessage, long latencyMs) {
        Bundle b = new Bundle();
        b.putInt("error_code", errorCode);
        b.putString("error_message", errorMessage != null ? errorMessage : "unknown");
        if (latencyMs >= 0) b.putLong("latency_ms", latencyMs);
        logPlacementEvent(ctx, AdEvent.LOAD_FAILED, placementKey, adUnitId, adFormat, b);
    }

    public void logShow(Context ctx, String placementKey, String adUnitId, AdType adFormat) {
        logPlacementEvent(ctx, AdEvent.SHOW, placementKey, adUnitId, adFormat);
    }

    public void logShowFailed(Context ctx, String placementKey, String adUnitId, AdType adFormat,
                               int errorCode, String errorMessage) {
        Bundle b = new Bundle();
        b.putInt("error_code", errorCode);
        b.putString("error_message", errorMessage != null ? errorMessage : "unknown");
        logPlacementEvent(ctx, AdEvent.SHOW_FAILED, placementKey, adUnitId, adFormat, b);
    }

    public void logImpression(Context ctx, String placementKey, String adUnitId, AdType adFormat) {
        logPlacementEvent(ctx, AdEvent.IMPRESSION, placementKey, adUnitId, adFormat);
    }

    public void logClick(Context ctx, String placementKey, String adUnitId, AdType adFormat) {
        logPlacementEvent(ctx, AdEvent.CLICK, placementKey, adUnitId, adFormat);
    }

    public void logDismissed(Context ctx, String placementKey, String adUnitId, AdType adFormat) {
        logPlacementEvent(ctx, AdEvent.DISMISSED, placementKey, adUnitId, adFormat);
    }

    public void logRewardEarned(Context ctx, String placementKey, String adUnitId,
                                 String rewardType, int rewardAmount) {
        Bundle b = new Bundle();
        b.putString("reward_type", rewardType != null ? rewardType : "unknown");
        b.putInt("reward_amount", rewardAmount);
        logPlacementEvent(ctx, AdEvent.REWARD_EARNED, placementKey, adUnitId, AdType.REWARDED, b);
    }

    public void logCacheHit(Context ctx, String placementKey, String adUnitId, AdType adFormat) {
        logPlacementEvent(ctx, AdEvent.CACHE_HIT, placementKey, adUnitId, adFormat);
    }

    /**
     * @param fallbackType "default_pool" | "native_backup" | "interstitial_fallback"
     */
    public void logFallbackUsed(Context ctx, String placementKey, String adUnitId,
                                 AdType adFormat, String fallbackType) {
        Bundle b = new Bundle();
        b.putString("fallback_type", fallbackType != null ? fallbackType : "unknown");
        logPlacementEvent(ctx, AdEvent.FALLBACK_USED, placementKey, adUnitId, adFormat, b);
    }

    /**
     * @param blockReason "cooldown" | "premium" | "no_consent" | "ads_disabled" | "no_network" |
     *                   "activity_destroyed" | "no_placement" | "disabled"
     */
    public void logShowBlocked(Context ctx, String placementKey, AdType adFormat, String blockReason) {
        Bundle b = new Bundle();
        b.putString("block_reason", blockReason != null ? blockReason : "unknown");
        logPlacementEvent(ctx, AdEvent.SHOW_BLOCKED, placementKey, null, adFormat, b);
    }

    public void logSkipped(Context ctx, String placementKey, String adUnitId, AdType adFormat,
                            long secondsBeforeSkip) {
        Bundle b = new Bundle();
        b.putLong("seconds_before_skip", secondsBeforeSkip);
        logPlacementEvent(ctx, AdEvent.SKIPPED, placementKey, adUnitId, adFormat, b);
    }

    private static final class BuildLog {
        static final boolean ENABLED = true;  // flip to false in production
    }

    private static String logAdUnit(String adUnitId) {
        return adUnitId == null ? "null" : adUnitId;
    }
}
