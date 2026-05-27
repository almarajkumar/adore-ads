package com.adoreapps.sampleadsnextgen;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.adoreapps.ai.ads.AdCallback;
import com.adoreapps.ai.ads.AdoreAds;
import com.adoreapps.ai.ads.interfaces.AdFinished;
import com.adoreapps.ai.ads.nextgen.dialog.FullScreenNativeAdActivity;
import com.adoreapps.ai.ads.nextgen.wrapper.ApAdError;
import com.adoreapps.ai.ads.nextgen.wrapper.ApRewardItem;

/**
 * Single-screen demo of all 5 next-gen ad formats:
 *  - Banner (loaded inline, lifecycle-bound)
 *  - Native (loaded inline via the registered SampleNativeAdBinder)
 *  - Interstitial (button)
 *  - Reward (button)
 *  - App Open (auto-shows on resume — see SampleApp.onCreate)
 */
public class MainActivity extends AppCompatActivity {

    private static final String TAG = "MainActivity";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        FrameLayout bannerContainer = findViewById(R.id.banner_container);
        FrameLayout nativeContainer = findViewById(R.id.native_container);
        Button btnInterstitial = findViewById(R.id.btn_interstitial);
        Button btnReward = findViewById(R.id.btn_reward);
        Button btnFullScreen = findViewById(R.id.btn_fullscreen_native);
        Button btnCollapsible = findViewById(R.id.btn_collapsible_banner);
        TextView rewardLabel = findViewById(R.id.tv_reward_status);

        // ---------- Banner ----------
        AdoreAds.getInstance().bannerAds()
                .loadAndShowBannerAd(this, "BANNER_HOME", bannerContainer);
        AdoreAds.getInstance().bannerAds()
                .bindLifecycle(this, "BANNER_HOME", bannerContainer);

        // ---------- Native ----------
        AdoreAds.getInstance().nativeAds().loadAndShow(
                /* activity */    this,
                /* container */   nativeContainer,
                /* shimmer */     null,
                /* layoutId */    R.layout.native_ad,
                /* placement */   "NATIVE_HOME"
        );

        // ---------- Interstitial ----------
        btnInterstitial.setOnClickListener(v ->
                AdoreAds.getInstance().interstitialAds().loadAndShowByPlacement(
                        this, "INTER_HOME",
                        new AdFinished() {
                            @Override public void onAdFinished() {
                                toast("Interstitial closed");
                            }
                            @Override public void onAdFailed() {
                                toast("Interstitial failed");
                            }
                        }
                )
        );

        // ---------- Reward ----------
        btnReward.setOnClickListener(v ->
                AdoreAds.getInstance().rewardAds().loadAndShowByPlacement(
                        this, "REWARD_BONUS",
                        new AdCallback() {
                            @Override public void onUserEarnedReward(ApRewardItem reward) {
                                rewardLabel.setText(getString(
                                        R.string.reward_earned, reward.getAmount(), reward.getType()));
                            }
                            @Override public void onAdFailedToLoad(@androidx.annotation.NonNull ApAdError error) {
                                toast("Reward failed: " + error.getMessage());
                            }
                            @Override public void onNextScreen() {
                                // proceed regardless of whether the user earned
                            }
                        }
                )
        );

        // ---------- Full-screen native ----------
        btnFullScreen.setOnClickListener(v ->
                FullScreenNativeAdActivity.show(this, "NATIVE_FULLSCREEN", 5, true));

        // ---------- Collapsible banner (separate screen) ----------
        btnCollapsible.setOnClickListener(v ->
                startActivity(new Intent(this, CollapsibleBannerActivity.class)));
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
