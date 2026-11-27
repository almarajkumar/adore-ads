# Adore Ads Next-Gen — Integration Guide

This guide is for app developers integrating the **`:ads-nextgen`** module —
an AdMob-only ad library built on the Google Mobile Ads (GMA) **Next-Gen**
SDK (`com.google.android.libraries.ads.mobile.sdk:ads-mobile-sdk:1.0.x`).

If you're integrating the legacy `:ads` library, see [INTEGRATION.md](INTEGRATION.md)
instead. The two libraries are not meant to be used in the same app.

---

## When to use `:ads-nextgen` vs `:ads`

|                              | `:ads` (legacy) | `:ads-nextgen`               |
| ---------------------------- | --------------- | ---------------------------- |
| Underlying SDK               | `play-services-ads:25.x` | `ads-mobile-sdk:1.0.x` |
| Language                     | Java            | Kotlin internals + Java API  |
| Mediation                    | All adapters    | All adapters                 |
| Native ad binding            | Auto via `NativeAdView` | Manual via `NativeAdBinder` |
| Auto-refresh / preload       | Yes             | Not yet                      |
| Collapsible banner           | **Works**       | **Returns flat banner — `ads-mobile-sdk:1.0.1` serving issue** |
| Stability                    | Production      | Early                        |

**Collapsible banner caveat (verified empirically on 2026-05-06):** Sending
`setGoogleExtrasBundle({"collapsible": "bottom"})` on a
`BannerAdRequest` reaches the SDK and fires the request, but AdMob's
serving stack returns a flat banner (`isCollapsible=false`,
`served=requested`) for next-gen requests on test inventory. The same ad
unit ID on the same device returns a collapsible MREC when requested via
the legacy `:ads` module. Until a fix lands in `ads-mobile-sdk`, keep
collapsible-banner placements on `:ads`.

For most production apps today, `:ads` is the safer choice. Pick `:ads-nextgen`
when you want to be on the new SDK from the start or when Google deprecates
the legacy SDK.

---

## 1. Add the Maven repository

In **`settings.gradle`** (project root):

```groovy
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()

        // Adore Ads private Maven
        maven {
            url = uri("https://maven.pkg.github.com/almarajkumar/adore-ads")
            credentials {
                username = findProperty("gpr.user") ?: System.getenv("GITHUB_USERNAME")
                password = findProperty("gpr.key") ?: System.getenv("GITHUB_TOKEN")
            }
        }

        // Mediation repos (Mintegral, Pangle, ironSource)
        maven { url = uri("https://dl-maven-android.mintegral.com/repository/mbridge_android_sdk_oversea") }
        maven { url = uri("https://artifact.bytedance.com/repository/pangle/") }
        maven { url = uri("https://android-sdk.is.com/") }
    }
}
```

Add credentials to `~/.gradle/gradle.properties`:

```properties
gpr.user=your-github-username
gpr.key=ghp_your_personal_access_token
```

---

## 2. Add the dependency

In your **app's `build.gradle`**:

```groovy
dependencies {
    implementation 'com.adoreapps.ai:ads-nextgen:1.0.73'
    // ads-core is pulled in transitively.
    // Optional: automatic full-screen ads on screen transitions.
    implementation 'com.adoreapps.ai:auto-ads:1.0.24'
}
```

Current versions and what changed in each are in [CHANGELOG.md](../CHANGELOG.md).
`ads-nextgen` 1.0.68+ is built on the GMA Next-Gen SDK `ads-mobile-sdk` **1.6.0**.

**Minimum requirements** (per the next-gen SDK):

- `compileSdk = 35`
- `minSdk = 24`
- Kotlin Gradle Plugin **2.2.0+** if your app uses Kotlin

If your project doesn't already use Kotlin, you don't need to add the plugin —
`:ads-nextgen` is a library and ships its own Kotlin classes.

---

## 3. AndroidManifest setup

The User Messaging Platform (UMP) SDK still reads the AdMob App ID from a
manifest meta-data tag — even though the next-gen SDK itself takes the App ID
at init time:

```xml
<application ...>
    <!-- Replace with your real AdMob App ID — this is Google's test ID. -->
    <meta-data
        android:name="com.google.android.gms.ads.APPLICATION_ID"
        android:value="ca-app-pub-3940256099942544~3347511713" />
</application>
```

`INTERNET` and `ACCESS_NETWORK_STATE` permissions ship with `:ads-nextgen`'s
manifest and are merged automatically.

---

## 4. Initialize in your `Application`

```java
public class MyApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();

        AdoreAdsConfig config = new AdoreAdsConfig.Builder(this)
            .setApplicationId("ca-app-pub-XXXXXXXXXXXXXXXX~YYYYYYYYYY")
            .setAdsEnabled(true)
            .setUseTestAdIds(BuildConfig.DEBUG)

            .addInterstitialPlacement("INTER_HOME", new PlacementConfig(
                Arrays.asList("ca-app-pub-.../high", "ca-app-pub-.../low"), true))

            .addBannerPlacement("BANNER_HOME", new PlacementConfig(
                Arrays.asList("ca-app-pub-.../banner"), true))

            .addNativePlacement("NATIVE_HOME", new PlacementConfig(
                Arrays.asList("ca-app-pub-.../native"), true))

            .addRewardPlacement("REWARD_BONUS", new PlacementConfig(
                Arrays.asList("ca-app-pub-.../reward"), true))

            .setAppOpenAdIds(Collections.singletonList("ca-app-pub-.../app_open"))

            .setInterstitialCooldownSeconds(30)
            .build();

        AdoreAds.init(this, config);

        // Native ad binder — REQUIRED before showing native ads.
        // See section 6 below.
        NativeAdManager.setBinder(new MyNativeAdBinder());

        // Mediation consent (call AFTER UMP gathers consent in your splash).
        AdoreAds.getInstance().mediation().initializeAll(this, /* hasConsent */ true);
    }
}
```

---

## 5. Showing each ad format

Same call shapes as the legacy `:ads` module — apps switching between the
two libraries usually only need to update import statements for the wrapper
types (`ApAdError`, `ApInterstitialAd`, `ApRewardItem` now under
`com.adoreapps.ai.ads.nextgen.wrapper`).

### Interstitial

```java
AdoreAds.getInstance().interstitialAds().loadAndShowByPlacement(
    activity, "INTER_HOME",
    new AdFinished() {
        @Override public void onAdFinished() { /* ad closed */ }
        @Override public void onAdFailed()   { /* fall through */ }
    });
```

The first show on a placement triggers a load-and-show. A 30-second cooldown
is applied automatically (configurable via `setInterstitialCooldownSeconds`)
to throttle back-to-back interstitials. Set
`PlacementConfig.Builder.setBypassCooldownCheck(true)` for revenue-critical
placements (e.g. splash) that should always run.

### Banner

```java
FrameLayout container = findViewById(R.id.banner_container);

AdoreAds.getInstance().bannerAds()
    .loadAndShowBannerAd(activity, "BANNER_HOME", container);

// Optional — destroys the AdView when the activity is destroyed.
AdoreAds.getInstance().bannerAds()
    .bindLifecycle(activity, "BANNER_HOME", container);
```

To use a different size:

```java
AdoreAds.getInstance().bannerAds()
    .loadAndShowBannerAd(activity, "BANNER_HOME", container, BannerSize.MEDIUM_RECTANGLE);
```

#### Smart-refresh banners (1.0.69+)

Set `"smart_refresh": true` on a banner placement, in `ads_placements.json` or its Remote Config JSON. The placement then uses a buffered `BannerRefreshView` instead of the auto-refreshing `AdView`:
- it preloads a few ads;
- it swaps them into one view;
- it schedules each refresh by the ad source that served the current ad.

The same `loadAndShowBannerAd` / `bindLifecycle` calls work. Configure the buffer and rates once at startup:

```java
BannerAdManager.setSmartRefreshConfiguration(
    new BannerRefreshConfiguration.Builder()
        .setAdsBufferSize(3)                       // 1–10
        .setDefaultRefreshRateInSeconds(60)        // 5–150
        .setAdSourceRefreshRatesInSeconds(perSource) // e.g. {"ADMOB_NETWORK": 60, "APPLOVIN": 30}
        .build());
```

The apps keep these values in `ads_placements.json` → `banner_refresh_config` (`ads_buffer_size`, `default_refresh_rate_seconds`, `ad_source_refresh_rates_seconds`). Remote Config `ad_banner_refresh_config` can override them.

Limits of the smart-refresh path:
- it uses the placement's **first ad unit only**, with no waterfall;
- it doesn't apply `collapsible_anchor`.

Since 1.0.71 its requests, impressions, clicks, revenue and wasted (expired-unshown) ads reach `AdAnalytics` and Firebase like any other banner.

### Reward

```java
AdoreAds.getInstance().rewardAds().loadAndShowByPlacement(
    activity, "REWARD_BONUS",
    new AdCallback() {
        @Override public void onUserEarnedReward(ApRewardItem reward) {
            // grant reward — reward.getAmount() / reward.getType()
        }
        @Override public void onNextScreen() {
            // proceed regardless of whether the user earned
        }
    });
```

If you don't need the fine-grained `AdCallback` events, the simpler
`AdFinished` overload also works (same as interstitial).

### Native

```java
AdoreAds.getInstance().nativeAds().loadAndShow(
    /* activity */    activity,
    /* container */   findViewById(R.id.native_container),
    /* shimmer */     null,                     // optional loading view
    /* layoutId */    R.layout.my_native_ad,    // your asset layout
    /* placement */   "NATIVE_HOME"
);
```

You **must** register a `NativeAdBinder` once at startup — see section 6.

**Carousels** (`"carousel": true` placements) are shown with `showWithAutoRefresh`. Pass a `NativeShowCallback` to learn the real outcome (1.0.70+):

```java
NativeAdManager.getInstance().showWithAutoRefresh(
    activity, container, shimmer, R.layout.my_native_ad, "NATIVE_HOME",
    "HomeFragment", getViewLifecycleOwner(),
    new NativeShowCallback() {
        @Override public void onAdShown() { /* an ad is on screen */ }
        @Override public void onAdNotAvailable() { /* nothing to show: hide the slot */ }
    });
```

On low-memory phones (app heap limit 256 MB or less), carousels hold and load **one** ad instead of 2–3 (1.0.72+), because ad-SDK out-of-memory crashes cluster there. No app change is needed.

### App Open

App Open ads show automatically when the app returns to the foreground. Just
make sure `AdoreAdsConfig.Builder.setAppOpenAdIds(...)` is set in
`Application.onCreate`; the manager hooks
`ProcessLifecycleOwner` for you.

```java
// Disable temporarily before navigating to an ad-unsafe activity:
AdoreAds.getInstance().appOpenAds().disableAppResume();

// Re-enable when safe:
AdoreAds.getInstance().appOpenAds().enableAppResume();

// Disable for specific activities (e.g. another full-screen ad's host):
AdoreAds.getInstance().appOpenAds().disableLoadAtActivity(SplashActivity.class);

// Force load a fresh ad:
AdoreAds.getInstance().appOpenAds().fetchAd();
```

`setMinShowIntervalMs` defaults to 4 hours — match the legacy module's
session-cooldown semantics by setting it to a smaller value during testing.

---

### Full-screen ads and AutoAds together (1.0.70+)

If the app also uses `auto-ads`, both systems share one record of the full-screen ad on screen (`FullScreenAdCoordinator` in `ads-core`):
- **No stacking:** neither shows over the other's ad. Interstitial and app-open skip while another system's ad is up.
- **Quiet period:** after any full-screen ad closes, automatic ads stay away for **3 s**. The first screen transition after an ad, which is the return from it, never triggers an ad. Change the length with `FullScreenAdCoordinator.setQuietPeriodMs(ms)`; `0` turns it off.
- **Interstitial, app-open and rewarded** mark themselves *before* `show()`, so a network's late "shown" callback can't confuse AutoAds.

AutoAds' `ads_shown max:N` cap counts per day and survives app restarts (auto-ads 1.0.21+).

### AutoAds in React Native, Flutter or other single-Activity apps (auto-ads 1.0.24+)

AutoAds detects screen changes from Activity and Fragment lifecycles. Apps whose screens are drawn by React Native, Flutter or a WebView live in one Activity, so it would never see a transition. Report screens yourself instead:

```kotlin
// Once, for the host Activity (e.g. MainActivity.onCreate)
AutoAds.getInstance().useManualScreenTracking(this)

// On every real navigation (de-duplicate: every call counts, even with the same name)
AutoAds.getInstance().onScreenChanged("/game/pinball")
```

- `useManualScreenTracking` stops that Activity's own start, and the Fragments inside it (react-native-screens uses Fragments), from counting as transitions.
- `onScreenChanged` counts exactly like an Activity change: config rules, the daily `ads_shown` cap, `AdGate`, exclusions, the quiet period and the shared full-screen state all apply.
- Both are safe to call from any thread (React Native and Flutter bridges call off the main thread).
- Activity-name exclusions (`setAdExcludedActivities`, …) don't apply to these screens, because they're all in one Activity. Skip calling `onScreenChanged` for screens that should never trigger an ad.

## 6. Native ad binding (required)

The next-gen SDK no longer ships a `NativeAdView` — your app is responsible
for wiring asset views and click/impression recording. Implement
`NativeAdManager.NativeAdBinder` once and register it at startup:

```java
public class MyNativeAdBinder implements NativeAdManager.NativeAdBinder {
    @Override
    public void bind(NativeAd nativeAd, View inflatedAdView) {
        TextView headline = inflatedAdView.findViewById(R.id.ad_headline);
        TextView body     = inflatedAdView.findViewById(R.id.ad_body);
        TextView cta      = inflatedAdView.findViewById(R.id.ad_call_to_action);
        ImageView icon    = inflatedAdView.findViewById(R.id.ad_app_icon);

        headline.setText(nativeAd.getHeadline());
        body.setText(nativeAd.getBody());
        cta.setText(nativeAd.getCallToAction());

        Image iconImage = nativeAd.getIcon();
        if (iconImage != null && iconImage.getDrawable() != null) {
            icon.setImageDrawable(iconImage.getDrawable());
        }

        // CTA click — must call performClick() so the SDK records the click.
        cta.setOnClickListener(v -> nativeAd.performClick(new Bundle()));

        // Record the impression once the view is laid out.
        inflatedAdView.post(() -> nativeAd.recordImpression(new Bundle()));
    }
}
```

Register it once:

```java
NativeAdManager.setBinder(new MyNativeAdBinder());
```

A working sample is at
[sampleapp-nextgen/.../SampleNativeAdBinder.java](../sampleapp-nextgen/src/main/java/com/adoreapps/sampleadsnextgen/SampleNativeAdBinder.java).

---

## 7. Mediation

`:ads-nextgen` ships adapters for: AppLovin, InMobi, ironSource (Unity LevelPlay),
Vungle/Liftoff, Meta Audience Network, Mintegral, Pangle, Unity. No further
gradle dependencies are needed.

**Consent propagation** — call after UMP completes:

```java
AdoreAds.getInstance().mediation().applyConsent(this, /* hasConsent */ true);
```

This sets:

- Vungle GDPR + CCPA
- MBridge consent
- Unity GDPR + privacy
- InMobi GDPR
- ironSource (LevelPlay) GDPR + CCPA `do_not_sell`

AppLovin (13.6+), Pangle (7.9+), and MBridge (17.1+) read consent from the
IAB TCF string written by UMP automatically — no explicit setters needed.

To skip Meta Audience Network (e.g. to reduce APK size):

```java
AdoreAds.getInstance().mediation().initializeAll(this, hasConsent, /* facebookEnabled */ false);
```

---

## 8. Analytics

`:ads-core` defines an SDK-neutral `AdAnalytics.Sink` interface that receives
every ad lifecycle event. The default sink is a no-op — install your own to
forward events to Firebase Analytics, Adjust, or your in-house tracker:

```java
AdAnalytics.setSink(new AdAnalytics.Sink() {
    @Override public void onAdRequest(Context c, AdType t, String id) { /* ... */ }
    @Override public void onAdLoaded(Context c, AdType t, String id) { /* ... */ }
    @Override public void onAdImpression(Context c, AdImpressionEvent e) {
        // e.getValueMicros(), e.getCurrencyCode(), e.getAdUnitId(), e.getAdType()
    }
    @Override public void onAdPaid(Context c, AdImpressionEvent e) { /* ... */ }
    @Override public void onAdClicked(Context c, AdType t, String id) { /* ... */ }
    @Override public void onAdClosed(Context c, AdType t, String id) { /* ... */ }
    @Override public void onAdShowFailed(Context c, AdType t, String id, String reason) { /* ... */ }
});
```

A working sample is at
[LoggingAnalyticsSink.java](../sampleapp-nextgen/src/main/java/com/adoreapps/sampleadsnextgen/LoggingAnalyticsSink.java).

### Firebase events the library logs

| Event | When | Notes |
|---|---|---|
| `ad_impression` | Each paid impression | GA4-standard event with `value`, `currency`, `ad_platform`, `ad_source`, `ad_format`, `ad_unit_name`. This is what Google Ads reads for ad revenue (1.0.67+). |
| `paid_ad_impression` | Each paid impression | Custom event, kept alongside `ad_impression` |
| `ad_clicked` | Each ad click | Not `ad_click`: that name is reserved by Firebase and was silently dropped before 1.0.73. The `AdAnalytics` sink / placement listener still gets `ad_click`. |
| A placement's `view_event` / `click_event` | Impression / click of that placement | Set per placement in `ads_placements.json` (e.g. `"view_event": "home_ad_banner_view"`). Banner, native, interstitial, rewarded and PiP placements (1.0.73+). |

Remote Config fetches time out after **8 s** (1.0.67+), so a slow network can't hold up the first ad.

---

## 9. Test ad units

`AdoreAdsConfig.Builder.setUseTestAdIds(true)` (gated on debug builds) swaps
all ad unit IDs for Google's official test units:

| Format        | Test ID                                     |
| ------------- | ------------------------------------------- |
| Interstitial  | `ca-app-pub-3940256099942544/1033173712`    |
| Banner        | `ca-app-pub-3940256099942544/9214589741`    |
| Native        | `ca-app-pub-3940256099942544/2247696110`    |
| Rewarded      | `ca-app-pub-3940256099942544/5224354917`    |
| App Open      | `ca-app-pub-3940256099942544/9257395921`    |

These are also exposed as constants on `AdConstants`.

---

## 10. Migration from `:ads` to `:ads-nextgen`

In most cases, the migration is:

1. Swap the gradle dependency:
   ```diff
   - implementation 'com.adoreapps.ai:ads:1.5.x'
   + implementation 'com.adoreapps.ai:ads-nextgen:1.0.x'
   ```
2. Add `setApplicationId(...)` to your `AdoreAdsConfig.Builder` chain.
3. Update wrapper imports — `com.adoreapps.ai.ads.wrapper.*` is now
   `com.adoreapps.ai.ads.nextgen.wrapper.*`.
4. Implement a `NativeAdBinder` (the legacy auto-binder is gone).
5. Bump your project's Kotlin Gradle Plugin to **2.2.0+**.

The features listed in the comparison table at the top (auto-refresh,
carousel, preload pool, AdMob preloader API) are not yet ported — apps that
rely on them should wait or contribute the implementation.

---

## 11. Sample app

A complete working sample is at
[`sampleapp-nextgen/`](../sampleapp-nextgen/) — Application setup, all 5 ad
formats, the native binder, and a logging analytics sink.

Run it:

```bash
./gradlew :sampleapp-nextgen:installDebug
adb shell am start -n com.adoreapps.sampleadsnextgen/.MainActivity
```
