package org.local.attendancebridge;

import android.app.Activity;
import android.app.AppOpsManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.PowerManager;
import android.os.Process;
import android.provider.Settings;
import android.widget.Toast;

import java.lang.reflect.Method;

final class Permissions {
    private static final int MIUI_OP_AUTO_START = 10008;
    private static final int MIUI_OP_BACKGROUND_START = 10021;

    static boolean hasFineLocation(Context context) {
        return PlaceAlerts.hasFineLocation(context);
    }

    static boolean hasBackgroundLocation(Context context) {
        return PlaceAlerts.hasBackgroundLocation(context);
    }

    static boolean hasRecognition(Context context) {
        return SetupActivity.recognitionEnabled(context);
    }

    static boolean ignoresBatteryOptimizations(Context context) {
        PowerManager power = context.getSystemService(PowerManager.class);
        return power != null && power.isIgnoringBatteryOptimizations(context.getPackageName());
    }

    static Intent miuiPermEditorIntent(Context context) {
        return new Intent("miui.intent.action.APP_PERM_EDITOR")
            .putExtra("extra_pkgname", context.getPackageName());
    }

    static boolean isMiui(Context context) {
        return context.getPackageManager().resolveActivity(miuiPermEditorIntent(context), 0) != null;
    }

    static Boolean checkMiuiOp(Context context, int op) {
        AppOpsManager manager = context.getSystemService(AppOpsManager.class);
        if (manager == null) return null;
        try {
            Method method = AppOpsManager.class.getMethod("checkOpNoThrow", int.class, int.class, String.class);
            Object raw = method.invoke(manager, op, Process.myUid(), context.getPackageName());
            if (raw instanceof Integer) return ((Integer) raw) == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable ignored) { }
        return null;
    }

    static boolean hasBackgroundPopup(Context context) {
        if (!isMiui(context)) return true;
        Boolean result = checkMiuiOp(context, MIUI_OP_BACKGROUND_START);
        return result != null ? result.booleanValue()
            : context.getSharedPreferences("attendance", Context.MODE_PRIVATE).getBoolean("ackBgPopup", false);
    }

    static boolean hasAutoStart(Context context) {
        if (!isMiui(context)) return true;
        Boolean result = checkMiuiOp(context, MIUI_OP_AUTO_START);
        return result != null ? result.booleanValue()
            : context.getSharedPreferences("attendance", Context.MODE_PRIVATE).getBoolean("ackAutoStart", false);
    }

    static boolean needsLocation(Context context) {
        return PlaceAlerts.usesDepartureLocation(context) ||
            PlaceAlerts.load(context).stream().anyMatch(place -> place.arrival);
    }

    static int missingRequiredCount(Context context) {
        int missing = 0;
        if (needsLocation(context)) {
            if (!hasFineLocation(context)) missing++;
            if (!hasBackgroundLocation(context)) missing++;
        }
        if (!ignoresBatteryOptimizations(context)) missing++;
        if (isMiui(context)) {
            if (!hasBackgroundPopup(context)) missing++;
            if (!hasAutoStart(context)) missing++;
        }
        if (!hasRecognition(context)) missing++;
        return missing;
    }

    static Intent appDetailsIntent(Context context) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:" + context.getPackageName()));
    }

    static void openBatteryUnrestricted(Activity activity) {
        try {
            activity.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + activity.getPackageName())));
        } catch (ActivityNotFoundException | SecurityException error) {
            try {
                activity.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (ActivityNotFoundException | SecurityException ignored) {
                activity.startActivity(appDetailsIntent(activity));
            }
        }
    }

    static void openMiuiBgPopup(Activity activity) {
        if (checkMiuiOp(activity, MIUI_OP_BACKGROUND_START) == null) {
            activity.getSharedPreferences("attendance", Context.MODE_PRIVATE)
                .edit().putBoolean("ackBgPopup", true).apply();
        }
        Toast.makeText(activity, "请将「后台弹出界面」和「锁屏显示」设为始终允许，然后按返回", Toast.LENGTH_LONG).show();
        try {
            activity.startActivity(miuiPermEditorIntent(activity));
        } catch (ActivityNotFoundException | SecurityException error) {
            activity.startActivity(appDetailsIntent(activity));
        }
    }

    static void openAutoStart(Activity activity) {
        if (checkMiuiOp(activity, MIUI_OP_AUTO_START) == null) {
            activity.getSharedPreferences("attendance", Context.MODE_PRIVATE)
                .edit().putBoolean("ackAutoStart", true).apply();
        }
        Toast.makeText(activity, "请打开「自启动」开关（并将省电策略设为无限制），然后按返回", Toast.LENGTH_LONG).show();
        try {
            activity.startActivity(appDetailsIntent(activity));
        } catch (ActivityNotFoundException | SecurityException error) {
            activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }
}
