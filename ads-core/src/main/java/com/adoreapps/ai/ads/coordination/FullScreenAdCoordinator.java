package com.adoreapps.ai.ads.coordination;

import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.NonNull;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One shared record of which full-screen ad is on screen, across every ad system in the app —
 * adore-ads (interstitial, app-open, rewarded) and AutoAds (interstitial, app-open).
 *
 * <p>Without it each system only knows its own ads, so one could show on top of another
 * (an interstitial over an app-open, two interstitials back to back), and returning from a
 * mediation network's own ad screen could look like a fresh screen change that triggers another
 * ad. Each system:
 * <ul>
 *   <li>calls {@link #markShowing} when its ad is about to cover the screen and {@link #markClosed}
 *       when it closes or fails to show;</li>
 *   <li>checks {@link #isShowingOtherThan} before showing (never stack on another system's ad);</li>
 *   <li>for AUTOMATIC ads only (transition interstitials, app-open on resume), also checks
 *       {@link #inQuietPeriod}: a short window after any ad closes in which nothing pops up — so
 *       coming back from an ad, or the screen it covered resuming, can't trigger another one.</li>
 * </ul>
 *
 * <p>A system that misses its close callback (some mediation adapters do) can't block ads for the
 * rest of the session: a "showing" record older than {@link #STUCK_AFTER_MS} is dropped.
 */
public final class FullScreenAdCoordinator {

    private static final String TAG = "FullScreenAdCoordinator";

    /** Sources (one record each; a system has at most one full-screen ad up at a time). */
    public static final String SOURCE_ADORE_INTERSTITIAL = "adore_interstitial";
    public static final String SOURCE_ADORE_APP_OPEN = "adore_app_open";
    public static final String SOURCE_ADORE_REWARDED = "adore_rewarded";
    public static final String SOURCE_AUTO_ADS = "auto_ads";

    /** A showing record older than this is treated as a missed close. */
    public static final long STUCK_AFTER_MS = 120_000L;

    private static final Map<String, Long> showingSince = new ConcurrentHashMap<>();
    private static volatile long lastClosedAtMs = 0L;
    private static volatile long quietPeriodMs = 3_000L;

    private FullScreenAdCoordinator() {}

    /** {@code source}'s ad is about to cover the screen (call before / as it shows). */
    public static void markShowing(@NonNull String source) {
        showingSince.put(source, SystemClock.elapsedRealtime());
        Log.d(TAG, "showing: " + source);
    }

    /** {@code source}'s ad closed or failed to show. Starts the quiet period if it was showing. */
    public static void markClosed(@NonNull String source) {
        if (showingSince.remove(source) != null) {
            lastClosedAtMs = SystemClock.elapsedRealtime();
            Log.d(TAG, "closed: " + source);
        }
    }

    /** {@code source} had reserved the screen but no ad showed (no fill, not allowed, failed
     *  before showing): drop the record WITHOUT starting the quiet period. */
    public static void cancelShowing(@NonNull String source) {
        if (showingSince.remove(source) != null) {
            Log.d(TAG, "cancelled (never shown): " + source);
        }
    }

    /** Any full-screen ad on screen (from any system). */
    public static boolean isAnyShowing() {
        dropStuck();
        return !showingSince.isEmpty();
    }

    /** A full-screen ad from a system other than {@code source} is on screen. */
    public static boolean isShowingOtherThan(@NonNull String source) {
        dropStuck();
        for (String s : showingSince.keySet()) {
            if (!s.equals(source)) return true;
        }
        return false;
    }

    /** Within the quiet period after the last full-screen ad closed (automatic ads stay away). */
    public static boolean inQuietPeriod() {
        long last = lastClosedAtMs;
        return last > 0L && SystemClock.elapsedRealtime() - last < quietPeriodMs;
    }

    /** Length of the quiet period after an ad closes (default 3s; 0 turns it off). */
    public static void setQuietPeriodMs(long ms) {
        quietPeriodMs = Math.max(0L, ms);
    }

    public static long getQuietPeriodMs() {
        return quietPeriodMs;
    }

    private static void dropStuck() {
        long now = SystemClock.elapsedRealtime();
        for (Map.Entry<String, Long> e : showingSince.entrySet()) {
            if (now - e.getValue() > STUCK_AFTER_MS) {
                showingSince.remove(e.getKey());
                Log.w(TAG, "dropped stuck showing record: " + e.getKey() + " (no close callback)");
            }
        }
    }
}
