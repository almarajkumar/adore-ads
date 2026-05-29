package com.adoreapps.ai.ads.core;

import android.app.Activity;
import android.util.Log;
import android.widget.FrameLayout;

import androidx.annotation.LayoutRes;

import com.adoreapps.ai.ads.AdCallback;
import com.adoreapps.ai.ads.manager.NativeAdManager;
import com.adoreapps.ai.ads.model.AdsResponse;
import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd;

import java.util.List;

/**
 * Legacy-compatible facade over low-level native ad operations, kept so app
 * code written against the {@code :ads} module compiles unchanged. Delegates
 * to {@link NativeAdManager} on the Next-Gen SDK.
 *
 * <p>Only the members consumed by existing apps are provided:
 * {@code setUseTestAdIds}, {@code loadAlternateNative}, {@code showNative}.
 */
public class AdsMobileAdsManager {

    private static final String TAG = "AdsMobileAdsManager-NG";
    private static volatile AdsMobileAdsManager instance;

    private boolean useTestAdIds = false;

    private AdsMobileAdsManager() {}

    public static AdsMobileAdsManager getInstance() {
        if (instance == null) {
            synchronized (AdsMobileAdsManager.class) {
                if (instance == null) instance = new AdsMobileAdsManager();
            }
        }
        return instance;
    }

    /** Test ad IDs are primarily driven by {@code AdoreAdsConfig.setUseTestAdIds(...)};
     *  this stores the flag for source compatibility. Ignored in release builds. */
    public void setUseTestAdIds(boolean value) {
        if (value && !com.adoreapps.ai.ads.BuildConfig.DEBUG) {
            Log.w(TAG, "setUseTestAdIds(true) ignored in release build");
            return;
        }
        this.useTestAdIds = value;
    }

    public boolean isUseTestAdIds() {
        return useTestAdIds;
    }

    /** Waterfall-load a native ad over an explicit list of ad unit IDs. */
    public void loadAlternateNative(Activity activity, List<String> adUnitIds, AdCallback callback) {
        NativeAdManager.getInstance().loadByAdUnitIds(activity, adUnitIds, callback);
    }

    /**
     * Legacy parity no-op. The Next-Gen SDK and its mediation adapters receive
     * UMP consent state via the standard {@code MobileAds} init flow; manual
     * per-network propagation is no longer required. Retained so apps that
     * called this on the legacy module compile unchanged.
     */
    public void updateConsentNetworks(android.app.Activity activity, boolean canRequestAds) {
        Log.d(TAG, "updateConsentNetworks(canRequestAds=" + canRequestAds + ") — no-op on Next-Gen");
    }

    /** Render a previously-loaded native ad into a container via the registered binder. */
    public void showNative(Activity activity, AdsResponse<NativeAd> response,
                           FrameLayout container, @LayoutRes int layoutId) {
        if (response == null || response.getAds() == null) return;
        NativeAdManager.getInstance().showNativeAd(activity, response.getAds(), container, layoutId);
    }
}
