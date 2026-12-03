package com.adoreapps.ai.rating;

/** How a prompt ended, reported to the {@link RatingListener} passed to maybeShow. */
public enum RatingOutcome {
    /** Google Play's review flow finished. Google never says whether the card showed or the user rated. */
    CARD_FLOW_DONE,
    /** Google Play's review flow failed (no Play Store, quota, offline...). */
    CARD_ERROR,
    /** Stars mode: a happy user was sent to the Play Store page. */
    STORE_OPENED,
    /** The feedback screen sent the feedback. */
    FEEDBACK_SENT,
    /** The user closed the star dialog or the feedback screen. */
    DISMISSED
}
