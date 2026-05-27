package com.adoreapps.sampleadsnextgen;

import android.os.Bundle;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;

import com.adoreapps.ai.ads.AdoreAds;

/**
 * Demonstrates the BANNER_COLLAPSIBLE placement.
 *
 * <p><b>Known limitation:</b> as of {@code ads-mobile-sdk:1.0.1}, AdMob's
 * serving stack returns a flat banner even when
 * {@code setGoogleExtrasBundle({"collapsible": "bottom"})} is set on the
 * request. The same ad unit served via the legacy {@code :ads} module on
 * the same device returns a collapsible MREC reliably. Apps that need
 * collapsible behaviour today should keep those placements on the legacy
 * module until next-gen ships a fix.
 */
public class CollapsibleBannerActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_collapsible_banner);

        FrameLayout container = findViewById(R.id.collapsible_banner_container);

        AdoreAds.getInstance().bannerAds()
                .loadAndShowBannerAd(this, "BANNER_COLLAPSIBLE", container);
        AdoreAds.getInstance().bannerAds()
                .bindLifecycle(this, "BANNER_COLLAPSIBLE", container);
    }
}
