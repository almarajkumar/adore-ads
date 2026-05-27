package com.adoreapps.sampleads;

import android.os.Bundle;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;

import com.adoreapps.ai.ads.AdoreAds;

/**
 * Validates collapsible banner behaviour per the AdMob spec:
 * https://developers.google.com/ad-manager/mobile-ads-sdk/android/banner/collapsible
 *
 * The banner is anchored to the bottom of the screen so the expanded
 * portion grows upward over the content on first impression. Tapping the
 * close button collapses it back to the standard anchored size.
 *
 * Anchor (BOTTOM) is configured in {@link SampleAdsApp} via
 * {@code PlacementConfig.Builder.setCollapsibleAnchor(CollapsibleAnchor.BOTTOM)}.
 */
public class CollapsibleBannerActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_collapsible_banner);

        FrameLayout bannerContainer = findViewById(R.id.collapsible_banner_container);

        AdoreAds.getInstance().bannerAds().loadAndShowBannerAd(
                this, "BANNER_COLLAPSIBLE", bannerContainer);
        AdoreAds.getInstance().bannerAds().bindLifecycle(
                this, "BANNER_COLLAPSIBLE", bannerContainer);
    }
}
