package io.github.chickenblocker.videovault;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int PICK_VIDEO = 1;
    private static final long TEST_ACCESS_MILLIS = 10 * 60_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refreshStatus;
    private TextView status;
    private Button browse;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TimedVideoProvider.videoRoot(this).mkdirs();

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        layout.setPadding(dp(24), dp(64), dp(24), dp(24));
        layout.setBackgroundColor(Color.rgb(20, 22, 27));

        TextView title = text("Timed Video Vault", 30, true, Color.WHITE);
        layout.addView(title);

        status = text("", 17, false, Color.LTGRAY);
        status.setPadding(0, dp(18), 0, dp(24));
        layout.addView(status);

        Button grant = button("Grant 10 minutes for testing");
        grant.setOnClickListener(view -> {
            TimedAccess.grant(this, TEST_ACCESS_MILLIS);
            refreshStatus();
        });
        layout.addView(grant, matchWidth());

        Button lock = button("Lock now");
        lock.setOnClickListener(view -> {
            TimedAccess.revoke(this);
            refreshStatus();
        });
        layout.addView(lock, matchWidth());

        browse = button("Choose protected video");
        browse.setOnClickListener(view -> openPicker());
        layout.addView(browse, matchWidth());

        TextView explanation = text(
                "Choose Timed Video Vault in the file picker's sidebar, then select a video. "
                        + "The provider stops serving VLC when the access window expires.",
                14,
                false,
                Color.GRAY
        );
        explanation.setPadding(0, dp(24), 0, dp(20));
        layout.addView(explanation);

        File root = TimedVideoProvider.videoRoot(this);
        layout.addView(text("Storage: " + root.getAbsolutePath(), 12, false, Color.DKGRAY));

        setContentView(layout);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresh);
        super.onPause();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_VIDEO || resultCode != RESULT_OK || data == null
                || data.getData() == null) {
            return;
        }
        Uri video = data.getData();
        Intent play = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(video, getContentResolver().getType(video))
                .setPackage("org.videolan.vlc")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(play);
        } catch (ActivityNotFoundException error) {
            Toast.makeText(this, "VLC is not installed", Toast.LENGTH_LONG).show();
        }
    }

    private void openPicker() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("video/*");
        startActivityForResult(picker, PICK_VIDEO);
    }

    private void refreshStatus() {
        handler.removeCallbacks(refresh);
        long remaining = TimedAccess.remainingMillis(this);
        browse.setEnabled(remaining > 0);
        if (remaining <= 0) {
            status.setText("Locked");
        } else {
            long totalSeconds = (remaining + 999) / 1000;
            status.setText(String.format(
                    Locale.ROOT,
                    "Unlocked for %02d:%02d",
                    totalSeconds / 60,
                    totalSeconds % 60
            ));
            handler.postDelayed(refresh, 1000);
        }
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        return button;
    }

    private TextView text(String value, int size, boolean bold, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) {
            text.setTypeface(text.getTypeface(), android.graphics.Typeface.BOLD);
        }
        return text;
    }

    private LinearLayout.LayoutParams matchWidth() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        params.topMargin = dp(8);
        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
