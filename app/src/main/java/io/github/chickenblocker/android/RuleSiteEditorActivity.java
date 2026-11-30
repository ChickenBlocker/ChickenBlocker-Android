package io.github.chickenblocker.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class RuleSiteEditorActivity extends Activity {
    private final Set<String> selection = new HashSet<>();
    private Set<String> pendingRemovalsAtOpen;
    private LinearLayout sitesList;
    private EditText siteInput;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Set<String> stored = NativeBlockPolicy.getBlockedSites(this);
        pendingRemovalsAtOpen = NativeBlockPolicy.pendingSiteRemovals(this);
        selection.addAll(stored);
        selection.removeAll(pendingRemovalsAtOpen);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(22), dp(28), dp(22), dp(28));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, "Edit No no sites", 28, true, Ui.TEXT_PRIMARY);
        titleRow.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button save = button("Save");
        save.setOnClickListener(view -> saveChanges());
        titleRow.addView(save);
        if (NativeBlockPolicy.hasRevertibleSiteChanges(this)) {
            Button undo = button("Undo");
            undo.setOnClickListener(view -> new AlertDialog.Builder(this)
                    .setTitle("Undo website changes?")
                    .setMessage("This cancels pending removals and rolls back additions made "
                            + "during the last hour.")
                    .setNegativeButton("Keep", null)
                    .setPositiveButton("Undo", (dialog, which) -> {
                        NativeBlockPolicy.revertSiteChanges(this);
                        recreate();
                    })
                    .show());
            titleRow.addView(undo);
        }
        content.addView(titleRow);

        TextView note = Ui.text(this,
                "Additions save immediately. Removing a new site needs no wait; established "
                        + "sites require the active timeout. All removals happen at 05:00.",
                14, false, Ui.TEXT_SECONDARY);
        note.setPadding(0, dp(6), 0, dp(14));
        content.addView(note);

        LinearLayout addRow = new LinearLayout(this);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        siteInput = new EditText(this);
        siteInput.setHint("example.com or *.example.net");
        siteInput.setSingleLine(true);
        siteInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        addRow.addView(siteInput, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Button add = button("Add");
        add.setOnClickListener(view -> addSite());
        addRow.addView(add);
        content.addView(addRow);

        sitesList = new LinearLayout(this);
        sitesList.setOrientation(LinearLayout.VERTICAL);
        sitesList.setPadding(0, dp(18), 0, 0);
        content.addView(sitesList);
        renderSites();

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        setContentView(Ui.screenRoot(this, scroll, Ui.TAB_BLOCKS));
    }

    private void renderSites() {
        sitesList.removeAllViews();
        Set<String> storedSites = NativeBlockPolicy.getBlockedSites(this);
        Set<String> recentAdditions = NativeBlockPolicy.recentSiteAdditions(this);
        Set<String> allSites = new HashSet<>(storedSites);
        allSites.removeAll(pendingRemovalsAtOpen);
        allSites.addAll(selection);
        List<String> sites = new ArrayList<>(allSites);
        sites.sort((left, right) -> {
            boolean leftSelected = selection.contains(left);
            boolean rightSelected = selection.contains(right);
            if (leftSelected != rightSelected) {
                return leftSelected ? -1 : 1;
            }
            return left.compareToIgnoreCase(right);
        });
        if (sites.isEmpty()) {
            sitesList.addView(Ui.text(this, "No sites", 14, false, Ui.TEXT_SECONDARY));
            return;
        }
        for (String site : sites) {
            CheckBox checkBox = new CheckBox(this);
            boolean fresh = recentAdditions.contains(site) || !storedSites.contains(site);
            checkBox.setText(site + (fresh ? "  |  new" : ""));
            if (fresh) {
                checkBox.setTextColor(Ui.STATUS_GOOD);
                checkBox.setTypeface(checkBox.getTypeface(), android.graphics.Typeface.BOLD);
            }
            checkBox.setChecked(selection.contains(site));
            checkBox.setOnCheckedChangeListener((button, checked) -> {
                if (checked) {
                    selection.add(site);
                } else {
                    selection.remove(site);
                }
            });
            sitesList.addView(checkBox);
        }
    }

    private void addSite() {
        String site = NativeBlockPolicy.normalizeSitePattern(siteInput.getText().toString());
        if (site == null) {
            Toast.makeText(this, "Enter a valid site", Toast.LENGTH_SHORT).show();
            return;
        }
        selection.add(site);
        siteInput.setText("");
        renderSites();
    }

    private void saveChanges() {
        if (NativeBlockPolicy.prepareSiteSelection(this, selection)) {
            startActivity(new Intent(this, ActiveWaitActivity.class)
                    .putExtra(ActiveWaitActivity.EXTRA_MODE, NativeBlockPolicy.MODE_WEBSITES)
                    .putExtra(ActiveWaitActivity.EXTRA_BEGIN_WAIT, true)
                    .putExtra(ActiveWaitActivity.EXTRA_SAVE_SITE_CHANGES, true)
                    .putStringArrayListExtra(
                            ActiveWaitActivity.EXTRA_SELECTED_SITES,
                            new ArrayList<>(selection)
                    ));
        } else {
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
        }
        finish();
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        return button;
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }
}
