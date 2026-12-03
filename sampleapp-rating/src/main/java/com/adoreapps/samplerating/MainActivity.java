package com.adoreapps.samplerating;

import android.os.Bundle;
import android.widget.CheckBox;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.adoreapps.ai.rating.AdoreRating;

public class MainActivity extends AppCompatActivity {
    /** Every rule off, so the prompt shows on each tap (after Reset). */
    private static final String OPEN = "\"enabled\":true,\"min_successes\":0,\"min_sessions\":0,"
            + "\"min_hours_since_install\":0,\"cooldown_days\":0,\"max_prompts\":100,\"show_delay_ms\":300";

    private TextView state;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        state = findViewById(R.id.state);
        findViewById(R.id.success).setOnClickListener(v -> { AdoreRating.recordSuccess("demo"); refresh(); });
        findViewById(R.id.card).setOnClickListener(v -> show("{" + OPEN + ",\"mode\":\"card\"}"));
        findViewById(R.id.stars).setOnClickListener(v -> show("{" + OPEN + ",\"mode\":\"stars\"}"));
        findViewById(R.id.real_rules).setOnClickListener(v -> show("{\"enabled\":true}"));
        findViewById(R.id.feedback).setOnClickListener(v -> AdoreRating.showFeedback(this, "settings"));
        findViewById(R.id.store).setOnClickListener(v -> AdoreRating.openStorePage(this));
        findViewById(R.id.reset).setOnClickListener(v -> { AdoreRating.resetState(); refresh(); });
        CheckBox fail = findViewById(R.id.fail);
        fail.setOnCheckedChangeListener((b, on) -> SampleApp.failSends = on);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void show(String json) {
        AdoreRating.setConfigJson(json);
        boolean scheduled = AdoreRating.maybeShow(this, "demo", outcome -> {
            Toast.makeText(this, "Outcome: " + outcome, Toast.LENGTH_SHORT).show();
            refresh();
        });
        if (!scheduled) Toast.makeText(this, "Not shown (see logcat AdoreRating)", Toast.LENGTH_SHORT).show();
        refresh();
    }

    private void refresh() {
        state.setText(AdoreRating.describeState());
    }
}
