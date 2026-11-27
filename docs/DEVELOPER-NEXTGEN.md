# Adore Ads Next-Gen — Developer Guide

For maintainers and contributors working on the **`:ads-core`** and
**`:ads-nextgen`** modules. App developers should start at
[INTEGRATION-NEXTGEN.md](INTEGRATION-NEXTGEN.md).

---

## Module layout

```
adore-ads/
├── ads/             ← Legacy GMA SDK (com.google.android.gms.ads.*) + mediation
│                      Java only. Published as com.adoreapps.ai:ads:1.5.x.
│
├── ads-core/        ← SDK-agnostic shared code (config, placements, models,
│                      analytics abstraction). Java, no GMA imports anywhere.
│                      Published as com.adoreapps.ai:ads-core:1.0.x.
│
├── ads-nextgen/     ← Library on the GMA Next-Gen SDK (ads-mobile-sdk 1.6.0)
│                      (com.google.android.libraries.ads.mobile.sdk.*) with
│                      next-gen mediation adapters.
│                      Kotlin internals + Java public API.
│                      Depends on :ads-core. Published as
│                      com.adoreapps.ai:ads-nextgen:1.0.x.
│
├── auto-ads/        ← AutoAds: automatic full-screen ads on screen transitions,
│                      sharing full-screen state with :ads-nextgen through
│                      :ads-core (FullScreenAdCoordinator). Published as
│                      com.adoreapps.ai:auto-ads:1.0.x.
│
├── sampleapp/       ← Demo app for :ads.
└── sampleapp-nextgen/ ← Demo app for :ads-nextgen.
```

A consumer app pulls **either** `:ads` **or** `:ads-nextgen` — not both. They
share `:ads-core` for config / placement models so the public-facing builder
syntax is identical.

---

## What lives where

### `:ads-core` (no SDK dependency)

| File | Responsibility |
|---|---|
| `AdoreAdsConfig.java` | The builder consumers use. Adds `setApplicationId(...)` for next-gen; legacy ignores it. |
| `PlacementConfig.java` | Per-placement config: ad unit IDs, load mode, collapsible anchor, RC keys, cooldown bypass. |
| `settings/AdConstants.java` | Test ad unit IDs, default cooldowns, expiry windows. |
| `settings/{LoadMode,BannerSize,CollapsibleAnchor,AdStatus}.java` | SDK-neutral enums. |
| `event/AdType.java` | Format enum (BANNER, INTERSTITIAL, NATIVE, REWARDED, APP_OPEN). |
| `event/AdImpressionEvent.java` | SDK-neutral revenue/impression value type. |
| `event/AdAnalytics.java` | Pluggable `Sink` interface — apps install their own to forward to Firebase / Adjust / etc. |
| `model/{PurchaseModel,RemoteAdUnit}.java` | Domain models. |
| `interfaces/AdFinished.java` | Simple `onAdFinished/onAdFailed` callback for fire-and-forget calls. |

**Rule**: nothing in `:ads-core` may import a GMA package. The analytics
abstraction (`AdImpressionEvent`) is what bridges that gap — each concrete
module converts its SDK-specific impression payload into the neutral type
before forwarding.

### `:ads-nextgen`

| Path | Responsibility |
|---|---|
| `AdoreAds.kt` | Singleton facade. `init(Application, AdoreAdsConfig)` → spins up MobileAds + manager population. Exposes `interstitialAds() / bannerAds() / nativeAds() / rewardAds() / appOpenAds() / mediation()`. |
| `AdCallback.java` | Java callback class with empty defaults. |
| `core/MobileAdsInitializer.kt` | Kotlin singleton. Runs `MobileAds.initialize(...)` on `Dispatchers.IO`. Idempotent. Queues ad loads until the SDK is ready and drains them via a single-shot main-thread flush — with a 5s core-ready fallback so a slow/broken mediation adapter can't block the queue (see *Why the bounded core-ready flush?*). |
| `core/MediationInitializer.kt` | Vungle/MBridge/Unity/InMobi/ironSource consent + Meta init. |
| `manager/InterstitialAdManager.kt` | Load-and-show with waterfall, per-placement cooldown bypass, post-show cooldown stamp persisted in SharedPreferences, and an optional pre-show hold (`interstitialPreShowDelayMs`) that fires `onAdLoaded` the moment an ad is in hand and holds it briefly before `show()`. |
| `manager/BannerAdManager.kt` | `loadAndShowBannerAd`, lifecycle bind for AdView destroy, default + per-placement size. |
| `manager/NativeAdManager.kt` | `load` / `loadAndShow` / `showCarousel`. Defers asset binding to a `NativeAdBinder` provided by the app. |
| `manager/NativeAdCarouselAdapter.kt` | RecyclerView adapter backing native-ad carousel modes. |
| `manager/RewardAdManager.kt` | Waterfall load + show with `OnUserEarnedRewardListener`. |
| `manager/AdPreloadManager.kt` | Preload pool — caches loaded interstitial/reward/native ad references with a TTL under AdMob's ~60 min expiry, so a show can serve from hand instead of a fresh round-trip. |
| `manager/DefaultAdPool.kt` | Default-pool fallback ported from the legacy module — a shared pool an ad load falls back to when a placement has no fill. |
| `core/AppOpenAdManager.kt` | `Application.ActivityLifecycleCallbacks` + `ProcessLifecycleOwner` integration. Tracks the current activity, shows on `onStart`. |
| `wrapper/Ap*.kt` | Thin wrappers around next-gen `InterstitialAd`, `AdView`, `NativeAd`, `RewardItem`, `AppOpenAd`, `LoadAdError`/`FullScreenContentError`. Keeps the consumer surface free of next-gen package imports. |

---

## Architecture decisions

### Why three modules instead of one?

So an app can pick exactly one of `:ads` or `:ads-nextgen` without dragging
in the other's dependencies (the legacy module pulls dozens of mediation
SDKs; the next-gen module pulls the new `ads-mobile-sdk`). `:ads-core` holds
what's truly SDK-agnostic so we don't duplicate config / placement code.

### Why does `:ads-nextgen` keep the same package path as `:ads`?

`com.adoreapps.ai.ads.AdoreAds` is the FQN of the facade in both modules.
Consumers swap one gradle dep for the other and most call sites compile
unchanged. The only required code change is import statements for the
`Ap*` wrapper types (`...wrapper.*` → `...nextgen.wrapper.*`).

### Why Kotlin internals + Java API?

The next-gen SDK is Kotlin-first — `MobileAds.initialize` documents that
it must run on a background thread, sample code uses coroutines. Kotlin
internally is the right call. But the consumer surface stays Java-friendly
(`@JvmStatic`, `@JvmOverloads`, `object` singletons that Java can call as
`InterstitialAdManager.INSTANCE.method(...)` or via the facade) so app code
in either Java or Kotlin reads the same.

### Why is `play-services-ads-api` excluded from `:ads-nextgen`?

`ads-mobile-sdk:1.0.1` bundles the legacy `com.google.android.gms.ads.*`
mediation contract classes inside its own AAR. The standalone
`play-services-ads-api` artifact (pulled transitively by mediation adapters
and by `play-services-ads`) contains the *same* class names. Both on the
classpath at app-dex time = "Duplicate class" error. The exclude rule in
[ads-nextgen/build.gradle](../ads-nextgen/build.gradle) leaves
`ads-mobile-sdk`'s bundled copies as the single source of truth.

### Why does `MobileAdsInitializer` use coroutines?

The next-gen `MobileAds.initialize(...)` is documented as needing to run
off the main thread. We use a `SupervisorJob + Dispatchers.IO` scope so a
crash in the SDK init doesn't take down anything else.

### Why the bounded core-ready flush?

`MobileAds.initialize`'s completion callback fires only once **every**
mediation adapter has resolved. A broken or unconfigured adapter (observed:
Liftoff/Vungle bundled with no server-side App ID) times out at its own 30s
ceiling, holding the aggregate callback — and therefore every queued ad load —
hostage for the full ~31s. That produced a cold-start ad blackout where nothing,
splash native included, could load.

Ad loads only need the **core** SDK, which reports `READY` in ~1s. So
`MobileAdsInitializer` posts a `INIT_FLUSH_TIMEOUT_MS` (5s) fallback: if the
completion callback hasn't fired by then, it flushes the pending queue anyway and
lets ads load; lagging adapters simply sit out the early auctions and join later
ones when they report in. `markReadyAndFlush()` is single-shot (an `AtomicBoolean`
guard) and always drains on the main thread — whichever trigger fires first (the
5s fallback or the real completion callback) wins, the other is a no-op. Every
queued action is exception-guarded, so an over-eager flush can never crash; worst
case a single early load no-fills and is retried on the next request.

---

### Why one shared full-screen ad record? (ads-core 1.0.24+)

The library's own interstitial / app-open / rewarded ads and AutoAds run independently. Before 1.0.70 they could stack: AutoAds treated the library's ad screen as a screen transition and showed its own ad on top. `FullScreenAdCoordinator` (in `:ads-core`, so both sides see it without depending on each other) holds:
- the one record of which system's full-screen ad is on screen;
- a short quiet period after it closes (3 s by default).

Each full-screen show marks itself *before* calling `show()`, because some mediation networks report "shown" late. A record older than 2 minutes is treated as stuck and ignored.

### Why `ad_clicked` and not `ad_click`?

`ad_click` is a name Firebase reserves for its own automatic event, so `logEvent("ad_click")` from app code is silently dropped. Before 1.0.73 GA4 recorded no ad clicks at all. Firebase now gets `ad_clicked`. The `AdAnalytics` sink and the placement listener (host-app backends) keep `ad_click`, because they aren't Firebase. Check new event names against Firebase's reserved list before adding them.

## How the facade routes

```
App code:
    AdoreAds.getInstance().interstitialAds().loadAndShowByPlacement(...)

AdoreAds.kt #interstitialAds()  → InterstitialAdManager (object singleton)

InterstitialAdManager.loadAndShowByPlacement()
  ├─ resolves PlacementConfig from internal map (populated by populateFromConfig)
  ├─ checks SharedPreferences cooldown unless placement bypasses
  ├─ swaps in test ad ID if useTestAdIds && debug build
  ├─ calls loadWaterfall(...) which invokes:
  │    InterstitialAd.load(AdRequest, AdLoadCallback) on each ID in turn
  ├─ on load: posts to main, sets adEventCallback, calls show(activity)
  └─ on dismiss: stamps cooldown, fires AdFinished + AdCallback
```

All managers follow this shape. The differences:

- **Banner** holds the `AdView` per `FrameLayout` so `bindLifecycle` /
  `destroyAll` can clean up.
- **Native** loads via `NativeAdLoader.load(NativeAdRequest, NativeAdLoaderCallback)`
  and defers asset binding to the registered `NativeAdBinder`.
- **App Open** caches the loaded ad and re-uses it for up to 4 hours; auto-shows
  on `ProcessLifecycleOwner` `onStart` if `resumeEnabled` is true.

---

## Adding a new ad format (next-gen)

1. **Wrapper** in `wrapper/`:
   ```kotlin
   class ApFooAd internal constructor(internal val delegate: FooAd)
   ```
2. **Manager** in `manager/` — `object FooAdManager` with at least:
   - `populateFromConfig(AdoreAdsConfig)` — read placements, store internally
   - `addPlacement / removePlacement / hasPlacement`
   - `loadAndShowByPlacement(activity, key, AdFinished)` (or analogous)
   - waterfall logic + analytics calls into `AdAnalytics.sink()`
3. **AdCallback** — add overload methods if you need new callback types.
4. **Wire into `AdoreAds.kt`** — expose via a new accessor (`fooAds()`),
   call `populateFromConfig(config)` from `init`.
5. Build + test against the AdMob test ad unit ID.

If your format needs a Bundle of options at request time (e.g. native
options), follow the `BannerAdRequest.Builder(adUnitId, adSize)` pattern —
the next-gen request builders are format-specific.

---

## Adding a new mediation network's consent

In [`MediationInitializer.kt`](../ads-nextgen/src/main/java/com/adoreapps/ai/ads/core/MediationInitializer.kt),
the `applyConsent(...)` function dispatches to a per-network block wrapped
in `runCatching` so a single network's failure doesn't break the others:

```kotlin
runCatching {
    NewNetworkSDK.setGDPRConsent(hasConsent)
    NewNetworkSDK.setCCPA(if (hasConsent) "false" else "true")
}.onFailure { Log.w(TAG, "NewNetwork consent failed: ${it.message}") }
```

If the network needs an explicit `init(...)` call, add it to `initializeAll`
inside a `Handler.postDelayed` (Meta is the canonical example — class
loading during cold start is sensitive).

Mirror the change in
[`AdsMobileAdsManager.java`](../ads/src/main/java/com/adoreapps/ai/ads/core/AdsMobileAdsManager.java)'s
`initRemainingNetworksAsync` and `updateConsentNetworks` so both libraries
handle the same set of networks.

---

## Build and publish

### Local build

```bash
./gradlew :ads-core:assembleRelease
./gradlew :ads-nextgen:assembleRelease
./gradlew :sampleapp-nextgen:assembleDebug
```

Release builds for `:ads-core` and `:ads-nextgen` produce `.aar`s in
`<module>/build/outputs/aar/`.

### Publish

The modules publish to GitHub Packages
(`maven.pkg.github.com/almarajkumar/adore-ads`). Set `GITHUB_USERNAME` /
`GITHUB_TOKEN` in your env or `gpr.user` / `gpr.key` in
`~/.gradle/gradle.properties`, then:

```bash
./gradlew :ads-core:publish
./gradlew :ads-nextgen:publish
./gradlew :auto-ads:publish
```

Release checklist:
1. Bump the `version` in each changed module's `build.gradle` `afterEvaluate { ... }` block. Bump `ads-core` whenever `ads-nextgen` or `auto-ads` needs its change: the POM pins it.
2. Add an entry to [CHANGELOG.md](../CHANGELOG.md).
3. Update [INTEGRATION-NEXTGEN.md](INTEGRATION-NEXTGEN.md) when app-facing behaviour, config keys or events change.
4. Publish, then **push the commits to `origin`**. Published packages built from unpushed commits can't be rebuilt by anyone else.

All modules follow semver: bump major when the public facade or wrapper types change in a non-additive way.

---

## Known gaps (next iterations)

| Gap | Where |
|---|---|
| Native ad **auto-refresh** | `NativeAdManager.setAutoRefreshEnabled(true)` stores the flag and logs a warning; no scheduling yet. Port the legacy module's `Handler.postDelayed` reload loop. |
| Banner **collapsible anchor** | The next-gen `setGoogleExtrasBundle({"collapsible": ...})` extras *are* applied per Google's documented API, but `ads-mobile-sdk:1.0.1`'s serving stack returns a flat banner regardless — verified against the legacy `:ads` module on the same device / ad unit, where collapsible MREC creatives return reliably. There's no client-side workaround that doesn't re-introduce duplicate-class conflicts (the legacy `AdView` / `AdRequest` / `AdMobAdapter` we'd need live in `play-services-ads-api`, which we exclude because **72** classes overlap with `ads-mobile-sdk`'s bundled copies — `AdSize`, `MobileAds`, `RequestConfiguration`, etc.). Apps that need collapsible behaviour today should keep those placements on the legacy `:ads` module. |
| Banner **pause / resume** | `pauseAll`/`resumeAll` are no-ops for normal banners — the next-gen `AdView` doesn't expose pause/resume. `destroyAll` works. Smart-refresh banners (`smart_refresh: true`) *are* paused / resumed by `bindLifecycle`. |
| **Smart-refresh** banners | Use the placement's first ad unit only (no waterfall) and don't apply `collapsible_anchor`. Their buffer preloads ads that can expire unshown (reported as *wasted*), so the show rate is lower than the `AdView` path. |
| **Test device IDs** for production ad units | `setUseTestAdIds(true)` swaps to AdMob's static test units (works without device registration). The legacy `RequestConfiguration.setTestDeviceIds(...)` flow isn't ported — apps that want to test their *own* ad units with a "Test Ad" badge need to add this. |
| Reward **convenience methods** | The legacy module has app-specific helpers like `loadAndShowWatermarkRewardAd`. These weren't ported — apps drive their own logic. |
| **Phase 2: refactor `:ads` to consume `:ads-core`** | The legacy module currently has its own copies of `AdoreAdsConfig` / `PlacementConfig` / etc. Once `:ads-core` is stable, refactor `:ads` to depend on it and delete the duplicates. Risky vs. the published `1.5.x` — needs its own release. |

---

## Testing

There are no unit tests yet. Manual verification today is:

1. `./gradlew :sampleapp-nextgen:installDebug`
2. Launch — confirm test interstitial / banner / native / reward / app-open
   render with the "Test Ad" overlay.
3. Watch logcat for `AdoreAds-NG-*` tags + `AdAnalytics` events.

When wiring real production ad unit IDs, also verify with `adb shell setprop
debug.ads.disable_mediation_consent 0` and a clean `pm clear` so AdMob's
local frequency caps don't mask "no fill" issues.

---

## Quick reference: external SDK paths

These are stable across `1.0.x` of `ads-mobile-sdk`:

- `com.google.android.libraries.ads.mobile.sdk.MobileAds`
- `com.google.android.libraries.ads.mobile.sdk.initialization.InitializationConfig`
- `com.google.android.libraries.ads.mobile.sdk.common.{AdRequest, AdLoadCallback, AdEventCallback, LoadAdError, FullScreenContentError, AdValue, Image}`
- `com.google.android.libraries.ads.mobile.sdk.banner.{AdView, AdSize, BannerAd, BannerAdRequest, BannerAdEventCallback, BannerAdRefreshCallback}`
- `com.google.android.libraries.ads.mobile.sdk.interstitial.{InterstitialAd, InterstitialAdEventCallback}`
- `com.google.android.libraries.ads.mobile.sdk.nativead.{NativeAdLoader, NativeAd, NativeAdRequest, NativeAdLoaderCallback, NativeAdEventCallback, MediaContent}`
- `com.google.android.libraries.ads.mobile.sdk.rewarded.{RewardedAd, RewardedAdEventCallback, OnUserEarnedRewardListener, RewardItem}`
- `com.google.android.libraries.ads.mobile.sdk.appopen.{AppOpenAd, AppOpenAdEventCallback}`

Note: `AdSize` lives in the **`banner`** package, not `common` (despite some
doc snippets suggesting otherwise). Always inspect the AAR with `javap` if a
class doesn't resolve.
