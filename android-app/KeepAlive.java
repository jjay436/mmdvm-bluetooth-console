package com.bd7msl.mmdvmphone;

import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * 后台保活：首次启动向导用到的状态判断与系统页跳转。
 *
 * 说明（也是界面上要讲清楚的一句）：省电策略、自启动这几项系统没有公开的读/写接口，
 * 应用既改不了也读不准，只能「跳过去让用户点一下 + 回来做一次近似判断」。
 * 真正能自动判断的只有：是否已忽略电池优化、通知是否开着。
 */
public final class KeepAlive {

    private KeepAlive() { }

    public static final int STATE_UNKNOWN = -1;
    public static final int STATE_OFF = 0;
    public static final int STATE_ON = 1;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("keepalive", Context.MODE_PRIVATE);
    }

    // ---------- 向导是否已完成 ----------
    public static boolean guideDone(Context c) {
        return prefs(c).getBoolean("guide_done", false);
    }

    public static void setGuideDone(Context c, boolean v) {
        prefs(c).edit().putBoolean("guide_done", v).apply();
    }

    // ---------- 状态判断 ----------
    /** 是否已忽略电池优化。MIUI 把应用设成「无限制」时通常也会进这份名单，用它做近似判断 */
    public static boolean batteryUnrestricted(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable e) {
            return false;
        }
    }

    public static boolean notifEnabled(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.areNotificationsEnabled();
        } catch (Throwable e) {
            return true;
        }
    }

    /** MIUI 自启动：没有公开接口，用 AppOps 的 android:auto_start 近似判断；读不到返回 UNKNOWN */
    public static int autoStartState(Context c) {
        try {
            AppOpsManager am = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            java.lang.reflect.Method m = AppOpsManager.class.getMethod(
                    "checkOpNoThrow", String.class, int.class, String.class);
            Object r = m.invoke(am, "android:auto_start", android.os.Process.myUid(), c.getPackageName());
            int mode = (Integer) r;
            return mode == AppOpsManager.MODE_ALLOWED ? STATE_ON : STATE_OFF;
        } catch (Throwable e) {
            return STATE_UNKNOWN;
        }
    }

    /** 一行摘要：给主界面常驻提示用 */
    public static boolean allGood(Context c) {
        return batteryUnrestricted(c) && notifEnabled(c);
    }

    // ---------- 跳转 ----------
    private static boolean go(Context c, Intent i) {
        try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** 应用详情页（省电策略、自启动一般都在这个入口的下一层） */
    public static void openAppDetail(Context c) {
        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        i.setData(Uri.parse("package:" + c.getPackageName()));
        if (!go(c, i)) go(c, new Intent(Settings.ACTION_SETTINGS));
    }

    /** 省电策略：先试「忽略电池优化」的系统弹窗，不行就跳应用详情 */
    public static void openBatteryPage(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + c.getPackageName()));
            if (go(c, i)) return;
        } catch (Throwable ignored) { }
        // MIUI 的省电策略页
        Intent mi = new Intent();
        mi.setComponent(new ComponentName("com.miui.powerkeeper",
                "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"));
        mi.putExtra("package_name", c.getPackageName());
        mi.putExtra("package_label", "MMDVM 手机主机");
        if (go(c, mi)) return;
        openAppDetail(c);
    }

    /** 自启动管理（MIUI 安全中心） */
    public static void openAutoStartPage(Context c) {
        String[][] comps = new String[][] {
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
        };
        for (String[] p : comps) {
            if (go(c, new Intent().setComponent(new ComponentName(p[0], p[1])))) return;
        }
        openAppDetail(c);
    }

    /** 通知设置 */
    public static void openNotifPage(Context c) {
        Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
        i.putExtra(Settings.EXTRA_APP_PACKAGE, c.getPackageName());
        if (!go(c, i)) openAppDetail(c);
    }
}
