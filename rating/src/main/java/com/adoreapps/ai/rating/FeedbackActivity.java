package com.adoreapps.ai.rating;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Patterns;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Feedback screen: option chips, a message, an optional email and up to 3 photos. Sends through
 * the app's {@link FeedbackSender}; when that fails (or there is none) and a feedback email is
 * set, offers the mail app instead.
 */
public final class FeedbackActivity extends AppCompatActivity {
    private static final String EXTRA_STARS = "adore_rating_stars";
    private static final String EXTRA_TRIGGER = "adore_rating_trigger";
    private static final String KEY_PHOTOS = "photos";
    private static final String KEY_FAILED = "failed";

    /** Built-in option chips: key sent to the backend → label shown. */
    private static final String[] TAG_KEYS = {"results_wrong", "too_many_ads", "too_slow", "crashes", "too_expensive", "other"};
    private static final int[] TAG_LABELS = {R.string.adore_rating_tag_results, R.string.adore_rating_tag_ads,
            R.string.adore_rating_tag_slow, R.string.adore_rating_tag_crash, R.string.adore_rating_tag_price,
            R.string.adore_rating_tag_other};

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayList<String> photoPaths = new ArrayList<>();

    private AdoreRating rating;
    private RatingRules rules;
    private int stars;
    private String trigger;
    private boolean sending;
    private boolean finishedWithOutcome;
    private boolean sendFailed;

    private ChipGroup tags;
    private TextInputLayout messageLayout;
    private TextInputLayout emailLayout;
    private TextInputEditText message;
    private TextInputEditText email;
    private LinearLayout photosRow;
    private View addPhoto;
    private TextView error;
    private Button send;
    private Button sendEmail;
    @Nullable private ActivityResultLauncher<PickVisualMediaRequest> pickOne;
    @Nullable private ActivityResultLauncher<PickVisualMediaRequest> pickMany;

    /** @param stars 1..5 from the star dialog, or 0 (opened from Settings) */
    static void start(@NonNull Activity from, int stars, @NonNull String trigger) {
        Intent i = new Intent(from, FeedbackActivity.class);
        i.putExtra(EXTRA_STARS, stars);
        i.putExtra(EXTRA_TRIGGER, trigger);
        from.startActivity(i);
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        rating = AdoreRating.get();
        if (rating == null) { finish(); return; }
        rules = rating.rules;
        stars = getIntent().getIntExtra(EXTRA_STARS, 0);
        trigger = getIntent().getStringExtra(EXTRA_TRIGGER);
        if (trigger == null) trigger = "";

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.adore_rating_activity_feedback);
        View root = findViewById(R.id.adore_rating_root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
            return WindowInsetsCompat.CONSUMED;
        });

        tags = findViewById(R.id.adore_rating_tags);
        messageLayout = findViewById(R.id.adore_rating_message_layout);
        emailLayout = findViewById(R.id.adore_rating_email_layout);
        message = findViewById(R.id.adore_rating_message);
        email = findViewById(R.id.adore_rating_email);
        photosRow = findViewById(R.id.adore_rating_photos);
        addPhoto = findViewById(R.id.adore_rating_add_photo);
        error = findViewById(R.id.adore_rating_error);
        send = findViewById(R.id.adore_rating_send);
        sendEmail = findViewById(R.id.adore_rating_send_email);

        TextView yourRating = findViewById(R.id.adore_rating_your_rating);
        if (stars > 0) {
            yourRating.setVisibility(View.VISIBLE);
            yourRating.setText(getString(R.string.adore_rating_your_rating, stars));
        }
        buildTags();
        emailLayout.setVisibility(rules.feedbackEmailField ? View.VISIBLE : View.GONE);
        setupPhotos();

        findViewById(R.id.adore_rating_close).setOnClickListener(v -> close());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                close();
            }
        });
        send.setOnClickListener(v -> submit());
        sendEmail.setOnClickListener(v -> sendByEmail());

        if (savedInstanceState != null) {
            ArrayList<String> saved = savedInstanceState.getStringArrayList(KEY_PHOTOS);
            if (saved != null) for (String p : saved) if (new File(p).exists()) addPhotoView(new File(p));
            sendFailed = savedInstanceState.getBoolean(KEY_FAILED, false);
            if (sendFailed) showFailure();
        } else {
            PhotoFiles.deleteAll(this);   // leftovers from an earlier screen
            Bundle p = new Bundle();
            p.putLong("stars", stars);
            p.putString("trigger", trigger);
            rating.event("rating_feedback_view", p);
        }
        if (rating.config.feedbackSender == null) {
            // No backend sender: the email app is the only way.
            send.setVisibility(View.GONE);
            sendEmail.setVisibility(hasEmail() ? View.VISIBLE : View.GONE);
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putStringArrayList(KEY_PHOTOS, photoPaths);
        outState.putBoolean(KEY_FAILED, sendFailed);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdown();
        if (isFinishing() && rating != null && !finishedWithOutcome) {
            finishedWithOutcome = true;
            rating.finish(RatingOutcome.DISMISSED);
        }
    }

    // ---------------------------------------------------------------- tags

    private void buildTags() {
        List<String> custom = rules.feedbackTags;
        if (!custom.isEmpty()) {
            for (String label : custom) addChip(label, label);
        } else {
            for (int i = 0; i < TAG_KEYS.length; i++) addChip(TAG_KEYS[i], getString(TAG_LABELS[i]));
        }
    }

    private void addChip(String key, String label) {
        Chip c = new Chip(this);
        c.setText(label);
        c.setTag(key);
        c.setCheckable(true);
        c.setCheckedIconVisible(true);
        tags.addView(c);
    }

    @NonNull
    private List<String> chosenTags() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < tags.getChildCount(); i++) {
            View v = tags.getChildAt(i);
            if (v instanceof Chip && ((Chip) v).isChecked()) out.add(String.valueOf(v.getTag()));
        }
        return out;
    }

    // ---------------------------------------------------------------- photos

    private void setupPhotos() {
        TextView label = findViewById(R.id.adore_rating_photos_label);
        int max = rules.feedbackMaxPhotos;
        if (max <= 0) {
            label.setVisibility(View.GONE);
            findViewById(R.id.adore_rating_photos_scroll).setVisibility(View.GONE);
            return;
        }
        label.setText(getString(R.string.adore_rating_photos_label, max));
        pickOne = registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
            if (uri != null) addPicked(java.util.Collections.singletonList(uri));
        });
        if (max > 1) {
            pickMany = registerForActivityResult(new ActivityResultContracts.PickMultipleVisualMedia(max), this::addPicked);
        }
        addPhoto.setOnClickListener(v -> pickPhotos());
    }

    private void pickPhotos() {
        int left = rules.feedbackMaxPhotos - photoPaths.size();
        if (left <= 0 || sending) return;
        rating.leaveApp();
        PickVisualMediaRequest req = new PickVisualMediaRequest.Builder()
                .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build();
        if (left > 1 && pickMany != null) pickMany.launch(req);
        else if (pickOne != null) pickOne.launch(req);
    }

    private void addPicked(@Nullable List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        int left = rules.feedbackMaxPhotos - photoPaths.size();
        List<Uri> take = uris.subList(0, Math.min(left, uris.size()));
        int base = photoPaths.size();
        io.execute(() -> {
            List<File> files = new ArrayList<>();
            for (int i = 0; i < take.size(); i++) {
                File f = PhotoFiles.compress(this, take.get(i), base + i);
                if (f != null) files.add(f);
            }
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                for (File f : files) {
                    if (photoPaths.size() >= rules.feedbackMaxPhotos) break;
                    addPhotoView(f);
                }
                Bundle p = new Bundle();
                p.putLong("count", photoPaths.size());
                rating.event("rating_feedback_photo_added", p);
            });
        });
    }

    private void addPhotoView(@NonNull File f) {
        photoPaths.add(f.getAbsolutePath());
        View item = LayoutInflater.from(this).inflate(R.layout.adore_rating_item_photo, photosRow, false);
        ImageView iv = item.findViewById(R.id.adore_rating_photo);
        int size = dp(88);
        Bitmap thumb = PhotoFiles.thumbnail(this, f, size);
        if (thumb != null) iv.setImageBitmap(thumb);
        item.findViewById(R.id.adore_rating_photo_remove).setOnClickListener(v -> {
            if (sending) return;
            photoPaths.remove(f.getAbsolutePath());
            photosRow.removeView(item);
            //noinspection ResultOfMethodCallIgnored
            f.delete();
            updateAddTile();
        });
        photosRow.addView(item);
        updateAddTile();
    }

    private void updateAddTile() {
        addPhoto.setVisibility(photoPaths.size() >= rules.feedbackMaxPhotos ? View.GONE : View.VISIBLE);
    }

    @NonNull
    private List<File> photoFiles() {
        List<File> out = new ArrayList<>();
        for (String p : photoPaths) {
            File f = new File(p);
            if (f.exists()) out.add(f);
        }
        return out;
    }

    // ---------------------------------------------------------------- send

    private boolean validate() {
        messageLayout.setError(null);
        emailLayout.setError(null);
        error.setVisibility(View.GONE);
        String msg = text(message);
        if (rules.feedbackMinChars > 0 && msg.length() < rules.feedbackMinChars) {
            messageLayout.setError(getString(R.string.adore_rating_message_min, rules.feedbackMinChars));
            return false;
        }
        if (msg.isEmpty() && chosenTags().isEmpty() && photoPaths.isEmpty()) {
            error.setText(R.string.adore_rating_need_input);
            error.setVisibility(View.VISIBLE);
            return false;
        }
        String mail = text(email);
        if (!mail.isEmpty() && !Patterns.EMAIL_ADDRESS.matcher(mail).matches()) {
            emailLayout.setError(getString(R.string.adore_rating_email_invalid));
            return false;
        }
        return true;
    }

    @NonNull
    private RatingFeedback collect() {
        return new RatingFeedback(stars, trigger, chosenTags(), text(message), text(email), photoFiles(),
                DeviceInfo.describe(this), rating.appVersion());
    }

    private void submit() {
        FeedbackSender sender = rating.config.feedbackSender;
        if (sending || sender == null || !validate()) return;
        sending = true;
        setSendingUi(true);
        RatingFeedback fb = collect();
        sender.send(fb, new FeedbackSender.Callback() {
            @Override
            public void onSuccess() {
                main.post(() -> onSent(fb));
            }

            @Override
            public void onFailure(@NonNull String err) {
                main.post(() -> onSendFailed(err));
            }
        });
    }

    private void onSent(@NonNull RatingFeedback fb) {
        sending = false;
        rating.state.markFeedbackSent();
        Bundle p = new Bundle();
        p.putLong("stars", fb.stars);
        p.putString("tags", TextUtils.join(",", fb.tags));
        p.putLong("photos", fb.photos.size());
        p.putLong("has_email", fb.email.isEmpty() ? 0 : 1);
        rating.event("rating_feedback_sent", p);
        PhotoFiles.deleteAll(this);
        Toast.makeText(this, R.string.adore_rating_thanks, Toast.LENGTH_SHORT).show();
        finishedWithOutcome = true;
        rating.finish(RatingOutcome.FEEDBACK_SENT);
        finish();
    }

    private void onSendFailed(@NonNull String err) {
        sending = false;
        setSendingUi(false);
        rating.event("rating_feedback_failed", "error", err.length() > 90 ? err.substring(0, 90) : err);
        sendFailed = true;
        showFailure();
    }

    private void showFailure() {
        if (isFinishing()) return;
        error.setText(R.string.adore_rating_send_failed);
        error.setVisibility(View.VISIBLE);
        if (hasEmail()) sendEmail.setVisibility(View.VISIBLE);
    }

    private void setSendingUi(boolean on) {
        send.setEnabled(!on);
        send.setText(on ? R.string.adore_rating_sending : R.string.adore_rating_send);
        sendEmail.setEnabled(!on);
        message.setEnabled(!on);
        email.setEnabled(!on);
        tags.setEnabled(!on);
        addPhoto.setEnabled(!on);
    }

    private boolean hasEmail() {
        return !TextUtils.isEmpty(rating.config.feedbackEmail);
    }

    private void sendByEmail() {
        if (!hasEmail() || !validate()) return;
        RatingFeedback fb = collect();
        StringBuilder body = new StringBuilder();
        if (!fb.message.isEmpty()) body.append(fb.message).append("\n\n");
        if (fb.stars > 0) body.append("Rating: ").append(fb.stars).append("/5\n");
        if (!fb.tags.isEmpty()) body.append("Tags: ").append(TextUtils.join(", ", fb.tags)).append('\n');
        body.append("App: ").append(fb.appVersion).append('\n').append("Device: ").append(fb.device).append('\n');
        if (!fb.email.isEmpty()) body.append("Reply to: ").append(fb.email).append('\n');
        rating.leaveApp();
        boolean ok = StoreLauncher.sendEmail(this, rating.config.feedbackEmail,
                getString(R.string.adore_rating_email_subject, rating.appName()), body.toString(), fb.photos);
        if (!ok) {
            Toast.makeText(this, R.string.adore_rating_no_mail_app, Toast.LENGTH_SHORT).show();
            return;
        }
        // Photos stay in the cache for the mail app; the next screen clears them.
        rating.state.markFeedbackSent();
        Bundle p = new Bundle();
        p.putLong("stars", fb.stars);
        rating.event("rating_feedback_email", p);
        finishedWithOutcome = true;
        rating.finish(RatingOutcome.FEEDBACK_SENT);
        finish();
    }

    private void close() {
        if (sending) return;
        Bundle p = new Bundle();
        p.putString("stage", "feedback");
        p.putLong("stars", stars);
        rating.event("rating_dismiss", p);
        PhotoFiles.deleteAll(this);
        finishedWithOutcome = true;
        rating.finish(RatingOutcome.DISMISSED);
        finish();
    }

    @NonNull
    private static String text(@Nullable TextInputEditText e) {
        return e == null || e.getText() == null ? "" : e.getText().toString().trim();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
