package com.adoreapps.samplerating;

import android.app.Application;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.adoreapps.ai.rating.AdoreRating;
import com.adoreapps.ai.rating.RatingConfig;

/** Rating module demo: a fake sender (succeeds after 1 s, or fails when the switch is on). */
public class SampleApp extends Application {
    static boolean failSends;

    @Override
    public void onCreate() {
        super.onCreate();
        AdoreRating.init(this, new RatingConfig.Builder()
                .setUseFakeReviewManager(true)
                .setFeedbackEmail("feedback@example.com")
                .setAnalytics((name, params) -> Log.d("RatingEvent", name + " " + params))
                .setFeedbackSender((fb, cb) -> {
                    Log.d("RatingSample", "send stars=" + fb.stars + " tags=" + fb.tags + " msg=" + fb.message
                            + " photos=" + fb.photos.size() + " device=" + fb.device);
                    new Handler(Looper.getMainLooper()).postDelayed(() -> {
                        if (failSends) cb.onFailure("demo_failure");
                        else cb.onSuccess();
                    }, 1000);
                })
                .build());
    }
}
