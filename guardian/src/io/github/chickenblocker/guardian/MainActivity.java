package io.github.chickenblocker.guardian;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private static final int BACKGROUND = Color.rgb(245, 240, 232);
    private static final int TEXT = Color.rgb(38, 31, 27);
    private static final int MUTED = Color.rgb(103, 91, 83);

    private PolicyController controller;
    private LinearLayout content;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        controller = new PolicyController(this);

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(28), dp(20), dp(32));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BACKGROUND);
        scroll.addView(content);
        setContentView(scroll);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (content != null) {
            render();
        }
    }

    private void render() {
        content.removeAllViews();
        content.addView(text("Guardian Canary", 30, true, TEXT));
        TextView warning = text(
                "Removable test build. Apply policies one at a time and verify each result.",
                15,
                false,
                MUTED
        );
        warning.setPadding(0, dp(8), 0, dp(20));
        content.addView(warning);

        if (!controller.isDeviceOwner()) {
            content.addView(text("DEVICE OWNER: NOT ASSIGNED", 13, true, MUTED));
            TextView command = text(
                    "adb shell dpm set-device-owner "
                            + "io.github.chickenblocker.guardian/.AdminReceiver",
                    16,
                    false,
                    TEXT
            );
            command.setTextIsSelectable(true);
            command.setPadding(0, dp(10), 0, 0);
            content.addView(command);
            return;
        }

        content.addView(text("DEVICE OWNER: ACTIVE", 13, true, Color.rgb(31, 112, 72)));
        for (String id : PolicyController.POLICY_IDS) {
            addPolicy(id);
        }

        Button remove = button("Remove Device Owner (canary only)");
        remove.setOnClickListener(view -> confirmRemoval());
        LinearLayout.LayoutParams removeParams = (LinearLayout.LayoutParams) remove.getLayoutParams();
        removeParams.topMargin = dp(32);
        content.addView(remove);
    }

    private void addPolicy(String id) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(0, dp(22), 0, 0);

        card.addView(text(controller.label(id), 18, true, TEXT));
        if (!controller.isSupported(id)) {
            card.addView(text("Unsupported on this Android version", 14, false, MUTED));
            content.addView(card);
            return;
        }

        boolean selected = controller.isSelected(id);
        boolean applied;
        String status;
        try {
            applied = controller.isApplied(id);
            status = applied ? "Applied" : selected ? "Selected but not effective" : "Not applied";
        } catch (RuntimeException error) {
            applied = false;
            status = "Verification failed: " + describe(error);
        }
        int statusColor = applied ? Color.rgb(31, 112, 72)
                : selected ? Color.rgb(164, 59, 36) : MUTED;
        card.addView(text(status, 14, false, statusColor));

        Button toggle = button(selected ? "Clear" : "Apply");
        toggle.setOnClickListener(view -> setPolicy(id, !selected));
        card.addView(toggle);
        content.addView(card);
    }

    private void setPolicy(String id, boolean enabled) {
        if (PolicyController.DEBUGGING.equals(id) && enabled) {
            new AlertDialog.Builder(this)
                    .setTitle("Restrict debugging?")
                    .setMessage("This will disconnect ADB. Verify the on-device removal flow first.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Apply", (dialog, which) -> applyPolicy(id, true))
                    .show();
            return;
        }
        applyPolicy(id, enabled);
    }

    private void applyPolicy(String id, boolean enabled) {
        try {
            controller.setSelected(id, enabled);
            Toast.makeText(this, enabled ? "Policy applied" : "Policy cleared", Toast.LENGTH_SHORT)
                    .show();
            render();
        } catch (RuntimeException error) {
            showError(error);
        }
    }

    private void confirmRemoval() {
        new AlertDialog.Builder(this)
                .setTitle("Remove Device Owner?")
                .setMessage("All Guardian canary policies will be cleared first. This path must not "
                        + "exist in the production Guardian.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Remove", (dialog, which) -> {
                    try {
                        controller.removeDeviceOwnerForCanary();
                        Toast.makeText(this, "Device Owner removed", Toast.LENGTH_SHORT).show();
                        render();
                    } catch (RuntimeException error) {
                        showError(error);
                    }
                })
                .show();
    }

    private void showError(Throwable error) {
        new AlertDialog.Builder(this)
                .setTitle("Operation failed")
                .setMessage(describe(error))
                .setPositiveButton("Close", null)
                .show();
    }

    private String describe(Throwable error) {
        String message = error.getMessage();
        return error.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private TextView text(String value, int sp, boolean bold, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sp);
        view.setTextColor(color);
        view.setGravity(Gravity.START);
        if (bold) {
            view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        }
        return view;
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        params.topMargin = dp(8);
        button.setLayoutParams(params);
        return button;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
