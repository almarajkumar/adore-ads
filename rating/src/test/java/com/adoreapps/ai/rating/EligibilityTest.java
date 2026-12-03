package com.adoreapps.ai.rating;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class EligibilityTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long H = Eligibility.HOUR_MS;
    private static final long D = Eligibility.DAY_MS;

    private static final RatingRules ON = RatingRules.parse("{\"enabled\":true}");

    private static RatingState.Snapshot state(long firstSeenAgoMs, int sessions, int successes, int prompts,
                                              long lastPromptAgoMs, boolean rated, boolean feedback) {
        return new RatingState.Snapshot(NOW - firstSeenAgoMs, sessions, successes, prompts,
                lastPromptAgoMs < 0 ? 0 : NOW - lastPromptAgoMs, rated, feedback);
    }

    private static RatingState.Snapshot ready() {
        return state(2 * D, 3, 3, 0, -1, false, false);
    }

    @Test public void defaultsAreOff() {
        assertEquals("disabled", Eligibility.blockReason(RatingRules.defaults(), ready(), NOW, "x", false));
    }

    @Test public void readyUserPasses() {
        assertNull(Eligibility.blockReason(ON, ready(), NOW, "ai_image_save", false));
    }

    @Test public void needsSuccessesSessionsAndInstallAge() {
        assertEquals("min_successes", Eligibility.blockReason(ON, state(2 * D, 3, 1, 0, -1, false, false), NOW, "t", false));
        assertEquals("min_sessions", Eligibility.blockReason(ON, state(2 * D, 1, 3, 0, -1, false, false), NOW, "t", false));
        assertEquals("min_hours_since_install", Eligibility.blockReason(ON, state(23 * H, 3, 3, 0, -1, false, false), NOW, "t", false));
    }

    @Test public void cooldownAndMaxPrompts() {
        assertEquals("cooldown", Eligibility.blockReason(ON, state(90 * D, 9, 9, 1, 29 * D, false, false), NOW, "t", false));
        assertNull(Eligibility.blockReason(ON, state(90 * D, 9, 9, 1, 31 * D, false, false), NOW, "t", false));
        assertEquals("max_prompts", Eligibility.blockReason(ON, state(400 * D, 9, 9, 3, 100 * D, false, false), NOW, "t", false));
    }

    @Test public void ratedFeedbackAndSession() {
        assertEquals("already_rated", Eligibility.blockReason(ON, state(2 * D, 3, 3, 0, -1, true, false), NOW, "t", false));
        assertEquals("feedback_sent", Eligibility.blockReason(ON, state(2 * D, 3, 3, 0, -1, false, true), NOW, "t", false));
        RatingRules keepGoing = RatingRules.parse("{\"enabled\":true,\"stop_after_feedback\":false}");
        assertNull(Eligibility.blockReason(keepGoing, state(2 * D, 3, 3, 0, -1, false, true), NOW, "t", false));
        assertEquals("shown_this_session", Eligibility.blockReason(ON, ready(), NOW, "t", true));
    }

    @Test public void triggers() {
        RatingRules r = RatingRules.parse("{\"enabled\":true,\"triggers\":[\"ai_image_save\"]}");
        assertNull(Eligibility.blockReason(r, ready(), NOW, "ai_image_save", false));
        assertEquals("trigger_not_allowed", Eligibility.blockReason(r, ready(), NOW, "ai_video_save", false));
        assertTrue(ON.allowsTrigger("anything"));
        assertFalse(r.allowsTrigger(null));
    }
}
