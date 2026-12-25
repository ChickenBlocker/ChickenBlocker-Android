package io.github.chickenblocker.guardian;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.UserManager;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class PolicyController {
    static final String RUNTIME_PACKAGE = "io.github.chickenblocker.android";

    static final String UNINSTALL_GUARDIAN = "uninstall_guardian";
    static final String UNINSTALL_RUNTIME = "uninstall_runtime";
    static final String USER_CONTROL = "user_control";
    static final String APPS_CONTROL = "apps_control";
    static final String SAFE_BOOT = "safe_boot";
    static final String ADD_USER = "add_user";
    static final String REMOVE_USER = "remove_user";
    static final String USER_SWITCH = "user_switch";
    static final String DATE_TIME = "date_time";
    static final String MAXIMUM_LOCK = "maximum_lock";
    static final String DEBUGGING = "debugging";
    static final String UNKNOWN_SOURCES = "unknown_sources";

    static final List<String> POLICY_IDS = Arrays.asList(
            UNINSTALL_GUARDIAN,
            UNINSTALL_RUNTIME,
            USER_CONTROL,
            APPS_CONTROL,
            SAFE_BOOT,
            ADD_USER,
            REMOVE_USER,
            USER_SWITCH,
            DATE_TIME,
            MAXIMUM_LOCK,
            DEBUGGING,
            UNKNOWN_SOURCES
    );

    private static final long MAXIMUM_LOCK_MILLIS = 15_000L;
    private static final String PREFERENCES = "selected_policies";

    private final Context context;
    private final DevicePolicyManager dpm;
    private final ComponentName admin;
    private final SharedPreferences preferences;

    PolicyController(Context context) {
        this.context = context.getApplicationContext();
        this.dpm = context.getSystemService(DevicePolicyManager.class);
        this.admin = new ComponentName(context, AdminReceiver.class);
        Context storage = context.createDeviceProtectedStorageContext();
        this.preferences = storage.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }

    boolean isDeviceOwner() {
        return dpm.isDeviceOwnerApp(context.getPackageName());
    }

    boolean isSupported(String id) {
        return !USER_CONTROL.equals(id) || Build.VERSION.SDK_INT >= Build.VERSION_CODES.R;
    }

    boolean isSelected(String id) {
        return preferences.getBoolean(id, false);
    }

    boolean isApplied(String id) {
        if (!isDeviceOwner() || !isSupported(id)) {
            return false;
        }
        switch (id) {
            case UNINSTALL_GUARDIAN:
                return dpm.isUninstallBlocked(admin, context.getPackageName());
            case UNINSTALL_RUNTIME:
                return dpm.isUninstallBlocked(admin, RUNTIME_PACKAGE);
            case USER_CONTROL:
                List<String> disabled = dpm.getUserControlDisabledPackages(admin);
                return disabled != null
                        && disabled.contains(context.getPackageName())
                        && disabled.contains(RUNTIME_PACKAGE);
            case APPS_CONTROL:
                return hasRestriction(UserManager.DISALLOW_APPS_CONTROL);
            case SAFE_BOOT:
                return hasRestriction(UserManager.DISALLOW_SAFE_BOOT);
            case ADD_USER:
                return hasRestriction(UserManager.DISALLOW_ADD_USER);
            case REMOVE_USER:
                return hasRestriction(UserManager.DISALLOW_REMOVE_USER);
            case USER_SWITCH:
                return hasRestriction(UserManager.DISALLOW_USER_SWITCH);
            case DATE_TIME:
                return hasRestriction(UserManager.DISALLOW_CONFIG_DATE_TIME)
                        && Settings.Global.getInt(
                                context.getContentResolver(), Settings.Global.AUTO_TIME, 0) == 1
                        && Settings.Global.getInt(
                                context.getContentResolver(), Settings.Global.AUTO_TIME_ZONE, 0) == 1;
            case MAXIMUM_LOCK:
                long maximum = dpm.getMaximumTimeToLock(admin);
                return maximum > 0 && maximum <= MAXIMUM_LOCK_MILLIS;
            case DEBUGGING:
                return hasRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES);
            case UNKNOWN_SOURCES:
                return hasRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY);
            default:
                throw new IllegalArgumentException("Unknown policy: " + id);
        }
    }

    void setSelected(String id, boolean enabled) {
        requireOwner();
        apply(id, enabled);
        preferences.edit().putBoolean(id, enabled).apply();
    }

    void reconcileSelectedPolicies() {
        requireOwner();
        for (String id : POLICY_IDS) {
            if (isSupported(id) && isSelected(id)) {
                apply(id, true);
            }
        }
    }

    @SuppressWarnings("deprecation")
    void removeDeviceOwnerForCanary() {
        if (!isDeviceOwner()) {
            return;
        }
        for (int index = POLICY_IDS.size() - 1; index >= 0; index--) {
            String id = POLICY_IDS.get(index);
            if (isSupported(id)) {
                apply(id, false);
            }
        }
        preferences.edit().clear().commit();
        dpm.clearDeviceOwnerApp(context.getPackageName());
    }

    String label(String id) {
        switch (id) {
            case UNINSTALL_GUARDIAN:
                return "Guardian uninstall blocked";
            case UNINSTALL_RUNTIME:
                return "Runtime uninstall blocked";
            case USER_CONTROL:
                return "Guardian/runtime user control disabled";
            case APPS_CONTROL:
                return "Application controls restricted";
            case SAFE_BOOT:
                return "Safe boot restricted";
            case ADD_USER:
                return "Adding users restricted";
            case REMOVE_USER:
                return "Removing users restricted";
            case USER_SWITCH:
                return "User switching restricted";
            case DATE_TIME:
                return "Automatic date/time protected";
            case MAXIMUM_LOCK:
                return "Maximum time to lock: 15 seconds";
            case DEBUGGING:
                return "Debugging restricted (disconnects ADB)";
            case UNKNOWN_SOURCES:
                return "Unknown-source installation restricted";
            default:
                return id;
        }
    }

    private void apply(String id, boolean enabled) {
        switch (id) {
            case UNINSTALL_GUARDIAN:
                dpm.setUninstallBlocked(admin, context.getPackageName(), enabled);
                return;
            case UNINSTALL_RUNTIME:
                dpm.setUninstallBlocked(admin, RUNTIME_PACKAGE, enabled);
                return;
            case USER_CONTROL:
                setUserControlDisabled(enabled);
                return;
            case APPS_CONTROL:
                setRestriction(UserManager.DISALLOW_APPS_CONTROL, enabled);
                return;
            case SAFE_BOOT:
                setRestriction(UserManager.DISALLOW_SAFE_BOOT, enabled);
                return;
            case ADD_USER:
                setRestriction(UserManager.DISALLOW_ADD_USER, enabled);
                return;
            case REMOVE_USER:
                setRestriction(UserManager.DISALLOW_REMOVE_USER, enabled);
                return;
            case USER_SWITCH:
                setRestriction(UserManager.DISALLOW_USER_SWITCH, enabled);
                return;
            case DATE_TIME:
                if (enabled) {
                    enableAutomaticTime();
                    setRestriction(UserManager.DISALLOW_CONFIG_DATE_TIME, true);
                } else {
                    setRestriction(UserManager.DISALLOW_CONFIG_DATE_TIME, false);
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        dpm.setAutoTimeRequired(admin, false);
                    }
                }
                return;
            case MAXIMUM_LOCK:
                dpm.setMaximumTimeToLock(admin, enabled ? MAXIMUM_LOCK_MILLIS : 0L);
                return;
            case DEBUGGING:
                setRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES, enabled);
                return;
            case UNKNOWN_SOURCES:
                setRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY, enabled);
                return;
            default:
                throw new IllegalArgumentException("Unknown policy: " + id);
        }
    }

    private void setUserControlDisabled(boolean enabled) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw new UnsupportedOperationException("Requires Android 11 or newer");
        }
        List<String> packages = dpm.getUserControlDisabledPackages(admin);
        ArrayList<String> updated = packages == null
                ? new ArrayList<>() : new ArrayList<>(packages);
        if (enabled) {
            addIfMissing(updated, context.getPackageName());
            addIfMissing(updated, RUNTIME_PACKAGE);
        } else {
            updated.remove(context.getPackageName());
            updated.remove(RUNTIME_PACKAGE);
        }
        dpm.setUserControlDisabledPackages(admin, updated);
    }

    @SuppressWarnings("deprecation")
    private void enableAutomaticTime() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            dpm.setAutoTimeEnabled(admin, true);
            dpm.setAutoTimeZoneEnabled(admin, true);
        } else {
            dpm.setAutoTimeRequired(admin, true);
        }
    }

    private void addIfMissing(List<String> packages, String packageName) {
        if (!packages.contains(packageName)) {
            packages.add(packageName);
        }
    }

    private boolean hasRestriction(String restriction) {
        return dpm.getUserRestrictions(admin).getBoolean(restriction);
    }

    private void setRestriction(String restriction, boolean enabled) {
        if (enabled) {
            dpm.addUserRestriction(admin, restriction);
        } else {
            dpm.clearUserRestriction(admin, restriction);
        }
    }

    private void requireOwner() {
        if (!isDeviceOwner()) {
            throw new IllegalStateException("Guardian is not the Device Owner");
        }
    }
}
