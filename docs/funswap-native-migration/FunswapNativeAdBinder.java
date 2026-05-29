package com.adoreapps.photo.editor.ads; // adjust to your package

import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.RatingBar;
import android.widget.TextView;

import com.adoreapps.ai.ads.manager.NativeAdManager;
import com.adoreapps.photo.editor.R;

import com.google.android.libraries.ads.mobile.sdk.common.Image;
import com.google.android.libraries.ads.mobile.sdk.nativead.MediaContent;
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd;

/**
 * Replaces the legacy GMA {@code NativeAdView} auto-binding (removed in the
 * Next-Gen SDK). Mirrors the legacy {@code :ads}
 * {@code AdsMobileAdsManager.showNative(...)} binding EXACTLY so all
 * {@code layout_apero_native_*} variants render the same as on the legacy
 * module — only the assets legacy populated are touched; layout-XML default
 * visibilities for everything else are preserved.
 *
 * <p>Legacy parity:
 * <ul>
 *   <li>{@code ad_media} — set main image (or INVISIBLE; preserves layout space)</li>
 *   <li>{@code ad_headline} — always set, never hidden</li>
 *   <li>{@code ad_body} — INVISIBLE on null</li>
 *   <li>{@code ad_call_to_action} — INVISIBLE on null (+ click handler)</li>
 *   <li>{@code ad_app_icon} — GONE on null</li>
 *   <li>{@code ad_stars} — INVISIBLE on null</li>
 *   <li>{@code ad_advertiser} — GONE on null</li>
 *   <li>{@code ad_price} / {@code ad_store} — NOT bound (matches legacy)</li>
 * </ul>
 */
public class FunswapNativeAdBinder implements NativeAdManager.NativeAdBinder {

    @Override
    public void bind(NativeAd nativeAd, View root) {
        // Media — legacy registered the MediaView and let the SDK fill it. On
        // next-gen we surface the main static image via MediaContent. Use
        // INVISIBLE (not GONE) on null so layout dimensions match legacy's
        // empty-MediaView state. If the layout XML marks ad_media GONE up
        // front, treat that as an explicit opt-out (e.g. splash native).
        View media = root.findViewById(R.id.ad_media);
        if (media instanceof ImageView && !optedOut(media)) {
            MediaContent mc = nativeAd.getMediaContent();
            if (mc != null && mc.getMainImage() != null) {
                ((ImageView) media).setImageDrawable(mc.getMainImage());
                media.setVisibility(View.VISIBLE);
            } else {
                media.setVisibility(View.INVISIBLE);
            }
        }

        // Headline — always set, never hidden.
        View headline = root.findViewById(R.id.ad_headline);
        if (headline instanceof TextView && !optedOut(headline)) {
            ((TextView) headline).setText(nullToEmpty(nativeAd.getHeadline()));
        }

        // Body — INVISIBLE on null (preserves space).
        View body = root.findViewById(R.id.ad_body);
        if (body instanceof TextView && !optedOut(body)) {
            String s = nativeAd.getBody();
            if (s == null) {
                body.setVisibility(View.INVISIBLE);
            } else {
                ((TextView) body).setText(s);
                body.setVisibility(View.VISIBLE);
            }
        }

        // Call-to-action — INVISIBLE on null + click handler.
        View cta = root.findViewById(R.id.ad_call_to_action);
        if (cta instanceof TextView && !optedOut(cta)) {
            String s = nativeAd.getCallToAction();
            if (s == null) {
                cta.setVisibility(View.INVISIBLE);
            } else {
                ((TextView) cta).setText(s);
                cta.setVisibility(View.VISIBLE);
            }
        }
        if (cta != null) cta.setOnClickListener(v -> nativeAd.performClick(new Bundle()));
        root.setOnClickListener(v -> nativeAd.performClick(new Bundle()));

        // Icon — GONE on null.
        View icon = root.findViewById(R.id.ad_app_icon);
        if (icon instanceof ImageView && !optedOut(icon)) {
            Image ic = nativeAd.getIcon();
            if (ic == null || ic.getDrawable() == null) {
                icon.setVisibility(View.GONE);
            } else {
                ((ImageView) icon).setImageDrawable(ic.getDrawable());
                icon.setVisibility(View.VISIBLE);
            }
        }

        // Star rating — INVISIBLE on null.
        View stars = root.findViewById(R.id.ad_stars);
        if (stars instanceof RatingBar && !optedOut(stars)) {
            Double r = nativeAd.getStarRating();
            if (r == null) {
                stars.setVisibility(View.INVISIBLE);
            } else {
                ((RatingBar) stars).setRating(r.floatValue());
                stars.setVisibility(View.VISIBLE);
            }
        }

        // Advertiser — GONE on null.
        View advertiser = root.findViewById(R.id.ad_advertiser);
        if (advertiser instanceof TextView && !optedOut(advertiser)) {
            String s = nativeAd.getAdvertiser();
            if (s == null) {
                advertiser.setVisibility(View.GONE);
            } else {
                ((TextView) advertiser).setText(s);
                advertiser.setVisibility(View.VISIBLE);
            }
        }

        // Legacy did NOT bind ad_price or ad_store — leave them at their
        // layout-XML default visibility. (Some funswap layouts intentionally
        // include these views; some hide them; mirror that exactly.)

        // Record the impression once attached.
        root.post(() -> nativeAd.recordImpression(new Bundle()));
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /**
     * A layout can opt an asset out of binding by declaring
     * {@code android:visibility="gone"} in XML — the binder honors that and
     * leaves the view untouched (used by e.g. the splash layout to keep its
     * native ad media-less).
     */
    private static boolean optedOut(View v) {
        return v != null && v.getVisibility() == View.GONE;
    }
}
