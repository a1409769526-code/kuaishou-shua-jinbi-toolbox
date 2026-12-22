package com.qlks.helper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

/**
 * 前台保活服务：界面开着、或者正在跑任务时挂一条常驻通知，让系统别把本 App 清掉。
 * 原因：本 App 一被系统杀掉，无障碍服务就跟着没了，下次打开会显示「未开启」、
 * 而且点不动屏幕；去系统设置页修无障碍时被杀掉，回来还会显示「开关开着但没连上」。
 */
public class KeepAlive extends Service {

    public static final int NID = 20261127;
    public static final String CH = "qlks_run";
    private static volatile boolean running = false;

    // v11.64：无障碍自愈 —— 系统把服务标「出现故障」或 binder 断开时，这里每 15 秒体检一次，
    // 发现 AutoService 没连上就自己把开关重挂一遍（关→开），不用人再跑系统设置页。
    private final Handler healH = new Handler(Looper.getMainLooper());
    private long lastHealAt = 0;
    private boolean wasDown = false;
    private final Runnable healTask = new Runnable() {
        @Override public void run() {
            // v11.70：用户把本 App 从最近任务划掉后，有的 ROM 不回调 onTaskRemoved（vivo 实测），
            // 这里每 15 秒核对一次「自己的任务还在不在」：任务没了 = 用户真的关了 → 全停。
            try {
                if (MainActivity.OPENED) {
                    android.app.ActivityManager am0 =
                            (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
                    java.util.List<android.app.ActivityManager.AppTask> ts =
                            am0 == null ? null : am0.getAppTasks();
                    if (ts == null || ts.isEmpty()) {
                        Logs.add("[停止] 最近任务里已经没有本 App（被上滑划掉），全部停止");
                        running = false;
                        try { getSharedPreferences("qlks", MODE_PRIVATE).edit().putBoolean("runActive", false).commit(); } catch (Throwable ignored) { }
                        healH.removeCallbacks(this);
                        try {
                            Intent s = new Intent("com.qlks.helper.STOP_RUN").setPackage(getPackageName());
                            sendBroadcast(s);
                        } catch (Throwable ignored) { }
                        cancelAlarm(KeepAlive.this);
                        stopForeground(true);
                        stopSelf();
                        return;
                    }
                }
            } catch (Throwable ignored) { }
            try {
                if (!AutoService.ready()) {
                    wasDown = true;
                    long now = SystemClock.elapsedRealtime();
                    if (now - lastHealAt > 40000) {
                        lastHealAt = now;
                        boolean reg = false, ok = false;
                        try { reg = SecureFix.registered(KeepAlive.this); } catch (Throwable ignored) { }
                        try { if (reg) ok = SecureFix.toggleOffOn(KeepAlive.this); } catch (Throwable ignored) { }
                        if (!ok) { try { ok = SecureFix.repair(KeepAlive.this); } catch (Throwable ignored) { } }
                        Logs.add("[自愈] 无障碍没连上（开关登记=" + reg + "），重挂" + (ok ? "已发出" : "失败，需要手动开一次"));
                    }
                } else if (wasDown) {
                    wasDown = false;
                    Logs.add("[自愈] 无障碍已重新连上");
                }
            } catch (Throwable ignored) { }
            if (running) healH.postDelayed(this, 15000);
        }
    };

    public static void start(Context c) {
        try {
            Intent i = new Intent(c, KeepAlive.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) { }
        schedule(c);
    }

    /** v11.65：每 5 分钟让系统叫醒一次（进程被杀也能回来），顺手把无障碍重登记。 */
    public static void schedule(Context c) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(c, HealReceiver.class).setAction(HealReceiver.ACTION);
            int pf = Build.VERSION.SDK_INT >= 23
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getBroadcast(c, 7, i, pf);
            am.setInexactRepeating(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + 60000, 300000, pi);
        } catch (Throwable ignored) { }
    }

    public static void stop(Context c) {
        try { c.stopService(new Intent(c, KeepAlive.class)); } catch (Throwable ignored) { }
    }

    public static boolean isRunning() { return running; }

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        running = true;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CH, "运行状态", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int pf = Build.VERSION.SDK_INT >= 23
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 0, open, pf);

            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CH)
                    : new Notification.Builder(this);
            b.setContentTitle("刷金币助手在待命")
                    .setContentText("无障碍保持连接 · 别清理后台，清掉要重新开启")
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setOngoing(true)
                    .setContentIntent(pi);
            Notification n = b.build();
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    startForeground(NID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                } else {
                    startForeground(NID, n);
                }
            } catch (Throwable t) {
                startForeground(NID, n);
            }
        } catch (Throwable ignored) { }
        try { healH.removeCallbacks(healTask); healH.postDelayed(healTask, 8000); } catch (Throwable ignored) { }
        return START_STICKY;
    }

    /** v11.68：用户在最近任务里把本 App 上滑划掉 → 真的全停（任务、前台服务、定时自愈都撤掉）。
     *  以前划掉还会被 AlarmManager/无障碍重连拉回来，用户体感就是「划了还在跑」。 */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        running = false;
        try { getSharedPreferences("qlks", MODE_PRIVATE).edit().putBoolean("runActive", false).commit(); } catch (Throwable ignored) { }
        try { Logs.add("[停止] 从最近任务划掉，任务和自愈全部停止"); } catch (Throwable ignored) { }
        try { healH.removeCallbacks(healTask); } catch (Throwable ignored) { }
        try { cancelAlarm(this); } catch (Throwable ignored) { }
        try {
            Intent s = new Intent("com.qlks.helper.STOP_RUN").setPackage(getPackageName());
            sendBroadcast(s);
        } catch (Throwable ignored) { }
        try { stopForeground(true); } catch (Throwable ignored) { }
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    public static void cancelAlarm(Context c) {
        try {
            android.app.AlarmManager am =
                    (android.app.AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(c, HealReceiver.class).setAction(HealReceiver.ACTION);
            int pf = Build.VERSION.SDK_INT >= 23
                    ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            am.cancel(PendingIntent.getBroadcast(c, 7, i, pf));
        } catch (Throwable ignored) { }
    }

    @Override
    public void onDestroy() {
        running = false;
        try { healH.removeCallbacks(healTask); } catch (Throwable ignored) { }
        running = false;
        try { stopForeground(true); } catch (Throwable ignored) { }
        super.onDestroy();
    }
}