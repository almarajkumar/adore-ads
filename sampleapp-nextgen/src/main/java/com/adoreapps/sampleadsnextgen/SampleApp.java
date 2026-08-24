package com.adoreapps.sampleadsnextgen;

import android.app.Application;
import android.util.Log;

import com.adoreapps.ai.ads.AdoreAds;
import com.adoreapps.ai.ads.AdoreAdsConfig;
import com.adoreapps.ai.ads.PlacementConfig;
import com.adoreapps.ai.ads.event.AdAnalytics;
import com.adoreapps.ai.ads.manager.NativeAdManager;
import com.adoreapps.ai.ads.settings.AdConstants;
import com.adoreapps.ai.ads.settings.CollapsibleAnchor;

import java.util.Arrays;
import java.util.Collections;

/**
 * Sample app for the next-gen Adore Ads module. Demonstrates initializing all 5
 * ad formats with Google's test ad unit IDs.
 *
 * Replace the application ID and ad unit IDs with your production values
 * before releasing — Google rejects apps that ship with the test IDs.
 */
public class SampleApp extends Application {

    private static final String TAG = "SampleApp";

    /** Google's official AdMob test app ID — switch to your real one in production. */
    private static final String TEST_APP_ID = "ca-app-pub-3940256099942544~3347511713";

    @Override
    public void onCreate() {
        super.onCreate();

        AdoreAdsConfig config = new AdoreAdsConfig.Builder(this)
                .setApplicationId(TEST_APP_ID)
                .setAdsEnabled(true)
                .setUseTestAdIds(true)
                .setFacebookEnabled(false)

                .addInterstitialPlacement("INTER_HOME", new PlacementConfig(
                        Collections.singletonList(AdConstants.TEST_INTERSTITIAL_AD_ID), true))

                .addBannerPlacement("BANNER_HOME", new PlacementConfig(
                        Collections.singletonList(AdConstants.TEST_BANNER_AD_ID), true))

                // Collapsible banner — anchored at bottom, expands upward on first impression.
                .addBannerPlacement("BANNER_COLLAPSIBLE", new PlacementConfig.Builder()
                        .setAdUnitIds(Collections.singletonList(AdConstants.TEST_BANNER_AD_ID))
                        .setCollapsibleAnchor(CollapsibleAnchor.BOTTOM)
                        .setEnabled(true)
                        .build())

                .addNativePlacement("NATIVE_HOME", new PlacementConfig(
                        Collections.singletonList(AdConstants.TEST_NATIVE_AD_ID), true))

                // Native carousel — loads several units in parallel and shows them in a
                // ViewPager2 that auto-slides. Enable with setCarousel(true); the SDK renders
                // the carousel automatically when nativeAds().showCarousel(...) is called.
                .addNativePlacement("NATIVE_CAROUSEL", new PlacementConfig.Builder()
                        .setAdUnitIds(Arrays.asList(
                                AdConstants.TEST_NATIVE_AD_ID,
                                AdConstants.TEST_NATIVE_AD_ID,
                                AdConstants.TEST_NATIVE_AD_ID))
                        .setEnabled(true)
                        .setCarousel(true)
                        .setCarouselCircular(true)
                        .setCarouselSlideIntervalSeconds(4)
                        .setCarouselMaxAds(3)
                        .setCarouselPreload(true)
                        .build())

                // Native used by the full-screen native ad activity.
                .addNativePlacement("NATIVE_FULLSCREEN", new PlacementConfig(
                        Collections.singletonList(AdConstants.TEST_NATIVE_AD_ID), true))

                .addRewardPlacement("REWARD_BONUS", new PlacementConfig(
                        Collections.singletonList(AdConstants.TEST_REWARD_AD_ID), true))

                .setAppOpenAdIds(Arrays.asList(AdConstants.TEST_APP_OPEN_AD_ID))

                .setInterstitialCooldownSeconds(15)
                .build();

        AdoreAds.init(this, config);

        // Optional: install the bundled native ad binder so loadAndShow(...)
        // can populate asset views automatically.
        NativeAdManager.setBinder(new SampleNativeAdBinder());

        // Optional: log all ad events to logcat for debugging.
        AdAnalytics.setSink(new LoggingAnalyticsSink());

        // Optional: propagate consent to mediation networks. In a real app,
        // call this AFTER UMP gathers user consent.
        AdoreAds.getInstance().mediation().initializeAll(this, /* hasConsent */ true);

        Log.i(TAG, "AdoreAds Next-Gen initialized");
    }
}
