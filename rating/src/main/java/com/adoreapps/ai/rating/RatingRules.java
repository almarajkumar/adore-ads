package com.adoreapps.ai.rating;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The rating prompt's settings, read from one Remote Config JSON value (the app passes the
 * string to {@link AdoreRating#setConfigJson}). Every field is optional; a missing or broken
 * JSON means the defaults below, which keep the prompt OFF.
 *
 * <pre>
 * {
 *   "enabled": false,                // master switch
 *   "mode": "card",                  // "card" = Google Play review card, no question first
 *                                    // "stars" = our star dialog first (see happy_action)
 *   "triggers": [],                  // trigger names allowed to show it; empty = all
 *   "min_successes": 2,              // successful saves/results before the first prompt
 *   "min_sessions": 2,               // app sessions (30 min apart) before the first prompt
 *   "min_hours_since_install": 24,   // hours since the module first ran on the device
 *   "cooldown_days": 30,             // days between prompts
 *   "max_prompts": 3,                // prompts ever, per device
 *   "show_delay_ms": 800,            // wait after the trigger, so the screen settles
 *   "stars_to_store": 4,             // stars mode: this many stars or more = happy
 *   "default_stars": 5,              // stars mode: stars already selected on open (0-5; absent = the app's setDefaultStars)
 *   "happy_action": "store_page",    // stars mode, happy users: "store_page" or "card"
 *   "stop_after_feedback": true,     // no more prompts after the user sent feedback
 *   "star_texts": ["", "", "", "", ""],   // optional text under 1..5 stars
 *   "feedback_tags": ["Too many ads", ...],  // option chips; empty = built-in list
 *   "feedback_max_photos": 3,        // 0 hides the photo picker
 *   "feedback_min_chars": 0,         // minimum message length
 *   "feedback_email_field": true     // show the optional email field
 * }
 * </pre>
 */
public final class RatingRules {
    public static final String MODE_CARD = "card";
    public static final String MODE_STARS = "stars";
    public static final String HAPPY_STORE_PAGE = "store_page";
    public static final String HAPPY_CARD = "card";

    public final boolean enabled;
    @NonNull public final String mode;
    @NonNull public final List<String> triggers;
    public final int minSuccesses;
    public final int minSessions;
    public final int minHoursSinceInstall;
    public final int cooldownDays;
    public final int maxPrompts;
    public final long showDelayMs;
    public final int starsToStore;
    /** Stars selected when the dialog opens, 0-5; -1 when Remote Config doesn't say (the app's setDefaultStars). */
    public final int defaultStars;
    @NonNull public final String happyAction;
    public final boolean stopAfterFeedback;
    /** Five entries (1..5 stars) or empty; an empty entry falls back to the built-in text. */
    @NonNull public final List<String> starTexts;
    @NonNull public final List<String> feedbackTags;
    public final int feedbackMaxPhotos;
    public final int feedbackMinChars;
    public final boolean feedbackEmailField;

    private RatingRules(JSONObject o) {
        enabled = o.optBoolean("enabled", false);
        String m = o.optString("mode", MODE_CARD);
        mode = MODE_STARS.equals(m) ? MODE_STARS : MODE_CARD;
        triggers = strings(o.optJSONArray("triggers"));
        minSuccesses = clamp(o.optInt("min_successes", 2), 0, 1000);
        minSessions = clamp(o.optInt("min_sessions", 2), 0, 1000);
        minHoursSinceInstall = clamp(o.optInt("min_hours_since_install", 24), 0, 24 * 365);
        cooldownDays = clamp(o.optInt("cooldown_days", 30), 0, 3650);
        maxPrompts = clamp(o.optInt("max_prompts", 3), 0, 1000);
        showDelayMs = clamp(o.optInt("show_delay_ms", 800), 0, 10_000);
        starsToStore = clamp(o.optInt("stars_to_store", 4), 1, 5);
        defaultStars = o.has("default_stars") ? clamp(o.optInt("default_stars", 0), 0, 5) : -1;
        happyAction = HAPPY_CARD.equals(o.optString("happy_action", HAPPY_STORE_PAGE)) ? HAPPY_CARD : HAPPY_STORE_PAGE;
        stopAfterFeedback = o.optBoolean("stop_after_feedback", true);
        List<String> st = strings(o.optJSONArray("star_texts"), true);
        starTexts = st.size() == 5 ? st : Collections.<String>emptyList();
        feedbackTags = strings(o.optJSONArray("feedback_tags"));
        feedbackMaxPhotos = clamp(o.optInt("feedback_max_photos", 3), 0, 3);
        feedbackMinChars = clamp(o.optInt("feedback_min_chars", 0), 0, 500);
        feedbackEmailField = o.optBoolean("feedback_email_field", true);
    }

    /** Defaults only (prompt off). */
    @NonNull
    public static RatingRules defaults() {
        return new RatingRules(new JSONObject());
    }

    /** Parse the Remote Config JSON; null, blank or broken JSON gives the defaults. */
    @NonNull
    public static RatingRules parse(@Nullable String json) {
        if (json == null || json.trim().isEmpty()) return defaults();
        try {
            return new RatingRules(new JSONObject(json));
        } catch (Exception e) {
            return defaults();
        }
    }

    public boolean isStarsMode() {
        return MODE_STARS.equals(mode);
    }

    /** Whether {@code trigger} may show the prompt (an empty list allows every trigger). */
    public boolean allowsTrigger(@Nullable String trigger) {
        return triggers.isEmpty() || (trigger != null && triggers.contains(trigger));
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static List<String> strings(@Nullable JSONArray a) {
        return strings(a, false);
    }

    private static List<String> strings(@Nullable JSONArray a, boolean keepBlank) {
        if (a == null) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (int i = 0; i < a.length(); i++) {
            String s = a.optString(i, "").trim();
            if (keepBlank || !s.isEmpty()) out.add(s);
        }
        return Collections.unmodifiableList(out);
    }
}
