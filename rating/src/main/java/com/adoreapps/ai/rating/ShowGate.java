package com.adoreapps.ai.rating;

import android.app.Activity;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The app's last word, asked right before a prompt appears (after {@code show_delay_ms}). Return false while a full-screen ad is up or just closed (e.g. adore-ads'
 * {@code FullScreenAdCoordinator.isAnyShowing() || inQuietPeriod()}), while a paywall, tokens
 * sheet or other dialog is open, after an error, etc.
 */
public interface ShowGate {
    boolean canShow(@NonNull Activity activity, @Nullable String trigger);
}
