package com.bd7msl.mmdvmphone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** 前台服务：保证锁屏/切后台时 MMDVMHost 不被回收 */
public class HostService extends Service implements HostCore.Sink {

    public static final String ACTION_START = "com.bd7msl.mmdvmphone.START";
    public static final String ACTION_STOP  = "com.bd7msl.mmdvmphone.STOP";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_BT   = "bt";
    public static final String EXTRA_USB  = "usb";

    private static final String CHANNEL_ID = "mmdvm_host";
    private static final int NOTI_ID = 2001;

    /** 桥接需要的服务类型：蓝牙/USB 是外设链路，同时有持续的 DMR 网络收发 */
    static final int FG_TYPES =
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
          | ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;

    private NotificationManager nm;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    /** 锁屏/息屏时保持 CPU 与 Wi-Fi 唤醒，否则桥接线程被挂起会丢话音帧 */
    private void acquireLocks() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mmdvm:host");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire();
        } catch (Throwable ignored) { }
        try {
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                // WIFI_MODE_FULL_HIGH_PERF 其实只写到 WifiLock 的 legacy 字段里，
                // 真正避免省电策略降频的是 WIFI_MODE_FULL_LOW_LATENCY（API 29+）。
                // 只用 HIGH_PERF 在部分机型上会退化成普通锁，锁屏后 Wi-Fi 停顿 → 丢帧。
                int mode;
                if (Build.VERSION.SDK_INT >= 29) mode = WifiManager.WIFI_MODE_FULL_LOW_LATENCY;
                else mode = WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, "mmdvm:wifi");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) wifiLock.acquire();
        } catch (Throwable ignored) { }
    }

    private void releaseLocks() {
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignored) { }
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Throwable ignored) { }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "MMDVM 主机",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        HostCore.addSink(this);
        HostCore.loadStats(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_STOP.equals(intent.getAction())) {
            HostCore.stop();
            releaseLocks();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        // Android 14（API 34）起必须带服务类型启动，否则抛
        // MissingForegroundServiceTypeException；targetSdk 已提到 34，这条是硬要求。
        // API 29~33 带类型也可以（只是被忽略），API 28 及以下没有这个重载。
        Notification n = buildNotification("正在启动…", false);
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(NOTI_ID, n);
        } else {
            // API 34 起 startForeground 会逐个校验类型的前置条件：connectedDevice 要求
            // 已经有蓝牙/USB 授权（用户在「未接硬件」模式下点启动就没有），dataSync 没有这个前置。
            // 所以按「最全 → 只 dataSync → 只 connectedDevice」逐个试，任一成功即可，
            // 全失败才停服，别让界面停在「正在启动」。
            int[] types = new int[]{
                    FG_TYPES,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE};
            Throwable last = null;
            boolean ok = false;
            for (int i = 0; i < types.length; i++) {
                try {
                    startForeground(NOTI_ID, n, types[i]);
                    ok = true;
                    break;
                } catch (Throwable t) {
                    last = t;
                }
            }
            if (!ok) {
                HostCore.log("前台服务启动失败："
                        + (last == null ? "未知" : last.getClass().getSimpleName() + " " + last.getMessage())
                        + "（机型的 FOREGROUND_SERVICE 类型全被拒）");
                HostCore.stop();
                releaseLocks();
                stopSelf();
                return START_NOT_STICKY;
            }
        }

        acquireLocks();

        String mode = intent.getStringExtra(EXTRA_MODE);
        if (mode != null) {
            HostCore.start(this, mode, intent.getStringExtra(EXTRA_BT), intent.getStringExtra(EXTRA_USB));
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String text, boolean running) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(this, HostService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        b.setContentTitle("MMDVM 手机主机")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setOngoing(running)
                .setContentIntent(pi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPi);
        return b.build();
    }

    @Override
    public void onLog(String line) { }

    @Override
    public void onStatus(String text, boolean isRunning) {
        try {
            nm.notify(NOTI_ID, buildNotification(text, isRunning));
        } catch (Throwable ignored) { }
    }

    @Override
    public void onDestroy() {
        HostCore.removeSink(this);
        HostCore.stop();
        releaseLocks();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}