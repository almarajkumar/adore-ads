package com.adoreapps.ai.rating;

import androidx.annotation.NonNull;

/**
 * Sends the feedback to the app's backend. The module has no network code of its own: the app
 * posts it with its own API client (headers, session, base URL), e.g. as multipart to
 * {@code POST /api/feedback} with {@code kind=rating}, {@code stars}, {@code tags}, {@code message},
 * {@code email}, {@code trigger}, {@code device} and the files as {@code photos}.
 *
 * <p>Called on the main thread. Call exactly one of the callback methods, from any thread.
 */
public interface FeedbackSender {
    void send(@NonNull RatingFeedback feedback, @NonNull Callback callback);

    interface Callback {
        void onSuccess();

        /** @param error short reason, logged in the {@code rating_feedback_failed} event */
        void onFailure(@NonNull String error);
    }
}
