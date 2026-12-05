package io.github.chickenblocker.videovault;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;

final class TimedAccess {
    private static final String PREFERENCES = "timed_access";
    private static final String WALL_DEADLINE = "wall_deadline";
    private static final String ELAPSED_DEADLINE = "elapsed_deadline";
    private static final String BOOT_COUNT = "boot_count";

    private TimedAccess() {
    }

    static void grant(Context context, long durationMillis) {
        preferences(context).edit()
                .putLong(WALL_DEADLINE, System.currentTimeMillis() + durationMillis)
                .putLong(ELAPSED_DEADLINE, SystemClock.elapsedRealtime() + durationMillis)
                .putInt(BOOT_COUNT, bootCount(context))
                .apply();
    }

    static void revoke(Context context) {
        preferences(context).edit().clear().apply();
    }

    static long remainingMillis(Context context) {
        SharedPreferences preferences = preferences(context);
        if (preferences.getInt(BOOT_COUNT, -1) != bootCount(context)) {
            return 0;
        }
        long wallRemaining = preferences.getLong(WALL_DEADLINE, 0)
                - System.currentTimeMillis();
        long elapsedRemaining = preferences.getLong(ELAPSED_DEADLINE, 0)
                - SystemClock.elapsedRealtime();
        return Math.max(0, Math.min(wallRemaining, elapsedRemaining));
    }

    static boolean isActive(Context context) {
        return remainingMillis(context) > 0;
    }

    private static int bootCount(Context context) {
        return Settings.Global.getInt(
                context.getContentResolver(),
                Settings.Global.BOOT_COUNT,
                -1
        );
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE);
    }
}
