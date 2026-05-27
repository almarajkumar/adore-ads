package com.adoreapps.ai.ads.nextgen.dialog;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.os.CountDownTimer;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;

import com.adoreapps.ai.ads.AdCallback;
import com.adoreapps.ai.ads.nextgen.R;
import com.adoreapps.ai.ads.nextgen.manager.AppOpenAdManager;
import com.adoreapps.ai.ads.nextgen.manager.NativeAdManager;
import com.adoreapps.ai.ads.nextgen.wrapper.ApAdError;
import com.adoreapps.ai.ads.nextgen.wrapper.ApAdNative;
import com.adoreapps.ai.ads.settings.AdConstants;
import com.google.android.libraries.ads.mobile.sdk.common.Image;
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd;

/**
 * Full-screen Activity for displaying a native ad with a countdown timer
 * and a skip / close button.
 *
 * <p>Mirrors the legacy {@code :ads} module's
 * {@code FullScreenNativeAdActivity} so consumer call sites are unchanged
 * apart from the import path.
 *
 * <h3>Usage:</h3>
 * <pre>
 * FullScreenNativeAdActivity.show(activity, "NATIVE_SPLASH", 5, true);
 * </pre>
 *
 * <p>The Activity binds the loaded ad directly to its bundled layout (the
 * library's own {@code R.id.ad_*} views) instead of going through the
 * app-level {@link NativeAdManager#setBinder}, so the bundled visuals are
 * consistent regardless of the consumer app's binder.
 */
public class FullScreenNativeAdActivity extends Activity {

    private static final String EXTRA_PLACEMENT = "placement";
    private static final String EXTRA_COUNTDOWN = "countdown";
    private static final String EXTRA_SHOW_SKIP = "show_skip";

    public static final int RESULT_AD_SHOWN = 1;
    public static final int RESULT_AD_SKIPPED = 2;
    public static final int RESULT_AD_FAILED = 3;

    private CountDownTimer countDownTimer;
    private String placementKey;

    /**
     * Launch the full-screen native ad activity.
     *
     * @param activity         Host activity
     * @param placementKey     Native placement key (must already be registered)
     * @param countdownSeconds Seconds before skip/close becomes visible (0 = immediate)
     * @param showSkipButton   true → "Skip"; false → "Close"
     */
    public static void show(Activity activity, String placementKey, int countdownSeconds, boolean showSkipButton) {
        Intent intent = new Intent(activity, FullScreenNativeAdActivity.class);
        intent.putExtra(EXTRA_PLACEMENT, placementKey);
        intent.putExtra(EXTRA_COUNTDOWN, countdownSeconds);
        intent.putExtra(EXTRA_SHOW_SKIP, showSkipButton);
        activity.startActivityForResult(intent, 100);
    }

    /** Launch with default countdown ({@link AdConstants#FULL_SCREEN_COUNTDOWN_SECONDS}) + skip. */
    public static void show(Activity activity, String placementKey) {
        show(activity, placementKey, AdConstants.FULL_SCREEN_COUNTDOWN_SECONDS, true);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN
        );

        // Don't let the App Open ad steal foreground while we're showing.
        if (AppOpenAdManager.isInitialized()) {
            AppOpenAdManager.disableAppResume();
        }

        setContentView(R.layout.nextgen_activity_full_screen_native);

        String placement = getIntent().getStringExtra(EXTRA_PLACEMENT);
        this.placementKey = placement != null ? placement : "NATIVE_SPLASH";
        final int countdown = getIntent().getIntExtra(EXTRA_COUNTDOWN, AdConstants.FULL_SCREEN_COUNTDOWN_SECONDS);
        final boolean showSkip = getIntent().getBooleanExtra(EXTRA_SHOW_SKIP, true);

        final FrameLayout adContainer = findViewById(R.id.ad_container);
        final TextView tvCountdown = findViewById(R.id.tv_countdown);
        final TextView btnSkip = findViewById(R.id.btn_skip);

        // Load only — we bind to our own layout below so the bundled visuals
        // don't depend on the consumer app's NativeAdBinder.
        NativeAdManager.INSTANCE.load(this, placementKey, new AdCallback() {
            @Override
            public void onNativeAds(ApAdNative nativeAd) {
                renderAndStartCountdown(nativeAd, adContainer, tvCountdown, btnSkip,
                        countdown, showSkip);
            }

            @Override
            public void onAdFailedToLoad(@NonNull ApAdError error) {
                setResult(RESULT_AD_FAILED);
                finish();
            }
        });

        btnSkip.setOnClickListener(v -> {
            if (countDownTimer != null) countDownTimer.cancel();
            setResult(RESULT_AD_SKIPPED);
            finish();
        });
    }

    private void renderAndStartCountdown(ApAdNative wrapper, FrameLayout adContainer,
                                          TextView tvCountdown, TextView btnSkip,
                                          int countdown, boolean showSkipAfter) {
        View adView = getLayoutInflater().inflate(
                R.layout.nextgen_full_screen_native_ad, adContainer, false);
        bindNativeAssets(wrapper.getNativeAd(), adView);
        adContainer.removeAllViews();
        adContainer.addView(adView);

        startCountdown(countdown, showSkipAfter, tvCountdown, btnSkip);
    }

    private void bindNativeAssets(NativeAd ad, View adView) {
        TextView headline = adView.findViewById(R.id.ad_headline);
        TextView body = adView.findViewById(R.id.ad_body);
        TextView cta = adView.findViewById(R.id.ad_call_to_action);
        ImageView icon = adView.findViewById(R.id.ad_app_icon);
        TextView advertiser = adView.findViewById(R.id.ad_advertiser);

        if (headline != null) headline.setText(safe(ad.getHeadline()));
        if (body != null) body.setText(safe(ad.getBody()));
        if (advertiser != null) advertiser.setText(safe(ad.getAdvertiser()));

        if (cta != null) {
            cta.setText(safe(ad.getCallToAction()));
            cta.setOnClickListener(v -> ad.performClick(new Bundle()));
        }
        if (icon != null) {
            Image iconImage = ad.getIcon();
            if (iconImage != null && iconImage.getDrawable() != null) {
                icon.setImageDrawable(iconImage.getDrawable());
                icon.setVisibility(View.VISIBLE);
            } else {
                icon.setVisibility(View.GONE);
            }
        }

        adView.post(() -> ad.recordImpression(new Bundle()));
    }

    private void startCountdown(int seconds, boolean showSkipAfter,
                                 TextView tvCountdown, TextView btnSkip) {
        if (seconds <= 0) {
            btnSkip.setText(showSkipAfter ? "Skip" : "Close");
            btnSkip.setVisibility(View.VISIBLE);
            setResult(RESULT_AD_SHOWN);
            return;
        }

        tvCountdown.setVisibility(View.VISIBLE);
        tvCountdown.setText(String.valueOf(seconds));

        countDownTimer = new CountDownTimer(seconds * 1000L, 1000) {
            @Override public void onTick(long millisUntilFinished) {
                int remaining = (int) (millisUntilFinished / 1000) + 1;
                tvCountdown.setText(String.valueOf(remaining));
            }
            @Override public void onFinish() {
                tvCountdown.setVisibility(View.GONE);
                btnSkip.setText(showSkipAfter ? "Skip" : "Close");
                btnSkip.setVisibility(View.VISIBLE);
                setResult(RESULT_AD_SHOWN);
            }
        };
        countDownTimer.start();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (countDownTimer != null) countDownTimer.cancel();
        if (AppOpenAdManager.isInitialized()) {
            AppOpenAdManager.enableAppResume();
        }
    }

    @Override
    public void onBackPressed() {
        // Block back press during the ad — match legacy behaviour.
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
