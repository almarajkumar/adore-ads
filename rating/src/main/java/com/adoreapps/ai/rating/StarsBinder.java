package com.adoreapps.ai.rating;

import android.view.View;

import androidx.annotation.NonNull;

/**
 * Optional (stars mode): lets the app restyle the stars dialog beyond its layout. The app
 * replaces {@code adore_rating_dialog_stars} with its own layout (keeping the module's view
 * ids) and gets this call when the dialog opens ({@code stars} 0, or the stars kept across a
 * rotation) and on every star tap, after the module has updated the stars and the subtitle.
 * Typical use: an emoji, title and button text per star.
 */
public interface StarsBinder {
    void onStars(@NonNull View root, int stars);
}
