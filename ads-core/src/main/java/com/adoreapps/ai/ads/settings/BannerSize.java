package com.adoreapps.ai.ads.settings;

/**
 * Banner ad sizes supported by the Adore Ads library.
 *
 * <p>SDK-agnostic enum — each consuming module ({@code :ads},
 * {@code :ads-nextgen}) maps these to its own SDK's {@code AdSize} type.
 */
public enum BannerSize {

    /** Standard 320x50 banner. */
    BANNER,

    /** Large 320x100 banner. */
    LARGE_BANNER,

    /** Medium rectangle 300x250 (MREC). */
    MEDIUM_RECTANGLE,

    /** Full-size banner 468x60 (tablet). */
    FULL_BANNER,

    /** Leaderboard 728x90 (tablet). */
    LEADERBOARD,

    /** Anchored adaptive banner — width matches screen, height determined by SDK. */
    ADAPTIVE,

    /** Large anchored adaptive banner. Default for the library. */
    ADAPTIVE_LARGE,

    /** Inline adaptive banner — flexible height based on width, good for feeds. */
    INLINE_ADAPTIVE;

    /**
     * Parse a remote config string to BannerSize. Returns ADAPTIVE_LARGE if invalid.
     */
    public static BannerSize fromString(String value) {
        if (value == null || value.isEmpty()) return ADAPTIVE_LARGE;
        try {
            return valueOf(value.toUpperCase());
        } catch (IllegalArgumentException e) {
            return ADAPTIVE_LARGE;
        }
    }
}
