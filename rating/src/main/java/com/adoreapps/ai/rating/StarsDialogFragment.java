package com.adoreapps.ai.rating;

import android.app.Dialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.DialogFragment;
import androidx.fragment.app.FragmentActivity;

/**
 * Stars mode: "How would you rate {app}?" with 5 stars. Happy (stars >= stars_to_store) goes to
 * the Play Store page (or the review card, after this dialog has closed); the rest to the
 * feedback screen. Survives rotation (stars kept in the saved state).
 */
public final class StarsDialogFragment extends DialogFragment {
    private static final String ARG_TRIGGER = "trigger";
    private static final String KEY_STARS = "stars";
    private static final int[] STAR_IDS = {R.id.adore_rating_star_1, R.id.adore_rating_star_2,
            R.id.adore_rating_star_3, R.id.adore_rating_star_4, R.id.adore_rating_star_5};
    private static final int[] STAR_TEXTS = {R.string.adore_rating_star_1, R.string.adore_rating_star_2,
            R.string.adore_rating_star_3, R.string.adore_rating_star_4, R.string.adore_rating_star_5};

    private int stars;
    /** The user picked stars themselves (not only the preset). */
    private boolean touched;
    private boolean closedWithButton;
    private boolean handled;
    private final ImageButton[] starViews = new ImageButton[5];
    private TextView subtitle;
    private Button rate;

    static StarsDialogFragment newInstance(@NonNull String trigger) {
        StarsDialogFragment f = new StarsDialogFragment();
        Bundle b = new Bundle();
        b.putString(ARG_TRIGGER, trigger);
        f.setArguments(b);
        return f;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setStyle(STYLE_NO_TITLE, R.style.AdoreRating_Dialog);
        AdoreRating cfg = AdoreRating.get();
        if (cfg != null && cfg.config.closeOnlyWithButton) setCancelable(false);
        if (savedInstanceState != null) stars = savedInstanceState.getInt(KEY_STARS, 0);
        // A restored dialog after process death has no AdoreRating instance: close it.
        if (AdoreRating.get() == null) dismissAllowingStateLoss();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.adore_rating_dialog_stars, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        AdoreRating r = AdoreRating.get();
        TextView title = v.findViewById(R.id.adore_rating_title);
        title.setText(getString(R.string.adore_rating_title, r == null ? "" : r.appName()));
        subtitle = v.findViewById(R.id.adore_rating_subtitle);
        rate = v.findViewById(R.id.adore_rating_rate);
        for (int i = 0; i < 5; i++) {
            final int n = i + 1;
            starViews[i] = v.findViewById(STAR_IDS[i]);
            starViews[i].setContentDescription(getString(R.string.adore_rating_star_cd, n));
            starViews[i].setOnClickListener(x -> select(n, true));
        }
        v.findViewById(R.id.adore_rating_not_now).setOnClickListener(x -> dismissAsCancelled());
        rate.setOnClickListener(x -> submit());
        // Preset stars (RatingConfig.setDefaultStars) on a fresh dialog; kept stars after a rotation.
        // Remote Config's default_stars wins over the app's setDefaultStars (0 there = none).
        int preset = r == null ? 0 : (r.rules.defaultStars >= 0 ? r.rules.defaultStars : r.config.defaultStars);
        if (stars == 0 && savedInstanceState == null && preset > 0) {
            stars = preset;
        }
        if (stars > 0) select(stars, false);
        else bind(v, 0);
    }

    /** The app's per-star styling (RatingConfig.setStarsBinder), if it has one. */
    private void bind(@Nullable View root, int n) {
        AdoreRating r = AdoreRating.get();
        if (root == null || r == null || r.config.starsBinder == null) return;
        try {
            r.config.starsBinder.onStars(root, n);
        } catch (RuntimeException e) {
            android.util.Log.w("AdoreRating", "starsBinder failed", e);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt(KEY_STARS, stars);
    }

    private void select(int n, boolean byUser) {
        stars = n;
        for (int i = 0; i < 5; i++) {
            starViews[i].setImageResource(i < n ? R.drawable.adore_rating_star_on : R.drawable.adore_rating_star_off);
        }
        subtitle.setText(starText(n));
        rate.setEnabled(true);
        bind(getView(), n);
        AdoreRating r = AdoreRating.get();
        if (byUser && r != null) {
            Bundle p = new Bundle();
            p.putLong("stars", n);
            p.putString("trigger", trigger());
            r.event("rating_star_selected", p);
            touched = true;
        }
    }

    @NonNull
    private String starText(int n) {
        AdoreRating r = AdoreRating.get();
        if (r != null && r.rules.starTexts.size() == 5) {
            String custom = r.rules.starTexts.get(n - 1);
            if (!custom.isEmpty()) return custom;
        }
        return getString(STAR_TEXTS[n - 1]);
    }

    private void submit() {
        AdoreRating r = AdoreRating.get();
        FragmentActivity a = getActivity();
        if (r == null || a == null || stars == 0) return;
        handled = true;
        String trigger = trigger();
        Bundle p = new Bundle();
        p.putLong("stars", stars);
        p.putString("trigger", trigger);
        // Where the tap leads, and whether the stars were picked or left as the preset.
        p.putString("action", stars >= r.rules.starsToStore
                ? (RatingRules.HAPPY_CARD.equals(r.rules.happyAction) ? "card" : "store") : "feedback");
        p.putLong("touched", touched ? 1 : 0);
        r.event("rating_submit", p);
        dismissAllowingStateLoss();
        if (stars >= r.rules.starsToStore) {
            r.state.markRated();
            if (RatingRules.HAPPY_CARD.equals(r.rules.happyAction)) {
                // After this dialog is gone: nothing may sit on top of or around the card.
                a.getWindow().getDecorView().post(() -> r.launchCard(a, trigger));
            } else {
                r.leaveApp();
                r.event("rating_store_opened", "source", "prompt");
                StoreLauncher.openStorePage(a);
                r.finish(RatingOutcome.STORE_OPENED);
            }
        } else {
            FeedbackActivity.start(a, stars, trigger);
        }
    }

    private void dismissAsCancelled() {
        closedWithButton = true;
        dismissAllowingStateLoss();
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        super.onDismiss(dialog);
        FragmentActivity a = getActivity();
        if (handled || a == null || a.isChangingConfigurations()) return;
        handled = true;
        AdoreRating r = AdoreRating.get();
        if (r != null) {
            Bundle p = new Bundle();
            p.putString("stage", "stars");
            p.putLong("stars", stars);
            p.putString("trigger", trigger());
            p.putString("how", closedWithButton ? "button" : "outside_or_back");
            p.putLong("touched", touched ? 1 : 0);
            r.event("rating_dismiss", p);
            r.finish(RatingOutcome.DISMISSED);
        }
    }

    @NonNull
    private String trigger() {
        Bundle b = getArguments();
        String t = b == null ? null : b.getString(ARG_TRIGGER);
        return t == null ? "" : t;
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        Dialog d = super.onCreateDialog(savedInstanceState);
        AdoreRating r = AdoreRating.get();
        if (r != null && r.config.closeOnlyWithButton) {
            d.setCanceledOnTouchOutside(false);
            return d;
        }
        d.setCanceledOnTouchOutside(true);
        return d;
    }
}
