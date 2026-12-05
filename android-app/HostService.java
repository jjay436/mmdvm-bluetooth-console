package com.bd7msl.mmdvmphone;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/** 前台服务：保证锁屏/切后台时 MMDVMHost 不被回收 */
public class HostService extends Service implements HostCore.Sink {

    public static final String ACTION_START = "com.bd7msl.mmdvmphone.START";
    public static final String ACTION_STOP  = "com.bd7msl.mmdvmphone.STOP";
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_BT   = "bt";
    public static final String EXTRA_USB  = "usb";

    private static final String CHANNEL_ID = "mmdvm_host";
    private static final int NOTI_ID = 2001;

    private NotificationManager nm;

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
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        if (ACTION_STOP.equals(intent.getAction())) {
            HostCore.stop();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        startForeground(NOTI_ID, buildNotification("正在启动…", false));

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
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}