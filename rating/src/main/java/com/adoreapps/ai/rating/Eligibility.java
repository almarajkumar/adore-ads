package com.adoreapps.ai.rating;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** Pure check of the rules against the saved state: may the prompt show now? */
final class Eligibility {
    static final long HOUR_MS = 3_600_000L;
    static final long DAY_MS = 24 * HOUR_MS;

    private Eligibility() {}

    /** {@code null} when the prompt may show; otherwise the reason it may not. */
    @Nullable
    static String blockReason(@NonNull RatingRules rules, @NonNull RatingState.Snapshot s,
                              long nowMs, @Nullable String trigger, boolean shownThisSession) {
        if (!rules.enabled) return "disabled";
        if (!rules.allowsTrigger(trigger)) return "trigger_not_allowed";
        if (s.rated) return "already_rated";
        if (rules.stopAfterFeedback && s.feedbackSent) return "feedback_sent";
        if (shownThisSession) return "shown_this_session";
        if (s.prompts >= rules.maxPrompts) return "max_prompts";
        if (s.lastPromptMs > 0 && nowMs - s.lastPromptMs < rules.cooldownDays * DAY_MS) return "cooldown";
        if (s.successes < rules.minSuccesses) return "min_successes";
        if (s.sessions < rules.minSessions) return "min_sessions";
        if (s.firstSeenMs <= 0 || nowMs - s.firstSeenMs < rules.minHoursSinceInstall * HOUR_MS) return "min_hours_since_install";
        return null;
    }
}
