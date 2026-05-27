# funswap → ads-nextgen: native ad migration

After swapping the dependency to `com.adoreapps.ai:ads-nextgen`, **everything compiles
and runs unchanged except native ads.** The Next-Gen GMA SDK removed
`NativeAdView` / `MediaView`, so the native rendering path needs the edits below.
Nothing else in funswap changes.

Scope (measured): **20 layout files + 5 source files.**

---

## Step 1 — Register the binder once (replaces NativeAdView auto-binding)

Add `FunswapNativeAdBinder.java` (in this folder) to your app, then register it
once at startup (e.g. in `Application.onCreate()` or right after `AdoreAds.init(...)`):

```java
NativeAdManager.getInstance().setBinder(new FunswapNativeAdBinder());
```

The binder binds the exact asset IDs your layouts already use
(`ad_headline`, `ad_body`, `ad_call_to_action`, `ad_app_icon`, `ad_advertiser`,
`ad_media`, `ad_price`, `ad_store`, `ad_stars`), wires the CTA click via
`nativeAd.performClick(...)`, and calls `nativeAd.recordImpression(...)` once laid out.

---

## Step 2 — Convert the 20 native layouts (bulk, mechanical)

The Next-Gen SDK has no `NativeAdView` / `MediaView`. Swap the root wrapper for a
`FrameLayout` and the media view for an `ImageView` — IDs and all other views stay.
Run from the funswap repo root:

```bash
find app/src/main/res/layout -name '*.xml' -print0 | xargs -0 perl -0pi -e '
  s/com\.google\.android\.gms\.ads\.nativead\.NativeAdView/FrameLayout/g;
  s/com\.google\.android\.gms\.ads\.nativead\.MediaView/ImageView/g;
'
```

This rewrites both the opening and closing tags (the FQN is identical in both).
The `ad_view` id stays on the new `FrameLayout`; `ad_media` stays on the new `ImageView`.

> Optional: add `android:scaleType="centerCrop"` to the `ad_media` `ImageView` for nicer media scaling. The binder sets the drawable regardless.

**Before**
```xml
<com.google.android.gms.ads.nativead.NativeAdView android:id="@+id/ad_view" ...>
    ...
    <com.google.android.gms.ads.nativead.MediaView android:id="@+id/ad_media" .../>
    ...
</com.google.android.gms.ads.nativead.NativeAdView>
```
**After**
```xml
<FrameLayout android:id="@+id/ad_view" ...>
    ...
    <ImageView android:id="@+id/ad_media" .../>
    ...
</FrameLayout>
```

Affected layouts (all handled by the command above):
`layout_apero_native_small/medium/medium_home/medium_in_app/ad_large/compact_home/uninstall/grid/list/gallery`,
`layout_ob_native_medium`, `layout_apero_onboarding_native_fullscreen`,
`layout_native_full_screen`, `layout_native_full_screen_activity`,
`native_ad_grid_layout`, `native_ad_layout`, `native_ad_without_media`,
`ad_unified_mediation`, `ad_unified_medium`, `ad_attribution_layout`.

---

## Step 3 — Fix the 5 source files

### 3a. Swap the `NativeAd` import (3 files)
`SplashScreenActivity.java`, `FullScreenNativeAdActivity.java`, `ToonifyRecyclerViewAdapter.java`
build/hold `AdsResponse<NativeAd>`. Change the import:

```diff
- import com.google.android.gms.ads.nativead.NativeAd;
+ import com.google.android.libraries.ads.mobile.sdk.nativead.NativeAd;
```
No other change — `AdsResponse<NativeAd>`, `ApAdNative.getNativeAd()`,
`AdsMobileAdsManager.loadAlternateNative(...)` and `showNative(...)` keep the
same shape (now next-gen-typed).

### 3b. Replace manual NativeAdView binding (2 files)
`SlidePagerAdapter.java` and `StoreListAdapter.java` currently call
`setNativeAd(...)` / `setMediaView(...)` / `setIconView(...)` on a `NativeAdView`.
Those APIs no longer exist. Two options:

- **Preferred:** delete the manual binding block and render via the library —
  `NativeAdManager.getInstance().loadAndShow(activity, container, shimmer, R.layout.<your_native_layout>, placementKey)`.
  The registered `FunswapNativeAdBinder` does the asset binding.
- **Or** keep your own inflate + call the binder directly:
  `new FunswapNativeAdBinder().bind(nativeAd, inflatedView)`.

Remove the now-unused `import ...NativeAdView;` / `import ...MediaView;` from these two files.

---

## What does NOT change
Interstitial, banner, app-open, reward, billing, consent, analytics, remote config,
default-ad pool, preload, carousel — **zero changes**. Same packages, same
`getInstance()`, same method signatures, same placement-key constants
(`NativeAdManager.NATIVE_FACE_SWAP`, `BannerAdManager.BANNER_EDIT`, …).

## Net effort
~20 layouts (one command) + 5 files (3 one-line import swaps, 2 small rewrites) +
1 binder class + 1 registration line.
