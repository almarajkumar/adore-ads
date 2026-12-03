package com.adoreapps.ai.rating;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.Collections;
import java.util.List;

/**
 * What the user sent from the feedback screen, handed to the app's {@link FeedbackSender}.
 * Photos are already shrunk JPEG files (max 1600 px, no EXIF) in the app's cache; the module
 * deletes them after the sender reports back.
 */
public final class RatingFeedback {
    /** 1..5 from the star dialog, or 0 when the screen was opened without a rating (Settings). */
    public final int stars;
    /** Where it was opened: the trigger name passed to maybeShow / showFeedback. */
    @NonNull public final String trigger;
    /** Keys of the chosen option chips (the built-in keys, or the Remote Config texts). */
    @NonNull public final List<String> tags;
    @NonNull public final String message;
    /** Optional reply address the user typed; empty when not given. */
    @NonNull public final String email;
    @NonNull public final List<File> photos;
    /** "Model, Android version (API), screen size", for the team. */
    @NonNull public final String device;
    @NonNull public final String appVersion;

    RatingFeedback(int stars, @Nullable String trigger, @NonNull List<String> tags, @NonNull String message,
                   @NonNull String email, @NonNull List<File> photos, @NonNull String device, @NonNull String appVersion) {
        this.stars = stars;
        this.trigger = trigger == null ? "" : trigger;
        this.tags = Collections.unmodifiableList(tags);
        this.message = message;
        this.email = email;
        this.photos = Collections.unmodifiableList(photos);
        this.device = device;
        this.appVersion = appVersion;
    }
}
