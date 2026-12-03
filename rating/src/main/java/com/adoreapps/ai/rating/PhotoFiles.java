package com.adoreapps.ai.rating;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.net.Uri;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Picked photos → small JPEG files in cache/adore_rating/ (max 1600 px, quality 85, no EXIF,
 * so no location leaves the phone). Runs off the main thread.
 */
final class PhotoFiles {
    static final int MAX_SIDE = 1600;
    private static final String DIR = "adore_rating";

    private PhotoFiles() {}

    @NonNull
    static File dir(@NonNull Context c) {
        File d = new File(c.getCacheDir(), DIR);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    /** Null when the image can't be read. */
    @Nullable
    static File compress(@NonNull Context c, @NonNull Uri uri, int index) {
        try {
            Bitmap bmp = decode(c, uri);
            if (bmp == null) return null;
            File out = new File(dir(c), "photo_" + System.currentTimeMillis() + "_" + index + ".jpg");
            try (OutputStream os = new FileOutputStream(out)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 85, os);
            }
            bmp.recycle();
            return out;
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    /** A small bitmap for the thumbnail row. */
    @Nullable
    static Bitmap thumbnail(@NonNull Context c, @NonNull File f, int sizePx) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        o.inSampleSize = sample(o.outWidth, o.outHeight, sizePx);
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
    }

    static void deleteAll(@NonNull Context c) {
        File[] files = dir(c).listFiles();
        if (files == null) return;
        for (File f : files) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }

    @NonNull
    static Uri uriFor(@NonNull Context c, @NonNull File f) {
        return FileProvider.getUriForFile(c, c.getPackageName() + ".adorerating.files", f);
    }

    @Nullable
    private static Bitmap decode(@NonNull Context c, @NonNull Uri uri) throws Exception {
        ContentResolver cr = c.getContentResolver();
        if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.Source src = ImageDecoder.createSource(cr, uri);
            return ImageDecoder.decodeBitmap(src, (decoder, info, source) -> {
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                float scale = Math.min(1f, (float) MAX_SIDE / Math.max(w, h));
                decoder.setTargetSize(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            });   // ImageDecoder applies the EXIF rotation itself
        }
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream is = cr.openInputStream(uri)) {
            BitmapFactory.decodeStream(is, null, o);
        }
        o.inSampleSize = sample(o.outWidth, o.outHeight, MAX_SIDE);
        o.inJustDecodeBounds = false;
        Bitmap bmp;
        try (InputStream is = cr.openInputStream(uri)) {
            bmp = BitmapFactory.decodeStream(is, null, o);
        }
        if (bmp == null) return null;
        int rotation = 0;
        try (InputStream is = cr.openInputStream(uri)) {
            if (is != null) rotation = new ExifInterface(is).getRotationDegrees();
        } catch (Exception ignored) { }
        float scale = Math.min(1f, (float) MAX_SIDE / Math.max(bmp.getWidth(), bmp.getHeight()));
        if (rotation == 0 && scale >= 1f) return bmp;
        Matrix m = new Matrix();
        m.postScale(scale, scale);
        m.postRotate(rotation);
        Bitmap out = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
        if (out != bmp) bmp.recycle();
        return out;
    }

    private static int sample(int w, int h, int target) {
        int s = 1;
        while (w / (s * 2) >= target && h / (s * 2) >= target) s *= 2;
        return s;
    }
}
