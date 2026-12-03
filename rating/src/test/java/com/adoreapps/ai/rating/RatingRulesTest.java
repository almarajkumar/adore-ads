package com.adoreapps.ai.rating;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RatingRulesTest {
    @Test public void brokenOrEmptyJsonIsDefaultOff() {
        for (String s : new String[]{null, "", "  ", "{not json", "[]"}) {
            RatingRules r = RatingRules.parse(s);
            assertFalse(r.enabled);
            assertEquals(RatingRules.MODE_CARD, r.mode);
        }
    }

    @Test public void defaults() {
        RatingRules r = RatingRules.defaults();
        assertEquals(2, r.minSuccesses);
        assertEquals(2, r.minSessions);
        assertEquals(24, r.minHoursSinceInstall);
        assertEquals(30, r.cooldownDays);
        assertEquals(3, r.maxPrompts);
        assertEquals(800, r.showDelayMs);
        assertEquals(4, r.starsToStore);
        assertEquals(RatingRules.HAPPY_STORE_PAGE, r.happyAction);
        assertTrue(r.stopAfterFeedback);
        assertEquals(3, r.feedbackMaxPhotos);
        assertTrue(r.feedbackEmailField);
        assertTrue(r.feedbackTags.isEmpty());
        assertTrue(r.starTexts.isEmpty());
    }

    @Test public void parsesAndClamps() {
        RatingRules r = RatingRules.parse("{\"enabled\":true,\"mode\":\"stars\",\"stars_to_store\":9,"
                + "\"feedback_max_photos\":10,\"happy_action\":\"card\",\"max_prompts\":-4,"
                + "\"feedback_tags\":[\"Ads\",\" \",\"Slow\"],\"star_texts\":[\"a\",\"\",\"c\",\"d\",\"e\"]}");
        assertTrue(r.isStarsMode());
        assertEquals(5, r.starsToStore);
        assertEquals(3, r.feedbackMaxPhotos);
        assertEquals(0, r.maxPrompts);
        assertEquals(RatingRules.HAPPY_CARD, r.happyAction);
        assertEquals(2, r.feedbackTags.size());
        assertEquals(5, r.starTexts.size());
        assertEquals("", r.starTexts.get(1));
    }

    @Test public void unknownModeFallsBackToCard() {
        assertEquals(RatingRules.MODE_CARD, RatingRules.parse("{\"mode\":\"popup\"}").mode);
        assertTrue(RatingRules.parse("{\"star_texts\":[\"a\"]}").starTexts.isEmpty());
    }
}
