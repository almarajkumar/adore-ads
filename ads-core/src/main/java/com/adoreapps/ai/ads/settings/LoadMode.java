package com.adoreapps.ai.ads.settings;

/**
 * Ad loading strategy for a placement.
 *
 * <ul>
 *   <li>{@link #WATERFALL} — iterate through ad unit IDs in order (high floor → low floor → ...).
 *       If one fails, try the next.</li>
 *   <li>{@link #SINGLE} — try only the first ad unit ID. If it fails, fail immediately.</li>
 * </ul>
 */
public enum LoadMode {
    WATERFALL,
    SINGLE
}
