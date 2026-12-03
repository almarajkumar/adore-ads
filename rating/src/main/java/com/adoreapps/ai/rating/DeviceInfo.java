package com.adoreapps.ai.rating;

import android.content.Context;
import android.os.Build;
import android.util.DisplayMetrics;

import androidx.annotation.NonNull;

/** "Pixel 8, Android 15 (API 35), 1080x2400" — for the team reading the feedback. */
final class DeviceInfo {
    private DeviceInfo() {}

    @NonNull
    static String describe(@NonNull Context c) {
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        String model = Build.MODEL == null ? "" : Build.MODEL;
        if (Build.MANUFACTURER != null && !model.toLowerCase(java.util.Locale.ROOT).startsWith(Build.MANUFACTURER.toLowerCase(java.util.Locale.ROOT))) {
            model = Build.MANUFACTURER + " " + model;
        }
        return model + ", Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + "), "
                + dm.widthPixels + "x" + dm.heightPixels;
    }
}
