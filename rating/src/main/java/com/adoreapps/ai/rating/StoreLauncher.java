package com.adoreapps.ai.rating;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;

import androidx.annotation.NonNull;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Leaving the app: the Play Store page, and the mail-app fallback for feedback. */
final class StoreLauncher {
    private StoreLauncher() {}

    static void openStorePage(@NonNull Activity activity) {
        String pkg = activity.getPackageName();
        Intent market = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg));
        market.setPackage("com.android.vending");
        try {
            activity.startActivity(market);
        } catch (ActivityNotFoundException e) {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + pkg)));
            } catch (ActivityNotFoundException ignored) {
                // no browser either
            }
        }
    }

    /** Any mail app (chooser), with the photos attached. Returns false when none is installed. */
    static boolean sendEmail(@NonNull Activity activity, @NonNull String to, @NonNull String subject,
                             @NonNull String body, @NonNull List<File> photos) {
        Intent mail = new Intent(photos.isEmpty() ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE);
        mail.setType("message/rfc822");
        mail.putExtra(Intent.EXTRA_EMAIL, new String[]{to});
        mail.putExtra(Intent.EXTRA_SUBJECT, subject);
        mail.putExtra(Intent.EXTRA_TEXT, body);
        if (!photos.isEmpty()) {
            ArrayList<Uri> uris = new ArrayList<>();
            for (File f : photos) uris.add(PhotoFiles.uriFor(activity, f));
            mail.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            mail.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try {
            activity.startActivity(Intent.createChooser(mail, subject));
            return true;
        } catch (ActivityNotFoundException e) {
            return false;
        }
    }
}
