package com.adoreapps.ai.rating;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * App-side setup for {@link AdoreRating#init}. Everything is optional except a way to deliver
 * feedback: a {@link FeedbackSender}, a feedback email, or both (email is then the fallback).
 *
 * <pre>
 * AdoreRating.init(this, new RatingConfig.Builder()
 *         .setFeedbackSender(new MyBackendSender())
 *         .setFeedbackEmail("feedback.myapp@gmail.com")      // fallback if sending fails
 *         .setShowGate((activity, trigger) -> !FullScreenAdCoordinator.isAnyShowing()
 *                 &amp;&amp; !FullScreenAdCoordinator.inQuietPeriod())
 *         .setAnalytics((name, params) -> FirebaseAnalytics.getInstance(this).logEvent(name, params))
 *         .setUseFakeReviewManager(BuildConfig.DEBUG)
 *         .build());
 * </pre>
 */
public final class RatingConfig {
    @Nullable final FeedbackSender feedbackSender;
    @Nullable final String feedbackEmail;
    @NonNull final ShowGate showGate;
    @NonNull final RatingAnalytics analytics;
    @Nullable final Runnable onLeaveApp;
    final boolean useFakeReviewManager;
    @Nullable final String appName;
    @Nullable final StarsBinder starsBinder;
    final int defaultStars;
    final boolean closeOnlyWithButton;

    private RatingConfig(Builder b) {
        feedbackSender = b.feedbackSender;
        feedbackEmail = b.feedbackEmail;
        showGate = b.showGate;
        analytics = b.analytics;
        onLeaveApp = b.onLeaveApp;
        useFakeReviewManager = b.useFakeReviewManager;
        appName = b.appName;
        starsBinder = b.starsBinder;
        defaultStars = b.defaultStars;
        closeOnlyWithButton = b.closeOnlyWithButton;
    }

    public static final class Builder {
        @Nullable private FeedbackSender feedbackSender;
        @Nullable private String feedbackEmail;
        @NonNull private ShowGate showGate = (activity, trigger) -> true;
        @NonNull private RatingAnalytics analytics = RatingAnalytics.NONE;
        @Nullable private Runnable onLeaveApp;
        private boolean useFakeReviewManager;
        @Nullable private String appName;
        @Nullable private StarsBinder starsBinder;
        private int defaultStars;
        private boolean closeOnlyWithButton;

        /** Delivers the feedback screen's content to the app's backend. */
        public Builder setFeedbackSender(@Nullable FeedbackSender sender) {
            this.feedbackSender = sender;
            return this;
        }

        /** Mail address for "Send by email instead" (after a failed send, or when there is no sender). */
        public Builder setFeedbackEmail(@Nullable String email) {
            this.feedbackEmail = email;
            return this;
        }

        /** The app's veto: ads, paywalls, open dialogs, errors. Default: always allowed. */
        public Builder setShowGate(@NonNull ShowGate gate) {
            this.showGate = gate;
            return this;
        }

        public Builder setAnalytics(@NonNull RatingAnalytics analytics) {
            this.analytics = analytics;
            return this;
        }

        /**
         * Runs right before the module sends the user out of the app (Play Store page, photo
         * picker, mail app). Default: nothing, so the app's own resume / app-open behaviour is
         * unchanged.
         */
        public Builder setOnLeaveApp(@Nullable Runnable onLeaveApp) {
            this.onLeaveApp = onLeaveApp;
            return this;
        }

        /** Use Play's FakeReviewManager (no real card; for debug builds and tests). */
        public Builder setUseFakeReviewManager(boolean fake) {
            this.useFakeReviewManager = fake;
            return this;
        }

        /** Name in the dialog title and email subject. Default: the app's label. */
        public Builder setAppName(@Nullable String appName) {
            this.appName = appName;
            return this;
        }

        /** Stars mode: called on open and on every star tap, to restyle the dialog per star. */
        public Builder setStarsBinder(@Nullable StarsBinder binder) {
            this.starsBinder = binder;
            return this;
        }

        /**
         * Stars mode: the stars already selected when the dialog opens (0-5, default 0). The user
         * can still change them; no "rating_star_selected" event is sent for the preset.
         */
        public Builder setDefaultStars(int stars) {
            this.defaultStars = Math.max(0, Math.min(5, stars));
            return this;
        }

        /**
         * Stars mode: the dialog closes only with its own not-now / close button, not by a tap
         * outside it or Back. Default false (both close it).
         */
        public Builder setCloseOnlyWithButton(boolean closeOnlyWithButton) {
            this.closeOnlyWithButton = closeOnlyWithButton;
            return this;
        }

        @NonNull
        public RatingConfig build() {
            return new RatingConfig(this);
        }
    }
}
