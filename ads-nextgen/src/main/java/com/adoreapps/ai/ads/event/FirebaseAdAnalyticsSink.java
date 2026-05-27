package com.adoreapps.ai.ads.event;

import android.content.Context;
import android.util.Log;

import com.adoreapps.ai.ads.event.AdAnalytics;
import com.adoreapps.ai.ads.event.AdImpressionEvent;
import com.adoreapps.ai.ads.event.AdType;

/**
 * Bridges the shared {@link AdAnalytics.Sink} seam (from {@code :ads-core}) to the
 * next-gen Firebase analytics helper.
 *
 * <p>The next-gen module converts its SDK-specific paid/impression payloads into the
 * SDK-neutral {@link AdImpressionEvent} and forwards lifecycle callbacks here. This
 * sink delegates each to the closest {@link FirebaseAnalyticsEvents} method.
 *
 * <p>Install via {@code AdAnalytics.setSink(new FirebaseAdAnalyticsSink())}. All
 * methods are defensively null-guarded and never throw — analytics must never break
 * the ad flow.
 */
public final class FirebaseAdAnalyticsSink implements AdAnalytics.Sink {

    private static final String TAG = "FirebaseAdAnalyticsSink";

    private FirebaseAnalyticsEvents events() {
        return FirebaseAnalyticsEvents.getInstance();
    }

    @Override
    public void onAdRequest(Context context, AdType adType, String adUnitId) {
        if (adType == null) return;
        try {
            FirebaseAnalyticsEvents e = events();
            e.trackAdRequest(context, FirebaseAnalyticsEvents.AD_PLATFORM_ADMOB, adUnitId, adType);
            e.logAdRequestSent(context, adUnitId, adType);
        } catch (Throwable t) {
            Log.w(TAG, "onAdRequest failed: " + t);
        }
    }

    @Override
    public void onAdLoaded(Context context, AdType adType, String adUnitId) {
        if (adType == null) return;
        try {
            events().logAdRequestFilled(context, adUnitId, adType);
        } catch (Throwable t) {
            Log.w(TAG, "onAdLoaded failed: " + t);
        }
    }

    @Override
    public void onAdImpression(Context context, AdImpressionEvent event) {
        if (event == null || event.getAdType() == null) return;
        try {
            String network = event.getMediationAdapter();
            events().logAdImpressionValue(context, event.getAdUnitId(), network, event.getAdType());
        } catch (Throwable t) {
            Log.w(TAG, "onAdImpression failed: " + t);
        }
    }

    @Override
    public void onAdPaid(Context context, AdImpressionEvent event) {
        if (event == null || event.getAdType() == null) return;
        try {
            events().logPaidAdImpression(
                    context,
                    event.getValueMicros(),
                    0, // AdImpressionEvent carries precision as a String, not an int code
                    event.getCurrencyCode(),
                    event.getAdUnitId(),
                    event.getMediationAdapter(),
                    event.getAdType());
        } catch (Throwable t) {
            Log.w(TAG, "onAdPaid failed: " + t);
        }
    }

    @Override
    public void onAdClicked(Context context, AdType adType, String adUnitId) {
        try {
            events().logClickAdsEvent(context, adUnitId);
            if (adType != null) {
                events().logAdEvent(FirebaseAnalyticsEvents.AdEvent.CLICK, adType.name(), adUnitId);
            }
        } catch (Throwable t) {
            Log.w(TAG, "onAdClicked failed: " + t);
        }
    }

    @Override
    public void onAdClosed(Context context, AdType adType, String adUnitId) {
        if (adType == null) return;
        try {
            events().logAdEvent(FirebaseAnalyticsEvents.AdEvent.DISMISSED, adType.name(), adUnitId);
        } catch (Throwable t) {
            Log.w(TAG, "onAdClosed failed: " + t);
        }
    }

    @Override
    public void onAdShowFailed(Context context, AdType adType, String adUnitId, String reason) {
        if (adType == null) return;
        try {
            events().logAdShowFailed(context, adUnitId, adType, reason);
        } catch (Throwable t) {
            Log.w(TAG, "onAdShowFailed failed: " + t);
        }
    }
}
