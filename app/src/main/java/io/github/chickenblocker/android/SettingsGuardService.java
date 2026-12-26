package io.github.chickenblocker.android;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class SettingsGuardService extends AccessibilityService {
    private static final String SETTINGS_PACKAGE = "com.android.settings";
    private static final String SETTINGS_INTELLIGENCE_PACKAGE =
            "com.android.settings.intelligence";
    private static final String PLAY_STORE_PACKAGE = "com.android.vending";
    private static final String PREFERENCES = "settings_guard";
    private static final String LAST_MATCH = "last_match";
    private static final long ACTION_DEBOUNCE_MILLIS = 750;
    private static final long CHANNEL_INSPECTION_DEBOUNCE_MILLIS = 250;
    private static final long PERMANENT_GUARD_SWEEP_MILLIS = 1000;
    private static final int MAX_SETTINGS_BACK_ACTIONS = 20;
    private static final long SETTINGS_BACK_DELAY_MILLIS = 100;
    private boolean settingsExitInProgress;
    private WindowManager protectionWindowManager;
    private View protectionOverlay;
    private long lastBlockedAppActionAt;
    private long lastTelegramInspectionAt;
    private long lastTelegramBackAt;
    private long lastWebsiteBackAt;
    private long lastPictureInPictureActionAt;
    private Set<String> browserPackages;
    private String lastWindowPackage;
    private boolean directPlayStoreLaunch;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean screenReceiverRegistered;
    private final BroadcastReceiver screenStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                hideProtectionOverlay();
                return;
            }
            handler.postDelayed(() -> {
                if (!isDeviceUnlocked()) {
                    hideProtectionOverlay();
                    return;
                }
                if (!settingsExitInProgress) {
                    inspectProtectedWindow();
                }
                enforceCurrentBlockedApp();
            }, 250);
        }
    };
    private final Runnable browserExpiryCheck = this::enforceCurrentBlockedApp;
    private final Runnable settingsExpiryCheck = this::inspectProtectedWindow;
    private final Runnable settingsContentCheck = this::inspectProtectedWindow;
    private final Runnable telegramExpiryCheck = this::inspectTelegramChannelWindow;
    private final Runnable permanentGuardSweep = new Runnable() {
        @Override
        public void run() {
            inspectPictureInPictureWindows();
            enforceCurrentBlockedApp();
            inspectProtectedWindow();
            handler.postDelayed(this, PERMANENT_GUARD_SWEEP_MILLIS);
        }
    };

    @Override
    protected void onServiceConnected() {
        if (!screenReceiverRegistered) {
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            filter.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenStateReceiver, filter);
            }
            screenReceiverRegistered = true;
        }
        handler.removeCallbacks(permanentGuardSweep);
        handler.post(permanentGuardSweep);
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        handler.removeCallbacks(settingsContentCheck);
        handler.postDelayed(settingsContentCheck, 300);
        if (event.getPackageName() == null) {
            return;
        }
        String packageName = event.getPackageName().toString();
        updatePlayStoreLaunchState(event, packageName);
        if (isProtectedAdbEvent(event, packageName)
                && !NativeBlockPolicy.isOneOffBypassActive(this)
                && !NativeBlockPolicy.isAdbEnabled(this)
                && !NativeBlockPolicy.hasAccess(this, NativeBlockPolicy.MODE_ADB_SETTINGS)) {
            requestSettingsWait("ADB and developer settings", NativeBlockPolicy.MODE_ADB_SETTINGS);
            return;
        }
        if (isProtectedAccessibilityEvent(event, packageName)
                && !NativeBlockPolicy.isOneOffBypassActive(this)
                && !NativeBlockPolicy.hasSettingsAccess(this)) {
            requestSettingsWait("Accessibility settings");
            return;
        }
        handler.removeCallbacks(browserExpiryCheck);
        handler.removeCallbacks(telegramExpiryCheck);
        inspectPictureInPictureWindows();
        String ruleMode = NativeBlockPolicy.modeForPackage(this, packageName);
        if (ruleMode != null) {
            long remaining = NativeBlockPolicy.remainingAccessMillis(this, ruleMode);
            if (NativeBlockPolicy.accessDurationMillis(this, ruleMode) == 0 || remaining <= 0) {
                handler.postDelayed(
                        () -> blockPackageIfForeground(packageName, ruleMode),
                        100
                );
                return;
            }
            handler.postDelayed(browserExpiryCheck, remaining + 50);
        }

        inspectProtectedWindow();
        inspectTelegramChannelWindow();
        inspectBrowserWindow();
    }

    private void updatePlayStoreLaunchState(AccessibilityEvent event, String packageName) {
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        if (PLAY_STORE_PACKAGE.equals(packageName)) {
            if (!PLAY_STORE_PACKAGE.equals(lastWindowPackage)) {
                directPlayStoreLaunch = false;
            }
            if (isPlayStoreLauncherActivity(event.getClassName())) {
                directPlayStoreLaunch = true;
            }
        } else {
            directPlayStoreLaunch = false;
        }
        lastWindowPackage = packageName;
    }

    private boolean isPlayStoreLauncherActivity(CharSequence className) {
        if (className == null) {
            return false;
        }
        String eventClassName = normalizedActivityName(className.toString());
        Intent launcherIntent = getPackageManager().getLaunchIntentForPackage(PLAY_STORE_PACKAGE);
        if (launcherIntent != null && launcherIntent.getComponent() != null
                && eventClassName.equals(normalizedActivityName(
                        launcherIntent.getComponent().getClassName()))) {
            return true;
        }

        Intent queryIntent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(PLAY_STORE_PACKAGE);
        for (ResolveInfo result : getPackageManager().queryIntentActivities(queryIntent, 0)) {
            if (result.activityInfo == null) {
                continue;
            }
            if (eventClassName.equals(normalizedActivityName(result.activityInfo.name))
                    || eventClassName.equals(normalizedActivityName(
                            result.activityInfo.targetActivity))) {
                return true;
            }
        }
        return false;
    }

    private String normalizedActivityName(String className) {
        if (className == null) {
            return "";
        }
        return className.startsWith(".") ? PLAY_STORE_PACKAGE + className : className;
    }

    private boolean shouldEnforcePackage(String packageName) {
        return !PLAY_STORE_PACKAGE.equals(packageName) || directPlayStoreLaunch;
    }

    private boolean isProtectedAccessibilityEvent(
            AccessibilityEvent event,
            String packageName
    ) {
        if (!SETTINGS_PACKAGE.equals(packageName)
                && !SETTINGS_INTELLIGENCE_PACKAGE.equals(packageName)) {
            return false;
        }
        CharSequence className = event.getClassName();
        if (className != null
                && className.toString().toLowerCase(Locale.ROOT)
                .contains("accessibilitysettingsactivity")) {
            return true;
        }
        for (CharSequence text : event.getText()) {
            if (text == null) {
                continue;
            }
            String normalized = text.toString().trim().toLowerCase(Locale.ROOT);
            if ("accessibility".equals(normalized)
                    || normalized.contains("chickenblocker blocker and settings guard")
                    || normalized.contains("chickenblocker settings guard")) {
                return true;
            }
        }
        return false;
    }

    private boolean isProtectedAdbEvent(AccessibilityEvent event, String packageName) {
        if (!SETTINGS_PACKAGE.equals(packageName)
                && !SETTINGS_INTELLIGENCE_PACKAGE.equals(packageName)) {
            return false;
        }
        for (CharSequence text : event.getText()) {
            if (text == null) {
                continue;
            }
            String normalized = text.toString().trim().toLowerCase(Locale.ROOT);
            if ("developer options".equals(normalized)
                    || "usb debugging".equals(normalized)
                    || "wireless debugging".equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    private void inspectProtectedWindow() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) {
            return;
        }

        String rootPackage = root.getPackageName().toString();
        if (!isSettingsSurface(rootPackage)) {
            return;
        }

        PageSnapshot page = PageSnapshot.from(root);
        if (SETTINGS_PACKAGE.equals(rootPackage) && page.matchesScreenTimeoutPage()) {
            blockCurrentPage("screen timeout settings");
            return;
        }
        if (NativeBlockPolicy.isOneOffBypassActive(this)) {
            return;
        }
        if (SETTINGS_PACKAGE.equals(rootPackage) && page.matchesAdbSettingsPage()) {
            if (NativeBlockPolicy.isAdbEnabled(this)) {
                return;
            }
            if (NativeBlockPolicy.hasAccess(this, NativeBlockPolicy.MODE_ADB_SETTINGS)) {
                handler.removeCallbacks(settingsExpiryCheck);
                handler.postDelayed(
                        settingsExpiryCheck,
                        NativeBlockPolicy.remainingAccessMillis(
                                this,
                                NativeBlockPolicy.MODE_ADB_SETTINGS
                        ) + 50
                );
                return;
            }
            requestSettingsWait("ADB and developer settings", NativeBlockPolicy.MODE_ADB_SETTINGS);
            return;
        }
        if (page.matchesAccessibilityTree()) {
            if (NativeBlockPolicy.hasSettingsAccess(this)) {
                return;
            }
            requestSettingsWait("Accessibility settings");
            return;
        }
        if (inspectPictureInPictureSettings(page)) {
            return;
        }
        if ((page.matchesAccessibilityPage("chickenblocker settings guard")
                || page.matchesAccessibilityPage("chickenblocker blocker and settings guard"))
                || page.matchesAccessibilityStopConfirmation("chickenblocker settings guard")
                || page.matchesAccessibilityStopConfirmation(
                        "chickenblocker blocker and settings guard"
                )
                || page.matchesAppInfoPage("chickenblocker")
                || page.matchesUninstallConfirmation("chickenblocker")) {
            if (NativeBlockPolicy.hasSettingsAccess(this)) {
                handler.removeCallbacks(settingsExpiryCheck);
                handler.postDelayed(
                        settingsExpiryCheck,
                        NativeBlockPolicy.remainingAccessMillis(
                                this,
                                NativeBlockPolicy.MODE_SETTINGS
                        ) + 50
                );
                return;
            }
            requestSettingsWait("ChickenBlocker protected settings");
        }
    }

    private boolean inspectPictureInPictureSettings(PageSnapshot page) {
        for (String packageName : PictureInPictureGuard.installedProtectedPackages(this)) {
            String appLabel = PictureInPictureGuard.appLabel(this, packageName);
            if (!page.matchesPictureInPicturePage(appLabel)) {
                continue;
            }
            if (page.hasCheckedSwitch()) {
                return true;
            }
            if (page.hasUncheckedSwitch()) {
                blockCurrentPage("picture-in-picture settings: " + appLabel);
                return true;
            }
        }
        return false;
    }

    private void inspectPictureInPictureWindows() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastPictureInPictureActionAt < ACTION_DEBOUNCE_MILLIS) {
            return;
        }
        for (AccessibilityWindowInfo window : getWindows()) {
            if (!window.isInPictureInPictureMode()) {
                continue;
            }
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || root.getPackageName() == null) {
                continue;
            }
            String packageName = root.getPackageName().toString();
            if (!PictureInPictureGuard.isProtectedPackage(this, packageName)) {
                continue;
            }
            lastPictureInPictureActionAt = now;
            preferences(this).edit()
                    .putString(LAST_MATCH, "picture-in-picture: "
                            + PictureInPictureGuard.appLabel(this, packageName))
                    .apply();
            root.performAction(AccessibilityNodeInfo.ACTION_DISMISS);
            handler.postDelayed(() -> openPictureInPictureBlocked(packageName), 150);
            return;
        }
    }

    private void openPictureInPictureBlocked(String packageName) {
        startActivity(new Intent(this, PictureInPictureBlockedActivity.class)
                .putExtra(PictureInPictureBlockedActivity.EXTRA_TARGET_PACKAGE, packageName)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    private void inspectTelegramChannelWindow() {
        if (NativeBlockPolicy.isOneOffBypassActive(this)
                || NativeBlockPolicy.isRulePaused(
                        this,
                        NativeBlockPolicy.MODE_TELEGRAM_CHANNELS
                )) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastTelegramInspectionAt < CHANNEL_INSPECTION_DEBOUNCE_MILLIS) {
            return;
        }
        lastTelegramInspectionAt = now;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) {
            return;
        }
        String rootPackage = root.getPackageName().toString();
        if (!NativeBlockPolicy.getPackages(this, NativeBlockPolicy.MODE_TELEGRAM_CHANNELS)
                .contains(rootPackage)) {
            return;
        }
        if (!PageSnapshot.from(root).matchesTelegramChannelPage()) {
            return;
        }
        long remaining = NativeBlockPolicy.remainingAccessMillis(
                this,
                NativeBlockPolicy.MODE_TELEGRAM_CHANNELS
        );
        if (remaining > 0) {
            handler.postDelayed(telegramExpiryCheck, remaining + 50);
            return;
        }
        backOutOfTelegramChannel(rootPackage);
    }

    private void backOutOfTelegramChannel(String packageName) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastTelegramBackAt < ACTION_DEBOUNCE_MILLIS) {
            return;
        }
        lastTelegramBackAt = now;
        preferences(this).edit().putString(LAST_MATCH, "telegram channel").apply();
        performGlobalAction(GLOBAL_ACTION_BACK);
        handler.postDelayed(
                () -> openActiveWait(NativeBlockPolicy.MODE_TELEGRAM_CHANNELS, packageName),
                200
        );
    }

    private void inspectBrowserWindow() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) {
            return;
        }
        String packageName = root.getPackageName().toString();
        if (!isBrowserPackage(packageName)) {
            return;
        }
        String matchedSite = findBlockedAddress(root);
        if (matchedSite == null) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastWebsiteBackAt < ACTION_DEBOUNCE_MILLIS) {
            return;
        }
        lastWebsiteBackAt = now;
        preferences(this).edit().putString(LAST_MATCH, "website: " + matchedSite).apply();
        performGlobalAction(GLOBAL_ACTION_BACK);
        handler.postDelayed(
                () -> openActiveWait(NativeBlockPolicy.MODE_WEBSITES, packageName),
                200
        );
    }

    private String findBlockedAddress(AccessibilityNodeInfo root) {
        ArrayDeque<AccessibilityNodeInfo> pending = new ArrayDeque<>();
        pending.add(root);
        while (!pending.isEmpty()) {
            AccessibilityNodeInfo node = pending.removeFirst();
            String viewId = node.getViewIdResourceName();
            boolean addressField = !isInsideWebContent(node) && (node.isEditable() || (viewId != null
                    && (viewId.toLowerCase(Locale.ROOT).contains("url")
                    || viewId.toLowerCase(Locale.ROOT).contains("address")
                    || viewId.toLowerCase(Locale.ROOT).contains("location"))));
            if (addressField) {
                String match = NativeBlockPolicy.blockedSiteForUrl(
                        this,
                        node.getText() == null ? null : node.getText().toString()
                );
                if (match != null) {
                    return match;
                }
            }
            for (int index = 0; index < node.getChildCount(); index++) {
                AccessibilityNodeInfo child = node.getChild(index);
                if (child != null) {
                    pending.addLast(child);
                }
            }
        }
        return null;
    }

    private boolean isInsideWebContent(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo parent = node.getParent();
        while (parent != null) {
            CharSequence className = parent.getClassName();
            if (className != null
                    && className.toString().toLowerCase(Locale.ROOT).contains("webview")) {
                return true;
            }
            parent = parent.getParent();
        }
        return false;
    }

    private boolean isBrowserPackage(String packageName) {
        if (browserPackages().contains(packageName)) {
            return true;
        }
        Intent webIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(packageName);
        if (!getPackageManager().queryIntentActivities(webIntent, 0).isEmpty()) {
            browserPackages.add(packageName);
            return true;
        }
        return false;
    }

    private Set<String> browserPackages() {
        if (browserPackages != null) {
            return browserPackages;
        }
        browserPackages = new HashSet<>();
        Intent webIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        for (ResolveInfo result : getPackageManager().queryIntentActivities(webIntent, 0)) {
            if (result.activityInfo != null) {
                browserPackages.add(result.activityInfo.packageName);
            }
        }
        return browserPackages;
    }

    private void blockPackage(String packageName, String mode) {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - lastBlockedAppActionAt < ACTION_DEBOUNCE_MILLIS) {
            return;
        }
        lastBlockedAppActionAt = now;
        // Do not interrupt the launcher's Home transition with the blocked screen.
        openActiveWait(mode, packageName);
    }

    private void blockPackageIfForeground(String packageName, String mode) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null
                || !packageName.contentEquals(root.getPackageName())
                || !shouldEnforcePackage(packageName)) {
            return;
        }
        String activeMode = NativeBlockPolicy.modeForPackage(this, packageName);
        if (mode.equals(activeMode) && !NativeBlockPolicy.hasAccess(this, mode)) {
            blockPackage(packageName, mode);
        }
    }

    private void enforceCurrentBlockedApp() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) {
            return;
        }
        String packageName = root.getPackageName().toString();
        String mode = NativeBlockPolicy.modeForPackage(this, packageName);
        if (mode != null && shouldEnforcePackage(packageName)
                && !NativeBlockPolicy.hasAccess(this, mode)) {
            blockPackage(packageName, mode);
        }
    }

    private boolean isSettingsSurface(String packageName) {
        return SETTINGS_PACKAGE.equals(packageName)
                || SETTINGS_INTELLIGENCE_PACKAGE.equals(packageName)
                || "com.miui.securitycenter".equals(packageName)
                || "com.android.permissioncontroller".equals(packageName)
                || "com.google.android.permissioncontroller".equals(packageName)
                || packageName.contains("packageinstaller");
    }

    private void requestSettingsWait(String matchedRule) {
        requestSettingsWait(matchedRule, NativeBlockPolicy.MODE_SETTINGS);
    }

    private void requestSettingsWait(String matchedRule, String mode) {
        blockCurrentPage(
                matchedRule,
                () -> openActiveWait(mode, null)
        );
    }

    private void openActiveWait(String mode, String targetPackage) {
        if (NativeBlockPolicy.isOneOffBypassActive(this)) {
            return;
        }
        Intent intent = new Intent(this, ActiveWaitActivity.class)
                .putExtra(ActiveWaitActivity.EXTRA_MODE, mode)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (targetPackage != null) {
            intent.putExtra(ActiveWaitActivity.EXTRA_TARGET_PACKAGE, targetPackage);
        }
        startActivity(intent);
    }

    private boolean blockCurrentPage(String matchedRule) {
        return blockCurrentPage(matchedRule, null);
    }

    private boolean blockCurrentPage(String matchedRule, Runnable afterExit) {
        showProtectionOverlay();
        if (settingsExitInProgress) {
            return false;
        }
        settingsExitInProgress = true;
        preferences(this).edit().putString(LAST_MATCH, matchedRule).apply();
        unwindSettingsTask(0, afterExit);
        return true;
    }

    private void unwindSettingsTask(int backActions, Runnable afterExit) {
        if (!isDeviceUnlocked()) {
            hideProtectionOverlay();
            handler.postDelayed(
                    () -> unwindSettingsTask(backActions, afterExit),
                    250
            );
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null || root.getPackageName() == null) {
            handler.postDelayed(
                    () -> unwindSettingsTask(backActions, afterExit),
                    SETTINGS_BACK_DELAY_MILLIS
            );
            return;
        }
        String rootPackage = root.getPackageName().toString();
        boolean settingsActive = isSettingsSurface(rootPackage);
        if (settingsActive) {
            performGlobalAction(GLOBAL_ACTION_BACK);
            int nextBackActions = (backActions + 1) % MAX_SETTINGS_BACK_ACTIONS;
            handler.postDelayed(
                    () -> unwindSettingsTask(nextBackActions, afterExit),
                    nextBackActions == 0 ? 500 : SETTINGS_BACK_DELAY_MILLIS
            );
            return;
        }
        if (!isScreenReady(rootPackage)) {
            handler.postDelayed(
                    () -> unwindSettingsTask(backActions, afterExit),
                    250
            );
            return;
        }
        settingsExitInProgress = false;
        hideProtectionOverlay();
        if (afterExit != null) {
            afterExit.run();
        }
    }

    private void showProtectionOverlay() {
        if (protectionOverlay != null || !isDeviceUnlocked()) {
            return;
        }
        protectionWindowManager = getSystemService(WindowManager.class);
        if (protectionWindowManager == null) {
            return;
        }

        LinearLayout overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.CENTER);
        overlay.setPadding(48, 48, 48, 48);
        overlay.setBackgroundColor(Color.rgb(17, 20, 26));
        overlay.setClickable(true);
        overlay.setOnTouchListener((view, event) -> true);

        TextView heading = new TextView(this);
        heading.setText("PROTECTED SETTINGS");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(24);
        heading.setGravity(Gravity.CENTER);
        overlay.addView(heading);

        TextView message = new TextView(this);
        message.setText("Closing this Settings page...");
        message.setTextColor(Color.LTGRAY);
        message.setTextSize(16);
        message.setGravity(Gravity.CENTER);
        message.setPadding(0, 20, 0, 0);
        overlay.addView(message);

        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.OPAQUE
        );
        params.gravity = Gravity.TOP | Gravity.START;
        protectionWindowManager.addView(overlay, params);
        protectionOverlay = overlay;
    }

    private void hideProtectionOverlay() {
        if (protectionOverlay == null || protectionWindowManager == null) {
            return;
        }
        protectionWindowManager.removeView(protectionOverlay);
        protectionOverlay = null;
    }

    private boolean isScreenReady(String rootPackage) {
        return isDeviceUnlocked() && !"com.android.systemui".equals(rootPackage);
    }

    private boolean isDeviceUnlocked() {
        PowerManager powerManager = getSystemService(PowerManager.class);
        KeyguardManager keyguardManager = getSystemService(KeyguardManager.class);
        return powerManager != null
                && powerManager.isInteractive()
                && keyguardManager != null
                && !keyguardManager.isKeyguardLocked();
    }

    @Override
    public void onInterrupt() {
        // Android calls this when feedback is interrupted; the next event resumes matching.
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(browserExpiryCheck);
        handler.removeCallbacks(settingsExpiryCheck);
        handler.removeCallbacks(settingsContentCheck);
        handler.removeCallbacks(telegramExpiryCheck);
        handler.removeCallbacks(permanentGuardSweep);
        hideProtectionOverlay();
        if (screenReceiverRegistered) {
            unregisterReceiver(screenStateReceiver);
            screenReceiverRegistered = false;
        }
        super.onDestroy();
    }

    static boolean isServiceEnabled(Context context) {
        AccessibilityManager manager = context.getSystemService(AccessibilityManager.class);
        if (manager == null) {
            return false;
        }
        ComponentName expected = new ComponentName(context, SettingsGuardService.class);
        List<AccessibilityServiceInfo> enabled = manager.getEnabledAccessibilityServiceList(
                AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        );
        for (AccessibilityServiceInfo info : enabled) {
            if (info.getResolveInfo() == null || info.getResolveInfo().serviceInfo == null) {
                continue;
            }
            ComponentName actual = new ComponentName(
                    info.getResolveInfo().serviceInfo.packageName,
                    info.getResolveInfo().serviceInfo.name
            );
            if (expected.equals(actual)) {
                return true;
            }
        }
        return false;
    }

    static String lastMatch(Context context) {
        return preferences(context).getString(LAST_MATCH, "None yet");
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    private static final class PageSnapshot {
        private static final java.util.regex.Pattern SUBSCRIBERS_PATTERN =
                java.util.regex.Pattern.compile(
                        "[0-9.,\\s]+(тыс\\.?\\s*)?[km]?\\s*(subscribers?|подписчик[а-я]*)"
                );

        private final Set<String> texts = new HashSet<>();
        private final Set<String> viewIds = new HashSet<>();
        private boolean checkedControl;
        private boolean checkedSwitch;
        private boolean uncheckedSwitch;

        static PageSnapshot from(AccessibilityNodeInfo root) {
            PageSnapshot snapshot = new PageSnapshot();
            ArrayDeque<AccessibilityNodeInfo> pending = new ArrayDeque<>();
            pending.add(root);
            while (!pending.isEmpty()) {
                AccessibilityNodeInfo node = pending.removeFirst();
                snapshot.addText(node.getText());
                snapshot.addText(node.getContentDescription());
                if (node.getViewIdResourceName() != null) {
                    snapshot.viewIds.add(node.getViewIdResourceName().toLowerCase(Locale.ROOT));
                }
                CharSequence className = node.getClassName();
                if (node.isCheckable()) {
                    if (node.isChecked()) {
                        snapshot.checkedControl = true;
                    }
                    if (className != null
                            && className.toString().toLowerCase(Locale.ROOT).contains("switch")) {
                        if (node.isChecked()) {
                            snapshot.checkedSwitch = true;
                        } else {
                            snapshot.uncheckedSwitch = true;
                        }
                    }
                }
                for (int index = 0; index < node.getChildCount(); index++) {
                    AccessibilityNodeInfo child = node.getChild(index);
                    if (child != null) {
                        pending.addLast(child);
                    }
                }
            }
            return snapshot;
        }

        boolean matchesAppInfoPage(String targetLabel) {
            return hasText(targetLabel)
                    && (hasText("force stop") || hasText("uninstall") || hasText("disable"))
                    && (hasText("permissions") || hasText("storage & cache") || hasText("open"));
        }

        boolean matchesUninstallConfirmation(String targetLabel) {
            return hasText(targetLabel)
                    && hasTextContaining("uninstall")
                    && (hasTextContaining("do you want") || hasText("cancel"));
        }

        boolean matchesAccessibilityPage(String targetLabel) {
            return hasText(targetLabel)
                    && ((hasText("use " + targetLabel) && hasSwitch())
                    || (hasText("accessibility") && checkedControl));
        }

        boolean matchesAccessibilityTree() {
            return hasText("accessibility")
                    && (hasText("downloaded services")
                    || hasText("more downloaded services")
                    || hasText("chickenblocker blocker and settings guard")
                    || hasText("chickenblocker settings guard"));
        }

        boolean matchesAccessibilityStopConfirmation(String targetLabel) {
            return hasText("stop " + targetLabel + "?")
                    && hasText("cancel")
                    && hasText("ok");
        }

        boolean matchesTelegramChannelPage() {
            return hasSubscribersCount() || (hasText("gift") && hasText("search"));
        }

        boolean matchesPictureInPicturePage(String appLabel) {
            return matchesAppLabel(appLabel)
                    && (hasTextContaining("picture-in-picture")
                    || hasTextContaining("picture in picture"))
                    && hasSwitch();
        }

        boolean matchesScreenTimeoutPage() {
            return hasText("screen timeout")
                    && hasText("15 seconds")
                    && hasText("30 seconds")
                    && hasText("1 minute");
        }

        boolean matchesAdbSettingsPage() {
            return hasText("developer options")
                    || hasText("usb debugging")
                    || hasText("wireless debugging");
        }

        private boolean matchesAppLabel(String appLabel) {
            String expected = appLabel.trim().toLowerCase(Locale.ROOT);
            for (String text : texts) {
                if (text.length() >= 3
                        && (text.equals(expected)
                        || text.contains(expected)
                        || expected.contains(text))) {
                    return true;
                }
            }
            return false;
        }

        boolean hasCheckedSwitch() {
            return checkedSwitch;
        }

        boolean hasUncheckedSwitch() {
            return uncheckedSwitch;
        }

        private boolean hasSubscribersCount() {
            for (String text : texts) {
                if (SUBSCRIBERS_PATTERN.matcher(text).matches()) {
                    return true;
                }
            }
            return false;
        }

        private void addText(CharSequence value) {
            if (value != null) {
                String normalized = value.toString().trim().toLowerCase(Locale.ROOT);
                if (!normalized.isEmpty()) {
                    texts.add(normalized);
                }
            }
        }

        private boolean hasText(String expected) {
            return texts.contains(expected);
        }

        private boolean hasTextContaining(String expected) {
            for (String text : texts) {
                if (text.contains(expected)) {
                    return true;
                }
            }
            return false;
        }

        private boolean hasSwitch() {
            if (checkedSwitch || uncheckedSwitch) {
                return true;
            }
            for (String viewId : viewIds) {
                if (viewId.endsWith(":id/switchwidget")
                        || viewId.endsWith(":id/switch_widget")
                        || viewId.endsWith(":id/switch_bar")) {
                    return true;
                }
            }
            return false;
        }
    }
}
