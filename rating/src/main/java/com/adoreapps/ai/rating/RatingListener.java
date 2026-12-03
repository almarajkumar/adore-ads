package com.adoreapps.ai.rating;

import androidx.annotation.NonNull;

/** Optional callback for one prompt (main thread). */
public interface RatingListener {
    void onFinished(@NonNull RatingOutcome outcome);
}
