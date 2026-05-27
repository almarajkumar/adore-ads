package com.adoreapps.ai.ads.settings;

/**
 * Anchor position for AdMob collapsible banner ads.
 *
 * <ul>
 *     <li>{@link #NONE} — standard banner (no collapsible behaviour)</li>
 *     <li>{@link #TOP} — anchored at top; expanded area grows downward</li>
 *     <li>{@link #BOTTOM} — anchored at bottom; expanded area grows upward (typical)</li>
 * </ul>
 */
public enum CollapsibleAnchor {
    NONE(null),
    TOP("top"),
    BOTTOM("bottom");

    private final String value;

    CollapsibleAnchor(String value) {
        this.value = value;
    }

    /** Returns the AdMob extras value or null if not collapsible. */
    public String value() {
        return value;
    }

    public boolean isCollapsible() {
        return value != null;
    }
}
