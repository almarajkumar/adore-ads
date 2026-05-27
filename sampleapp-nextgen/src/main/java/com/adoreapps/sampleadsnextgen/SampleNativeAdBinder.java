package com.adoreapps.sampleadsnextgen;

import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import com.adoreapps.ai.ads.nextgen.manager.NativeAdManager;
import com.google.android.libraries.ads.mobile.sdk.common.Image;
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd;

/**
 * Bridges a Next-Gen {@link NativeAd} to a layout's asset views.
 *
 * <p>The next-gen SDK no longer ships a {@code NativeAdView} that wires
 * impression / click recording automatically — apps must do it manually:
 * <ul>
 *   <li>Set text on headline / body / CTA / advertiser views.</li>
 *   <li>Set the icon drawable.</li>
 *   <li>Wire the CTA's {@code OnClickListener} to {@link NativeAd#performClick(Bundle)}.</li>
 *   <li>Record the impression once the view is laid out.</li>
 * </ul>
 *
 * <p>This implementation expects layout IDs:
 * {@code R.id.ad_headline}, {@code R.id.ad_body}, {@code R.id.ad_call_to_action},
 * {@code R.id.ad_app_icon}, {@code R.id.ad_advertiser}.
 */
public class SampleNativeAdBinder implements NativeAdManager.NativeAdBinder {

    @Override
    public void bind(NativeAd nativeAd, View inflatedAdView) {
        TextView headline = inflatedAdView.findViewById(R.id.ad_headline);
        TextView body = inflatedAdView.findViewById(R.id.ad_body);
        TextView cta = inflatedAdView.findViewById(R.id.ad_call_to_action);
        TextView advertiser = inflatedAdView.findViewById(R.id.ad_advertiser);
        ImageView icon = inflatedAdView.findViewById(R.id.ad_app_icon);

        if (headline != null) headline.setText(nullToEmpty(nativeAd.getHeadline()));
        if (body != null) body.setText(nullToEmpty(nativeAd.getBody()));
        if (advertiser != null) advertiser.setText(nullToEmpty(nativeAd.getAdvertiser()));

        if (cta != null) {
            cta.setText(nullToEmpty(nativeAd.getCallToAction()));
            cta.setOnClickListener(v -> nativeAd.performClick(new Bundle()));
        }

        if (icon != null) {
            Image iconImage = nativeAd.getIcon();
            if (iconImage != null && iconImage.getDrawable() != null) {
                icon.setImageDrawable(iconImage.getDrawable());
                icon.setVisibility(View.VISIBLE);
            } else {
                icon.setVisibility(View.GONE);
            }
        }

        // Record the impression once the view is attached and measured.
        inflatedAdView.post(() -> nativeAd.recordImpression(new Bundle()));
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
