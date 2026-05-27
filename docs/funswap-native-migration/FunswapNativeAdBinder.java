package com.adoreapps.photo.editor.ads; // adjust to your package

import android.view.View;
import android.widget.ImageView;
import android.widget.RatingBar;
import android.widget.TextView;
import android.os.Bundle;

import com.adoreapps.ai.ads.manager.NativeAdManager;
import com.adoreapps.photo.editor.R; // your app's R

import com.google.android.libraries.ads.mobile.sdk.common.Image;
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaContent;
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd;

/**
 * Replaces the legacy GMA {@code NativeAdView} auto-binding (removed in the
 * Next-Gen SDK). Register ONCE at startup:
 *
 * <pre>NativeAdManager.getInstance().setBinder(new FunswapNativeAdBinder());</pre>
 *
 * Binds the same asset view IDs your layouts already use, wires the
 * call-to-action click, and records the impression once the view is laid out.
 * Works for every {@code layout_apero_native_*} / full-screen native layout
 * after the one-line NativeAdView→FrameLayout + MediaView→ImageView edit.
 */
public class FunswapNativeAdBinder implements NativeAdManager.NativeAdBinder {

    @Override
    public void bind(NativeAd nativeAd, View root) {
        // --- text assets ---
        setText(root, R.id.ad_headline, nativeAd.getHeadline());
        setText(root, R.id.ad_body, nativeAd.getBody());
        setText(root, R.id.ad_advertiser, nativeAd.getAdvertiser());
        setText(root, R.id.ad_price, nativeAd.getPrice());
        setText(root, R.id.ad_store, nativeAd.getStore());

        // --- call to action (+ click) ---
        View cta = root.findViewById(R.id.ad_call_to_action);
        if (cta instanceof TextView) ((TextView) cta).setText(nullToEmpty(nativeAd.getCallToAction()));
        if (cta != null) cta.setOnClickListener(v -> nativeAd.performClick(new Bundle()));
        // also let the whole card trigger a click (legacy NativeAdView behaviour)
        root.setOnClickListener(v -> nativeAd.performClick(new Bundle()));

        // --- icon ---
        View icon = root.findViewById(R.id.ad_app_icon);
        if (icon instanceof ImageView) {
            Image ic = nativeAd.getIcon();
            if (ic != null && ic.getDrawable() != null) {
                ((ImageView) icon).setImageDrawable(ic.getDrawable());
                icon.setVisibility(View.VISIBLE);
            } else {
                icon.setVisibility(View.GONE);
            }
        }

        // --- media (main image; ad_media is now an ImageView after layout edit) ---
        View media = root.findViewById(R.id.ad_media);
        if (media instanceof ImageView) {
            MediaContent mc = nativeAd.getMediaContent();
            if (mc != null && mc.getMainImage() != null) {
                ((ImageView) media).setImageDrawable(mc.getMainImage());
                media.setVisibility(View.VISIBLE);
            } else {
                media.setVisibility(View.GONE);
            }
        }

        // --- star rating ---
        View stars = root.findViewById(R.id.ad_stars);
        if (stars instanceof RatingBar) {
            Double rating = nativeAd.getStarRating();
            if (rating != null) {
                ((RatingBar) stars).setRating(rating.floatValue());
                stars.setVisibility(View.VISIBLE);
            } else {
                stars.setVisibility(View.GONE);
            }
        }

        // --- record the impression once measured/attached ---
        root.post(() -> nativeAd.recordImpression(new Bundle()));
    }

    private static void setText(View root, int id, String value) {
        View v = root.findViewById(id);
        if (v instanceof TextView) {
            if (value == null || value.isEmpty()) {
                v.setVisibility(View.GONE);
            } else {
                ((TextView) v).setText(value);
                v.setVisibility(View.VISIBLE);
            }
        }
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
