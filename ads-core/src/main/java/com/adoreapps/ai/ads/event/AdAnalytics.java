package com.adoreapps.ai.ads.event;

import android.content.Context;

/**
 * Pluggable analytics sink for ad lifecycle events.
 *
 * <p>Both {@code :ads} and {@code :ads-nextgen} convert their SDK-specific
 * payloads to {@link AdImpressionEvent} and forward them here. The default
 * implementation is a no-op; consuming apps (or the legacy module's Firebase /
 * Adjust integrations) install a real implementation via {@link #setSink(Sink)}.
 */
public final class AdAnalytics {

    private AdAnalytics() {}

    /** Receiver for converted ad events. */
    public interface Sink {
        void onAdRequest(Context context, AdType adType, String adUnitId);

        void onAdLoaded(Context context, AdType adType, String adUnitId);

        void onAdImpression(Context context, AdImpressionEvent event);

        void onAdPaid(Context context, AdImpressionEvent event);

        void onAdClicked(Context context, AdType adType, String adUnitId);

        void onAdClosed(Context context, AdType adType, String adUnitId);

        void onAdShowFailed(Context context, AdType adType, String adUnitId, String reason);
    }

    private static volatile Sink sink = NoOp.INSTANCE;

    public static void setSink(Sink newSink) {
        sink = newSink != null ? newSink : NoOp.INSTANCE;
    }

    public static Sink sink() {
        return sink;
    }

    private static final class NoOp implements Sink {
        static final NoOp INSTANCE = new NoOp();

        @Override public void onAdRequest(Context c, AdType t, String id) {}
        @Override public void onAdLoaded(Context c, AdType t, String id) {}
        @Override public void onAdImpression(Context c, AdImpressionEvent e) {}
        @Override public void onAdPaid(Context c, AdImpressionEvent e) {}
        @Override public void onAdClicked(Context c, AdType t, String id) {}
        @Override public void onAdClosed(Context c, AdType t, String id) {}
        @Override public void onAdShowFailed(Context c, AdType t, String id, String reason) {}
    }
}
