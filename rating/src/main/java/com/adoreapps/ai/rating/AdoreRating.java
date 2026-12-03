package com.adoreapps.ai.rating;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;

import java.lang.ref.WeakReference;

/**
 * Rating prompt for the Adore apps.
 *
 * <ol>
 *   <li>{@link #init} in {@code Application.onCreate}.</li>
 *   <li>{@link #setConfigJson} with the Remote Config value (e.g. {@code rate_prompt_config})
 *       whenever Remote Config is ready. Until then the prompt is off.</li>
 *   <li>{@link #recordSuccess} after each good moment (a result saved / shared).</li>
 *   <li>{@link #maybeShow} at the places a prompt may appear. The module decides from the rules
 *       and its saved state; the app's {@link ShowGate} has the last word.</li>
 *   <li>Settings: {@link #openStorePage} for "Rate us", {@link #showFeedback} for "Send feedback".</li>
 * </ol>
 *
 * Mode "card" shows Google Play's in-app review card with no question first (Google's rules).
 * Mode "stars" shows a star dialog: happy users go to the Play Store page (or the card), the
 * others to the feedback screen.
 */
public final class AdoreRating {
    private static final String TAG = "AdoreRating";
    static final long SESSION_GAP_MS = 30 * 60 * 1000L;
    static final String DIALOG_TAG = "adore_rating_stars";

    private static volatile AdoreRating instance;

    @NonNull final Application app;
    @NonNull final RatingConfig config;
    @NonNull final RatingState state;
    @NonNull volatile RatingRules rules = RatingRules.defaults();
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean shownThisSession;
    private boolean pending;
    @Nullable private RatingListener listener;

    private AdoreRating(@NonNull Application app, @NonNull RatingConfig config) {
        this.app = app;
        this.config = config;
        this.state = new RatingState(app);
        state.ensureFirstSeen(System.currentTimeMillis());
    }

    /** Call once, in {@code Application.onCreate}. Later calls are ignored. */
    @MainThread
    public static void init(@NonNull Application app, @NonNull RatingConfig config) {
        if (instance != null) return;
        AdoreRating r = new AdoreRating(app, config);
        instance = r;
        ProcessLifecycleOwner.get().getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onStart(@NonNull LifecycleOwner owner) {
                long now = System.currentTimeMillis();
                long lastStop = r.state.lastStopMs();
                if (lastStop == 0L || now - lastStop >= SESSION_GAP_MS) {
                    r.state.addSession();
                    r.shownThisSession = false;
                }
            }

            @Override
            public void onStop(@NonNull LifecycleOwner owner) {
                r.state.setLastStopMs(System.currentTimeMillis());
            }
        });
    }

    public static boolean isInitialized() {
        return instance != null;
    }

    /** The Remote Config JSON (see {@link RatingRules}). Null / blank / broken = prompt off. */
    public static void setConfigJson(@Nullable String json) {
        AdoreRating r = instance;
        if (r == null) return;
        r.rules = RatingRules.parse(json);
    }

    /** The rules in effect (defaults before {@link #setConfigJson}). */
    @NonNull
    public static RatingRules getRules() {
        AdoreRating r = instance;
        return r == null ? RatingRules.defaults() : r.rules;
    }

    /** A good moment happened (e.g. a result saved). {@code source} is for logs only. */
    public static void recordSuccess(@Nullable String source) {
        AdoreRating r = instance;
        if (r == null) return;
        r.state.addSuccess();
    }

    /**
     * Show the prompt if the rules allow it. Returns true when a prompt was scheduled: it appears
     * after {@code show_delay_ms} if the activity is still in front and the app's
     * {@link ShowGate} agrees at that moment (otherwise {@code rating_prompt_blocked}).
     */
    @MainThread
    public static boolean maybeShow(@NonNull FragmentActivity activity, @NonNull String trigger) {
        return maybeShow(activity, trigger, null);
    }

    @MainThread
    public static boolean maybeShow(@NonNull FragmentActivity activity, @NonNull String trigger,
                                    @Nullable RatingListener listener) {
        AdoreRating r = instance;
        if (r == null || r.pending) return false;
        RatingRules rules = r.rules;
        String reason = Eligibility.blockReason(rules, r.state.snapshot(), System.currentTimeMillis(),
                trigger, r.shownThisSession);
        if (reason != null) {
            Log.d(TAG, "not shown (" + trigger + "): " + reason);
            Bundle p = new Bundle();
            p.putString("trigger", trigger);
            p.putString("reason", reason.length() > 90 ? reason.substring(0, 90) : reason);
            r.event("rating_prompt_skipped", p);
            return false;
        }
        // The app's gate is asked right before showing, after the delay: the screen this is
        // called from often opens straight after an ad, whose quiet period ends during the wait.
        r.pending = true;
        WeakReference<FragmentActivity> ref = new WeakReference<>(activity);
        r.main.postDelayed(() -> {
            r.pending = false;
            FragmentActivity a = ref.get();
            if (!r.canPresentOn(a) || !r.config.showGate.canShow(a, trigger)) {
                if (a != null) r.event("rating_prompt_blocked", "trigger", trigger);
                return;
            }
            r.present(a, trigger, rules, listener);
        }, rules.showDelayMs);
        return true;
    }

    /** "Rate us" in Settings: the Play Store page, no rules (Google: buttons must not open the card). */
    public static void openStorePage(@NonNull Activity activity) {
        AdoreRating r = instance;
        if (r != null) {
            r.leaveApp();
            r.event("rating_store_opened", "source", "settings");
        }
        StoreLauncher.openStorePage(activity);
    }

    /** "Send feedback" in Settings: the feedback screen with no rating (stars = 0). */
    public static void showFeedback(@NonNull Activity activity, @Nullable String trigger) {
        if (instance == null) return;
        FeedbackActivity.start(activity, 0, trigger == null ? "settings" : trigger);
    }

    /** Debug / QA: forget everything (counts, prompts, rated). */
    public static void resetState() {
        AdoreRating r = instance;
        if (r == null) return;
        r.state.reset();
        r.state.ensureFirstSeen(System.currentTimeMillis());
        r.shownThisSession = false;
    }

    /** Debug / QA: the saved counts as text. */
    @NonNull
    public static String describeState() {
        AdoreRating r = instance;
        return r == null ? "not initialised" : r.state.snapshot().toString() + " rules.enabled=" + r.rules.enabled
                + " mode=" + r.rules.mode;
    }

    // ---------------------------------------------------------------- internal

    @Nullable
    static AdoreRating get() {
        return instance;
    }

    private boolean canPresentOn(@Nullable FragmentActivity a) {
        return a != null && !a.isFinishing() && !a.isDestroyed()
                && a.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                && !a.getSupportFragmentManager().isStateSaved();
    }

    private void present(@NonNull FragmentActivity a, @NonNull String trigger, @NonNull RatingRules rules,
                         @Nullable RatingListener l) {
        shownThisSession = true;
        listener = l;
        state.onPromptShown(System.currentTimeMillis());
        Bundle p = new Bundle();
        p.putString("trigger", trigger);
        p.putString("mode", rules.mode);
        event("rating_prompt_shown", p);
        if (rules.isStarsMode()) {
            FragmentManager fm = a.getSupportFragmentManager();
            if (fm.findFragmentByTag(DIALOG_TAG) == null) {
                StarsDialogFragment.newInstance(trigger).show(fm, DIALOG_TAG);
            }
        } else {
            launchCard(a, trigger);
        }
    }

    void launchCard(@NonNull Activity a, @NonNull String trigger) {
        event("rating_card_requested", "trigger", trigger);
        ReviewLauncher.launch(a, config.useFakeReviewManager, (ok, error) -> {
            if (ok) {
                event("rating_card_done", "trigger", trigger);
                finish(RatingOutcome.CARD_FLOW_DONE);
            } else {
                Bundle p = new Bundle();
                p.putString("trigger", trigger);
                p.putString("error", error == null ? "unknown" : error);
                event("rating_card_error", p);
                finish(RatingOutcome.CARD_ERROR);
            }
        });
    }

    void finish(@NonNull RatingOutcome outcome) {
        RatingListener l = listener;
        listener = null;
        if (l != null) main.post(() -> l.onFinished(outcome));
    }

    void leaveApp() {
        Runnable r = config.onLeaveApp;
        if (r != null) {
            try {
                r.run();
            } catch (Exception e) {
                Log.w(TAG, "onLeaveApp failed", e);
            }
        }
    }

    void event(@NonNull String name, @NonNull String key, @Nullable String value) {
        Bundle p = new Bundle();
        p.putString(key, value == null ? "" : value);
        event(name, p);
    }

    void event(@NonNull String name, @NonNull Bundle params) {
        try {
            config.analytics.onEvent(name, params);
        } catch (Exception e) {
            Log.w(TAG, "analytics failed for " + name, e);
        }
    }

    @NonNull
    String appName() {
        if (!TextUtils.isEmpty(config.appName)) return config.appName;
        ApplicationInfo ai = app.getApplicationInfo();
        CharSequence label = app.getPackageManager().getApplicationLabel(ai);
        return label == null ? "" : label.toString();
    }

    @NonNull
    String appVersion() {
        try {
            PackageInfo pi = app.getPackageManager().getPackageInfo(app.getPackageName(), 0);
            long code = android.os.Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
            return pi.versionName + " (" + code + ")";
        } catch (Exception e) {
            return "";
        }
    }

    @NonNull
    static Context context() {
        AdoreRating r = instance;
        if (r == null) throw new IllegalStateException("AdoreRating.init was not called");
        return r.app;
    }
}
