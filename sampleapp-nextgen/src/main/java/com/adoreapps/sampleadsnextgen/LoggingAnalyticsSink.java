package com.adoreapps.sampleadsnextgen;

import android.content.Context;
import android.util.Log;

import com.adoreapps.ai.ads.event.AdAnalytics;
import com.adoreapps.ai.ads.event.AdImpressionEvent;
import com.adoreapps.ai.ads.event.AdType;

/**
 * Demo {@link AdAnalytics.Sink} that logs every ad lifecycle event.
 * In a real app, install a sink that forwards to Firebase Analytics, Adjust, etc.
 */
public class LoggingAnalyticsSink implements AdAnalytics.Sink {

    private static final String TAG = "AdAnalytics";

    @Override
    public void onAdRequest(Context context, AdType adType, String adUnitId) {
        Log.d(TAG, "onAdRequest [" + adType + "] " + adUnitId);
    }

    @Override
    public void onAdLoaded(Context context, AdType adType, String adUnitId) {
        Log.d(TAG, "onAdLoaded [" + adType + "] " + adUnitId);
    }

    @Override
    public void onAdImpression(Context context, AdImpressionEvent event) {
        Log.d(TAG, "onAdImpression [" + event.getAdType() + "] " + event.getAdUnitId());
    }

    @Override
    public void onAdPaid(Context context, AdImpressionEvent event) {
        Log.d(TAG, "onAdPaid [" + event.getAdType() + "] "
                + event.getValue() + " " + event.getCurrencyCode());
    }

    @Override
    public void onAdClicked(Context context, AdType adType, String adUnitId) {
        Log.d(TAG, "onAdClicked [" + adType + "] " + adUnitId);
    }

    @Override
    public void onAdClosed(Context context, AdType adType, String adUnitId) {
        Log.d(TAG, "onAdClosed [" + adType + "] " + adUnitId);
    }

    @Override
    public void onAdShowFailed(Context context, AdType adType, String adUnitId, String reason) {
        Log.w(TAG, "onAdShowFailed [" + adType + "] " + adUnitId + " — " + reason);
    }
}
