package com.adoreapps.ai.rating;

import android.app.Activity;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.play.core.review.ReviewInfo;
import com.google.android.play.core.review.ReviewManager;
import com.google.android.play.core.review.ReviewManagerFactory;
import com.google.android.play.core.review.testing.FakeReviewManager;
import com.google.android.gms.tasks.Task;

/**
 * Google Play's in-app review card, shown as-is (Google: no changes, nothing on top of it).
 * Play decides whether it really appears (quota); the result never says.
 */
final class ReviewLauncher {
    interface Callback {
        void onDone(boolean ok, @Nullable String error);
    }

    private ReviewLauncher() {}

    static void launch(@NonNull Activity activity, boolean fake, @NonNull Callback cb) {
        ReviewManager manager = fake ? new FakeReviewManager(activity.getApplicationContext())
                : ReviewManagerFactory.create(activity.getApplicationContext());
        Task<ReviewInfo> request;
        try {
            request = manager.requestReviewFlow();
        } catch (Exception e) {
            cb.onDone(false, e.getClass().getSimpleName());
            return;
        }
        request.addOnCompleteListener(task -> {
            if (!task.isSuccessful() || task.getResult() == null) {
                Exception e = task.getException();
                cb.onDone(false, e == null ? "request_failed" : e.getClass().getSimpleName());
                return;
            }
            if (activity.isFinishing() || activity.isDestroyed()) {
                cb.onDone(false, "activity_gone");
                return;
            }
            manager.launchReviewFlow(activity, task.getResult())
                    .addOnCompleteListener(flow -> cb.onDone(flow.isSuccessful(),
                            flow.isSuccessful() ? null : (flow.getException() == null ? "launch_failed"
                                    : flow.getException().getClass().getSimpleName())));
        });
    }
}
