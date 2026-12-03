package com.adoreapps.ai.rating;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;

/**
 * What the module remembers about this device (SharedPreferences "adore_rating"): when it first
 * ran, sessions, successes, prompts shown, and whether the user already rated or sent feedback.
 */
final class RatingState {
    private static final String PREFS = "adore_rating";
    private static final String K_FIRST_SEEN = "first_seen_ms";
    private static final String K_SESSIONS = "sessions";
    private static final String K_SUCCESSES = "successes";
    private static final String K_PROMPTS = "prompts";
    private static final String K_LAST_PROMPT = "last_prompt_ms";
    private static final String K_RATED = "rated";
    private static final String K_FEEDBACK_SENT = "feedback_sent";
    private static final String K_LAST_STOP = "last_stop_ms";

    private final SharedPreferences prefs;

    RatingState(@NonNull Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Records the first run (install time for the rules) if it isn't set yet. */
    void ensureFirstSeen(long nowMs) {
        if (prefs.getLong(K_FIRST_SEEN, 0L) == 0L) prefs.edit().putLong(K_FIRST_SEEN, nowMs).apply();
    }

    void addSession() {
        prefs.edit().putInt(K_SESSIONS, prefs.getInt(K_SESSIONS, 0) + 1).apply();
    }

    void addSuccess() {
        prefs.edit().putInt(K_SUCCESSES, prefs.getInt(K_SUCCESSES, 0) + 1).apply();
    }

    void onPromptShown(long nowMs) {
        prefs.edit().putInt(K_PROMPTS, prefs.getInt(K_PROMPTS, 0) + 1).putLong(K_LAST_PROMPT, nowMs).apply();
    }

    void markRated() {
        prefs.edit().putBoolean(K_RATED, true).apply();
    }

    void markFeedbackSent() {
        prefs.edit().putBoolean(K_FEEDBACK_SENT, true).apply();
    }

    long lastStopMs() {
        return prefs.getLong(K_LAST_STOP, 0L);
    }

    void setLastStopMs(long ms) {
        prefs.edit().putLong(K_LAST_STOP, ms).apply();
    }

    void reset() {
        prefs.edit().clear().apply();
    }

    @NonNull
    Snapshot snapshot() {
        return new Snapshot(prefs.getLong(K_FIRST_SEEN, 0L), prefs.getInt(K_SESSIONS, 0),
                prefs.getInt(K_SUCCESSES, 0), prefs.getInt(K_PROMPTS, 0), prefs.getLong(K_LAST_PROMPT, 0L),
                prefs.getBoolean(K_RATED, false), prefs.getBoolean(K_FEEDBACK_SENT, false));
    }

    /** An immutable copy of the state, used by {@link Eligibility}. */
    static final class Snapshot {
        final long firstSeenMs;
        final int sessions;
        final int successes;
        final int prompts;
        final long lastPromptMs;
        final boolean rated;
        final boolean feedbackSent;

        Snapshot(long firstSeenMs, int sessions, int successes, int prompts, long lastPromptMs,
                 boolean rated, boolean feedbackSent) {
            this.firstSeenMs = firstSeenMs;
            this.sessions = sessions;
            this.successes = successes;
            this.prompts = prompts;
            this.lastPromptMs = lastPromptMs;
            this.rated = rated;
            this.feedbackSent = feedbackSent;
        }

        @NonNull
        @Override
        public String toString() {
            return "sessions=" + sessions + " successes=" + successes + " prompts=" + prompts
                    + " rated=" + rated + " feedbackSent=" + feedbackSent;
        }
    }
}
