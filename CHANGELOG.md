# Changelog

All modules publish to GitHub Packages as `com.adoreapps.ai:<module>:<version>`. Current versions:

| Module | Version | What it is |
|---|---|---|
| `ads-nextgen` | **1.0.75** | AdMob Next-Gen SDK library (Kotlin internals, Java API) |
| `ads-core` | **1.0.25** | SDK-neutral config, placements, analytics and full-screen ad state (pulled in by `ads-nextgen`) |
| `auto-ads` | **1.0.24** | Automatic full-screen ads on screen transitions (`AutoAds`) |
| `rating` | **1.0.3** | Rating prompt (Play in-app review or star dialog) and in-app feedback screen with photos |
| `ads` | **1.5.48** | Legacy GMA SDK library |

Apps currently on these: PicsBuddy uses `ads-nextgen:1.0.74`; FunSwap and Taswee use `ads-nextgen:1.0.73`. All use `auto-ads:1.0.23`.

---

## ads-nextgen 1.0.75 — 2026-12-06

House-ad (default pool) reporting, so per-placement revenue matches AdMob.

- **Carousel default-first native:** it now reports its impression, click and revenue. Before, it reported only "shown". On PicsBuddy (gallery and face swap carousels), about 18k AdMob impressions on the default native unit in five days never reached the app's listener.
- **Waterfall-exhausted native fallback:** the placement now gets its own pool ad (consumed), instead of one ad shared by every slot that fell back for up to 55 minutes.
- **Pool loads are logged** as placement `default_pool` (`ad_request`, `ad_load_success`, `ad_load_failed`) with the default unit, for native, interstitial and rewarded pools.
- **Interstitial pool fallback:** it reports the default interstitial unit instead of `""`.

## ads-nextgen 1.0.74 — 2026-12-04

- Ad revenue reaches Firebase exactly once per impression, through the automatic `ad_impression` the GMA SDK logs via the AdMob ↔ Firebase link.
- 1.0.67–1.0.73 also logged a manual `ad_impression` with value on every paid event, which doubled GA4 ad revenue and the Google Ads conversion value. That event is removed.
- The SDK's own impression goes to Firebase as `ad_impression_placement`; the placement listener still gets `ad_impression`.
- `ad_paid`, `paid_ad_impression` and `paid_ad_impression_value` carry no value or currency in Firebase.

## rating 1.0.3 — 2026-12-04

- Remote Config `default_stars` (0-5): the stars already selected when the stars dialog opens. Overrides the app's `setDefaultStars`; absent = the app's value; 0 = none.

## rating 1.0.2 — 2026-12-03

- `RatingConfig.Builder.setCloseOnlyWithButton(boolean)`: the stars dialog closes only with its own button (no tap outside, no Back).
- Events: `rating_prompt_skipped` (trigger, reason) when the rules say no; `rating_star_selected` adds trigger; `rating_submit` adds action and touched; the stars `rating_dismiss` adds trigger, how and touched.
- `RatingConfig.Builder.setDefaultStars(int)`: stars mode opens with these stars already selected (no `rating_star_selected` event for the preset). Default 0, unchanged.

## rating 1.0.1 — 2026-12-03

- `RatingConfig.Builder.setStarsBinder(StarsBinder)`: stars mode calls the app on open and on every star tap, after the module has updated the stars and subtitle, so an app that replaces `adore_rating_dialog_stars` can change more per star (emoji, title, message, button text). Nothing changes without a binder. PicsBuddy uses it for its Apero-style dialog.

## rating 1.0.0 — 2026-12-03

- **New module.** Rating prompt for the apps, in the shape of the Apero rate module Sosiee uses, but it decides *when* itself: successes, sessions, hours since install, cooldown, a lifetime cap, once per session, and never again after the user rated or sent feedback. All of it is set by one Remote Config JSON and off by default.
- Mode `card` shows Google Play's review card with no question first (Google's rules); mode `stars` shows a star dialog, sends happy users to the Play Store page (or the card, after the dialog has closed) and the others to the feedback screen.
- Feedback screen: option chips, message, optional email, up to 3 photos (shrunk to 1600 px JPEG, EXIF removed). Sent through the app's `FeedbackSender`; on failure it offers any mail app with the photos attached.
- No ads or Firebase dependency: the app supplies its ad / paywall check (`ShowGate`), analytics sink and sender. English plus 20 languages. Guide: `docs/INTEGRATION-RATING.md`; demo: `sampleapp-rating`.

## auto-ads 1.0.24 — 2026-11-27

- **Manual screen tracking for non-Activity apps.** React Native, Flutter, WebView shells and other custom navigation have one Activity, so AutoAds never saw a screen transition. Two public calls, safe from any thread:
  - `useManualScreenTracking(activity)`: stops counting that Activity's own lifecycle, and the Fragments inside it, as transitions.
  - `onScreenChanged(screenName)`: reports a navigation, e.g. `"/game/pinball"`. It goes through the same pipeline as an Activity change, so rules, the daily `ads_shown` cap, the `AdGate`, the quiet period and the shared full-screen state all apply.
- These wrap the existing internal Compose hooks (`markComposeActivity`, `registerScreenTransition`), which stay internal. Nothing changes for Activity / Fragment / Compose apps.

## ads-nextgen 1.0.73 — 2026-11-23

- **Ad clicks reach GA4.** `ad_click` is a reserved Firebase event name, so the manual `logEvent("ad_click")` was silently dropped and GA4 had no ad clicks. Firebase now gets **`ad_clicked`**. The placement listener used by host backends still receives `ad_click`.
- **Per-placement view and click events.** A placement's `view_event` / `click_event` from `ads_placements.json` (e.g. `home_ad_banner_view` / `home_ad_banner_click`) is logged on its impression / click for banner, native, interstitial and rewarded placements. Before, only picture-in-picture ads logged them.

## ads-nextgen 1.0.72 / ads-core 1.0.25 — 2026-11-23

- **Faster Remote Config parse at startup.** `RemoteAdUnit.fromJson` uses one shared Gson and list type. `applyRemoteConfig` used to build a new Gson + `TypeToken` per placement on the main thread, which caused ANRs (`GsonTypes.resolveTypeVariable`) on slow phones.
- **One-ad carousels on low-memory phones.** When the app's heap limit is 256 MB or less (even with `largeHeap`), carousels hold and load one ad instead of 2–3 in parallel. Ad-SDK out-of-memory crashes cluster on those phones.

## ads-nextgen 1.0.71 — 2026-11-23

- **Analytics for smart-refresh banners.** `BannerRefreshView` (used for `smart_refresh` banners since 1.0.69) reported nothing: no request, impression, click or revenue, so those banners were missing from placement telemetry and Firebase ad revenue. It now has a `Listener` (request, load success / failure, impression, click, paid, and buffered ads destroyed unshown as *wasted*), which `BannerAdManager` wires to `AdAnalytics.sink()` and `FirebaseAnalyticsEvents` with the placement key. These are the same events as the normal `AdView` banner path.

## ads-nextgen 1.0.70 / ads-core 1.0.24 / auto-ads 1.0.23 — 2026-11-18

Shared full-screen ad state, so the library's own full-screen ads and AutoAds never stack.

- **ads-core 1.0.24:** `FullScreenAdCoordinator` holds one record of the full-screen ad on screen across adore-ads and AutoAds, plus a short **quiet period** after an ad closes (default 3 s; `setQuietPeriodMs(0)` turns it off). A record stuck for 2 minutes is ignored.
- **ads-nextgen 1.0.70:**
  - Interstitial, app-open and rewarded ads record themselves, marked *before* `show()`, so a network's late "shown" callback can't fool AutoAds.
  - Interstitial and app-open ads skip while another system's ad is on screen.
  - Carousel placements shown with `showWithAutoRefresh(..., NativeShowCallback)` report the real outcome: `onAdShown` or `onAdNotAvailable`.
- **auto-ads 1.0.23:**
  - Records its own ads in the coordinator, and never shows over another system's ad.
  - Ignores another system's ad screen as a screen transition.
  - Treats the first transition after any ad closes as the return from it: no ad, and not counted.
  - App-open skips the quiet period.

## ads-nextgen 1.0.69 — 2026-11-11

- **Smart-refresh banners.** `BannerAdManager.loadAndShowBannerAd` sends placements with `"smart_refresh": true` to the buffered `BannerRefreshView` instead of the auto-refreshing `AdView`:
  - The view preloads a buffer of one-shot `BannerAd.load` ads and swaps them into one `AdView` with `registerBannerAd` + `recordManualImpression`.
  - It schedules the next rotation per served ad source (`ResponseInfo.loadedAdSourceResponseInfo.id`), using the app's `BannerRefreshConfiguration` (see the integration guide).
  - `bindLifecycle` pauses, resumes and destroys it; `destroyAll` cleans it up.
  - An `onFirstDisplay` hook lets the show callback hide the shimmer on the first rendered ad.
- **Known limits of the smart-refresh path:** it uses the first ad unit only (no waterfall) and doesn't apply `collapsible_anchor`.

## ads-nextgen 1.0.68 / auto-ads 1.0.22 — 2026-11-11

- **GMA Next-Gen SDK `ads-mobile-sdk` 1.4.0 → 1.6.0** across `ads-nextgen` and `auto-ads`. Mediation adapters upgraded (no new networks):

| Adapter | From | To |
|---|---|---|
| applovin | 13.6.4.0 | 13.7.0.0 |
| inmobi | 11.4.0.0 | 11.5.0.1 |
| ironsource | 9.5.0.0 | 9.7.0.0 |
| vungle | 7.7.7.0 | 7.7.9.0 |
| facebook | 6.22.0.0 | 6.22.0.1 |
| mintegral | 17.1.71.0 | 17.2.21.0 |
| pangle | 8.2.0.4.0 | 8.4.0.5.0 |
| unity-ads | 4.19.0 | 4.21.0 |
| unity | 4.19.0.1 | 4.21.0.0 |

## ads-nextgen 1.0.67 / ads 1.5.48 — 2026-11-10

- **Remote Config fetch timeout of 8 s** (`RemoteConfigManager`), so a slow network can't delay the first ad or Remote Config read.
- **GA4 `ad_impression` with value.** `FirebaseAnalyticsEvents.logPaidAdImpressionValue` also emits the GA4-standard `ad_impression` event, alongside the custom `paid_ad_impression`. It carries value, currency, `ad_platform`, `ad_source`, `ad_format` and `ad_unit_name`. This is the event Google Ads reads for ad revenue. It covers every manager routed through the paid-event sink: mediation, carousel and PiP.

## auto-ads 1.0.21 — 2026-11-10

- **The `ads_shown` cap is per day and survives restarts.** `AdStateManager.adsShown` was in memory, so it reset on every process death, and `ads_shown max:N` was effectively unlimited. A date-stamped `DailyAdsShownStore` (SharedPreferences) now loads on init, saves on each show and resets when the day rolls over, so the cap means "N per day".
