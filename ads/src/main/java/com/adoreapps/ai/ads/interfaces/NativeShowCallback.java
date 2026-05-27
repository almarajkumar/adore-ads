package com.adoreapps.ai.ads.interfaces;

/**
 * Outcome callback for {@link com.adoreapps.ai.ads.manager.NativeAdManager#showWithAutoRefresh}.
 *
 * <p>The library always tries the placement's own ad-unit floors first, falls
 * back to the global default pool ({@code DefaultAdPool}) if all placement
 * floors fail, and only after both fail does it hide the ad container.
 *
 * <p>Implementations can wire this up to surface "no ad available" UX —
 * e.g. swap to a default content slide on an onboarding screen so users don't
 * see a stuck shimmer when the placement (and fallback) don't fill.
 *
 * <p>Callbacks fire on the main thread, AFTER the corresponding cache / load /
 * fallback decision is made.
 *
 * @since 1.5.37
 */
public interface NativeShowCallback {

    /**
     * An ad has been rendered into the placeholder. This fires for:
     * <ul>
     *   <li>A cache hit on the placement's preloaded ad</li>
     *   <li>A successful fresh load of one of the placement's floors</li>
     *   <li>A successful fallback from the default ad pool</li>
     * </ul>
     */
    void onAdShown();

    /**
     * Neither the placement's floors nor the default pool produced an ad.
     * The library has hidden the ad container at this point — the host is
     * free to display alternative content in its place.
     */
    void onAdNotAvailable();
}
