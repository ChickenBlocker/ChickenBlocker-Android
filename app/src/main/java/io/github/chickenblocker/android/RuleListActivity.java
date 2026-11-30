package io.github.chickenblocker.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public final class RuleListActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshPausedTimes = new Runnable() {
        @Override
        public void run() {
            render();
            handler.postDelayed(this, 30_000);
        }
    };
    private LinearLayout content;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(20), dp(24), dp(20), dp(24));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(Ui.screenRoot(this, scroll, Ui.TAB_BLOCKS));
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
        handler.postDelayed(refreshPausedTimes, 30_000);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refreshPausedTimes);
        super.onPause();
    }

    private void render() {
        content.removeAllViews();

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, "Blocks", 30, true, Ui.TEXT_PRIMARY);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button add = compactButton("+ New");
        add.setOnClickListener(view -> showCreateRuleDialog());
        titleRow.addView(add);
        content.addView(titleRow);

        boolean enabled = SettingsGuardService.isServiceEnabled(this);
        String bypassStatus = NativeBlockPolicy.oneOffBypassStatus(this);
        TextView status = Ui.text(this,
                bypassStatus != null ? bypassStatus
                        : enabled ? "Protection on" : "Protection off",
                14,
                true,
                bypassStatus != null ? Ui.ACCENT : enabled ? Ui.STATUS_GOOD : Ui.STATUS_BAD
        );
        content.addView(status);

        List<String> plannedBypasses = NativeBlockPolicy.upcomingOneOffBypasses(this);
        if (!plannedBypasses.isEmpty()) {
            TextView bypassHeading = Ui.text(
                    this,
                    "Planned bypasses",
                    18,
                    true,
                    Ui.TEXT_PRIMARY
            );
            bypassHeading.setPadding(0, dp(20), 0, dp(4));
            content.addView(bypassHeading);
            for (String bypass : plannedBypasses) {
                content.addView(Ui.text(this, bypass, 14, false, Ui.TEXT_SECONDARY));
            }
        }

        for (String mode : NativeBlockPolicy.packageRuleModes(this)) {
            addRule(mode);
        }
        addWebsiteRule();
    }

    private void addWebsiteRule() {
        TextView heading = Ui.text(this,
                NativeBlockPolicy.ruleTitle(this, NativeBlockPolicy.MODE_WEBSITES),
                21, true, Ui.TEXT_PRIMARY);
        heading.setPadding(0, dp(26), 0, dp(2));
        content.addView(heading);
        content.addView(Ui.text(this, "Always blocked in detected browsers", 14, false,
                Ui.TEXT_SECONDARY));

        Set<String> pendingRemovals = NativeBlockPolicy.pendingSiteRemovals(this);
        Set<String> recentAdditions = NativeBlockPolicy.recentSiteAdditions(this);
        recentAdditions.removeAll(pendingRemovals);
        if (!recentAdditions.isEmpty()) {
            content.addView(Ui.text(this, "Recent additions", 12, true, Ui.STATUS_GOOD));
        }
        if (!pendingRemovals.isEmpty()) {
            content.addView(Ui.text(this, "Removals planned", 12, true, Ui.ACCENT));
        }

        Button edit = compactButton("Edit sites");
        edit.setOnClickListener(view -> startActivity(
                new Intent(this, RuleSiteEditorActivity.class)));
        content.addView(edit);
    }

    private void addRule(String mode) {
        TextView heading = Ui.text(this, NativeBlockPolicy.ruleTitle(this, mode), 21,
                true, Ui.TEXT_PRIMARY);
        heading.setPadding(0, dp(26), 0, dp(2));
        content.addView(heading);

        long wait = NativeBlockPolicy.waitDurationMillis(this, mode) / 60_000;
        long maximumPause = NativeBlockPolicy.maximumPauseDurationMillis(this, mode);
        String timing = maximumPause == 0
                ? "Always blocked"
                : "Wait " + wait + "m | Pause <="
                        + maximumPause / 60_000 + "m";
        if (NativeBlockPolicy.isRulePaused(this, mode)) {
            long remaining = NativeBlockPolicy.pausedUntilMillis(this, mode)
                    - System.currentTimeMillis();
            timing = "Paused, " + formatRemaining(remaining) + " left";
        }
        content.addView(Ui.text(this, timing, 14, false, Ui.TEXT_SECONDARY));

        boolean telegramChannels = NativeBlockPolicy.MODE_TELEGRAM_CHANNELS.equals(mode);
        if (telegramChannels) {
            content.addView(Ui.text(this,
                    "Channel screens inside Telegram are closed. Chats and groups stay open.",
                    13,
                    false,
                    Ui.TEXT_SECONDARY
            ));
        } else {
            List<String> packages = new ArrayList<>(NativeBlockPolicy.getPackages(this, mode));
            packages.sort((left, right) -> {
                boolean leftInstalled = isInstalled(left);
                boolean rightInstalled = isInstalled(right);
                if (leftInstalled != rightInstalled) {
                    return leftInstalled ? -1 : 1;
                }
                return appLabel(left).compareToIgnoreCase(appLabel(right));
            });
            Set<String> pendingRemovals = NativeBlockPolicy.pendingRemovals(this, mode);
            Set<String> recentAdditions = NativeBlockPolicy.recentAdditions(this, mode);

            if (packages.isEmpty()) {
                content.addView(Ui.text(this, "No apps", 13, false, Ui.TEXT_SECONDARY));
            } else {
                IconFlowLayout grid = new IconFlowLayout(this);
                grid.setPadding(0, dp(8), 0, 0);
                for (String packageName : packages) {
                    grid.addView(appCell(
                            packageName,
                            pendingRemovals.contains(packageName),
                            recentAdditions.contains(packageName)
                    ));
                }
                content.addView(grid);
            }
        }

        LinearLayout actions = new LinearLayout(this);
        if (!telegramChannels) {
            Button edit = compactButton("Edit apps");
            edit.setOnClickListener(view -> startActivity(
                    new Intent(this, RuleAppPickerActivity.class)
                            .putExtra(RuleAppPickerActivity.EXTRA_MODE, mode)
            ));
            actions.addView(edit, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }

        boolean paused = NativeBlockPolicy.isRulePaused(this, mode);
        if (NativeBlockPolicy.maximumPauseDurationMillis(this, mode) > 0) {
            Button pause = compactButton(paused ? "Resume" : "Pause");
            pause.setOnClickListener(view -> {
                if (NativeBlockPolicy.isRulePaused(this, mode)) {
                    NativeBlockPolicy.resumeRule(this, mode);
                    render();
                } else {
                    showPauseDurationDialog(mode);
                }
            });
            actions.addView(pause, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        content.addView(actions);

        if (NativeBlockPolicy.isCustomRule(this, mode)) {
            boolean pendingDelete = NativeBlockPolicy.pendingRuleDeletions(this).contains(mode);
            Button delete = compactButton(pendingDelete
                    ? "Cancel deletion" : "Delete at 05:00");
            delete.setOnClickListener(view -> {
                if (pendingDelete) {
                    NativeBlockPolicy.cancelRuleDeletion(this, mode);
                } else {
                    NativeBlockPolicy.scheduleRuleDeletion(this, mode);
                }
                render();
            });
            content.addView(delete);
        }
    }

    private View appCell(String packageName, boolean removalPending, boolean recentlyAdded) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER);
        cell.setPadding(dp(4), dp(6), dp(4), dp(6));

        ImageView icon = new ImageView(this);
        icon.setImageDrawable(Ui.appIcon(this, packageName, 24));
        icon.setContentDescription(appLabel(packageName));
        cell.addView(icon, new LinearLayout.LayoutParams(dp(24), dp(24)));

        if (removalPending) {
            TextView badge = Ui.text(this, "removes 05:00", 10, false, Ui.ACCENT);
            badge.setGravity(Gravity.CENTER);
            cell.addView(badge, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            ));
        } else if (recentlyAdded) {
            TextView badge = Ui.text(this, "new", 10, true, Ui.ACCENT);
            badge.setGravity(Gravity.CENTER);
            cell.addView(badge, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            ));
        }

        cell.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        return cell;
    }

    private static final class IconFlowLayout extends ViewGroup {
        IconFlowLayout(Context context) {
            super(context);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int availableWidth = Math.max(0,
                    MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight());
            int rowWidth = 0;
            int rowHeight = 0;
            int contentWidth = 0;
            int contentHeight = 0;
            for (int index = 0; index < getChildCount(); index++) {
                View child = getChildAt(index);
                measureChild(child, widthMeasureSpec, heightMeasureSpec);
                if (rowWidth > 0 && rowWidth + child.getMeasuredWidth() > availableWidth) {
                    contentWidth = Math.max(contentWidth, rowWidth);
                    contentHeight += rowHeight;
                    rowWidth = 0;
                    rowHeight = 0;
                }
                rowWidth += child.getMeasuredWidth();
                rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
            }
            contentWidth = Math.max(contentWidth, rowWidth);
            contentHeight += rowHeight;
            setMeasuredDimension(
                    resolveSize(contentWidth + getPaddingLeft() + getPaddingRight(), widthMeasureSpec),
                    resolveSize(contentHeight + getPaddingTop() + getPaddingBottom(),
                            heightMeasureSpec)
            );
        }

        @Override
        protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            int availableWidth = right - left - getPaddingLeft() - getPaddingRight();
            int x = getPaddingLeft();
            int y = getPaddingTop();
            int rowHeight = 0;
            for (int index = 0; index < getChildCount(); index++) {
                View child = getChildAt(index);
                if (x > getPaddingLeft()
                        && x + child.getMeasuredWidth() > getPaddingLeft() + availableWidth) {
                    x = getPaddingLeft();
                    y += rowHeight;
                    rowHeight = 0;
                }
                child.layout(x, y, x + child.getMeasuredWidth(), y + child.getMeasuredHeight());
                x += child.getMeasuredWidth();
                rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
            }
        }
    }

    private void showCreateRuleDialog() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), 0, dp(20), 0);
        EditText name = new EditText(this);
        name.setHint("List name");
        fields.addView(name);
        Spinner preset = new Spinner(this);
        String[] presets = {"30 min → 30 min", "10 min → 5 min", "Always blocked"};
        preset.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_dropdown_item, presets));
        fields.addView(preset);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("New block list")
                .setView(fields)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Create", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String title = name.getText().toString().trim();
                    if (title.isEmpty()) {
                        Toast.makeText(this, "Enter a name", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    long wait = preset.getSelectedItemPosition() == 1 ? 10 : 30;
                    long access = preset.getSelectedItemPosition() == 0 ? 30
                            : preset.getSelectedItemPosition() == 1 ? 5 : 0;
                    if (access == 0) {
                        wait = 0;
                    }
                    String mode = NativeBlockPolicy.createCustomRule(this, title, wait, access);
                    dialog.dismiss();
                    startActivity(new Intent(this, RuleAppPickerActivity.class)
                            .putExtra(RuleAppPickerActivity.EXTRA_MODE, mode));
                }));
        dialog.show();
    }

    private void showPauseDurationDialog(String mode) {
        long maximum = NativeBlockPolicy.maximumPauseDurationMillis(this, mode);
        int maximumSteps = Math.max(1, (int) (maximum / (5 * 60_000L)));
        boolean fixedFiveMinutePause = maximum == 5 * 60_000L;
        LinearLayout picker = new LinearLayout(this);
        picker.setOrientation(LinearLayout.VERTICAL);
        picker.setPadding(dp(24), dp(8), dp(24), 0);
        TextView selected = Ui.text(this, "5 minutes", 18, true, Ui.TEXT_PRIMARY);
        selected.setGravity(Gravity.CENTER);
        picker.addView(selected);
        SeekBar duration = new SeekBar(this);
        duration.setMax(fixedFiveMinutePause ? 1 : maximumSteps - 1);
        duration.setProgress(fixedFiveMinutePause ? 1 : 0);
        duration.setEnabled(!fixedFiveMinutePause);
        duration.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                selected.setText(formatPauseChoice((progress + 1) * 5 * 60_000L));
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        picker.addView(duration);
        new AlertDialog.Builder(this)
                .setTitle("Pause for how long?")
                .setView(picker)
                .setPositiveButton("Start pausing", (dialog, which) -> {
                    requestNotificationPermissionIfNeeded();
                    long selectedDuration = fixedFiveMinutePause
                            ? maximum : (duration.getProgress() + 1) * 5 * 60_000L;
                    startActivity(new Intent(this, ActiveWaitActivity.class)
                            .putExtra(ActiveWaitActivity.EXTRA_MODE, mode)
                            .putExtra(ActiveWaitActivity.EXTRA_BEGIN_WAIT, true)
                            .putExtra(ActiveWaitActivity.EXTRA_PAUSE_DURATION_MILLIS,
                                    selectedDuration));
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private String formatPauseChoice(long durationMillis) {
        long minutes = durationMillis / 60_000;
        if (minutes < 60) {
            return minutes + (minutes == 1 ? " minute" : " minutes");
        }
        long hours = minutes / 60;
        return hours + (hours == 1 ? " hour" : " hours");
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    private String formatRemaining(long durationMillis) {
        long minutes = Math.max(1, (durationMillis + 59_999) / 60_000);
        long hours = minutes / 60;
        long remainingMinutes = minutes % 60;
        if (hours == 0) {
            return minutes + " min";
        }
        return remainingMinutes == 0
                ? hours + (hours == 1 ? " hour" : " hours")
                : hours + " h " + remainingMinutes + " min";
    }

    private String appLabel(String packageName) {
        try {
            ApplicationInfo info = getPackageManager().getApplicationInfo(packageName, 0);
            return getPackageManager().getApplicationLabel(info).toString();
        } catch (PackageManager.NameNotFoundException ignored) {
            return packageName;
        }
    }

    private boolean isInstalled(String packageName) {
        try {
            getPackageManager().getApplicationInfo(packageName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException ignored) {
            return false;
        }
    }

    private Button compactButton(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        return button;
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }
}
