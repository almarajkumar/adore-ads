package com.adoreapps.ai.rating;

import android.os.Bundle;

import androidx.annotation.NonNull;

/**
 * Where the module's events go. The default drops them; the app forwards them, e.g. to
 * {@code FirebaseAnalytics.logEvent(name, params)}.
 *
 * <table>
 *   <tr><td>rating_prompt_shown</td><td>trigger, mode</td></tr>
 *   <tr><td>rating_prompt_blocked</td><td>trigger (the rules allowed it, the app's ShowGate didn't)</td></tr>
 *   <tr><td>rating_card_requested / rating_card_done / rating_card_error</td><td>trigger, error</td></tr>
 *   <tr><td>rating_star_selected</td><td>stars</td></tr>
 *   <tr><td>rating_submit</td><td>stars, trigger</td></tr>
 *   <tr><td>rating_store_opened</td><td>source (prompt / settings)</td></tr>
 *   <tr><td>rating_dismiss</td><td>stage (stars / feedback), stars</td></tr>
 *   <tr><td>rating_feedback_view</td><td>stars, trigger</td></tr>
 *   <tr><td>rating_feedback_photo_added</td><td>count</td></tr>
 *   <tr><td>rating_feedback_sent</td><td>stars, tags, photos, has_email</td></tr>
 *   <tr><td>rating_feedback_failed</td><td>error</td></tr>
 *   <tr><td>rating_feedback_email</td><td>stars (fell back to the mail app)</td></tr>
 * </table>
 */
public interface RatingAnalytics {
    void onEvent(@NonNull String name, @NonNull Bundle params);

    RatingAnalytics NONE = (name, params) -> { };
}
