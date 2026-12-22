package com.qlks.helper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 通知栏：显示运行状态 + 一键停止 */
public class Notifier {
    public static final String CH = "qlks_run";
    public static final int ID = 7001;
    public static final String ACTION_STOP = "com.qlks.helper.STOP_RUN";
    public static final String ACTION_START = "com.qlks.helper.START_RUN";

    public static void show(Context c, String title, String text) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CH, "运行状态", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(c, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(c, 1, open, PendingIntent.FLAG_UPDATE_CURRENT);
            Intent stop = new Intent(ACTION_STOP);
            stop.setPackage(c.getPackageName());
            PendingIntent ps = PendingIntent.getBroadcast(c, 2, stop, PendingIntent.FLAG_UPDATE_CURRENT);

            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(c, CH);
            else b = new Notification.Builder(c);
            b.setContentTitle(title)
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.stat_notify_sync)
                    .setOngoing(true)
                    .setContentIntent(pi)
                    .addAction(new Notification.Action.Builder(
                            android.R.drawable.ic_menu_close_clear_cancel, "停止", ps).build());
            nm.notify(ID, b.build());
        } catch (Throwable ignored) { }
    }

    public static void hide(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(ID);
        } catch (Throwable ignored) { }
    }

    /** 通知栏「停止」按钮 / 外部广播（adb、快捷方式）启停 */
    public static class StopReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i == null ? "" : String.valueOf(i.getAction());
            if (ACTION_START.equals(a)) {
                Logs.add("[外部] 收到开始指令");
                if (AutoService.I == null) { Logs.add("[外部] 无障碍没开启，先开启再来"); return; }
                applyExtras(c, i);
                AutoService.I.startRun();
                return;
            }
            if ("com.qlks.helper.TEST_CLOSE".equals(a)) {
                String p = i.getStringExtra("pkg");
                Logs.add("[外部] 测试关闭 " + p);
                if (AutoService.I != null) AutoService.I.testClose(p);
                return;
            }
            Logs.add("[通知栏] 收到停止指令");
            if (AutoService.I != null) AutoService.I.stopRun();
            Notifier.hide(c);
        }

        /** 允许外部（adb / 快捷指令 / 别的 App）带参数启动：app/tasks/chest/ads/feed/videoCheckin/loop/swipes/watch/watchMin/watchMax/gap/adsMax/adWatch */
        private void applyExtras(Context c, Intent i) {
            try {
                if (i == null) return;
                android.content.SharedPreferences.Editor e =
                        c.getSharedPreferences("qlks", Context.MODE_PRIVATE).edit();
                boolean any = false;
                String app = i.getStringExtra("app");
                if (app != null && app.length() > 0) { e.putString("appKey", app); any = true; }
                String[] bk = {"tasks", "chest", "ads", "feed", "videoCheckin", "loop"};
                for (String k : bk) {
                    if (i.hasExtra(k)) { e.putBoolean(k, i.getBooleanExtra(k, false)); any = true; }
                }
                // 整数参数。旧的「watch」= 单值停留，等价于把 min/max 都设成该值；
                // 新的 watchMin/watchMax/gap 是独立的键。
                String[] ik = {"swipes", "watch", "watchMin", "watchMax", "gap", "adsMax", "adWatch"};
                String[] dk = {"swipes", "watchMin", "watchMin", "watchMax", "gapSec", "adsMax", "adWatchSec"};
                for (int n = 0; n < ik.length; n++) {
                    if (i.hasExtra(ik[n])) {
                        int v = i.getIntExtra(ik[n], 0);
                        if (ik[n].equals("watch")) {   // 兼容旧参数：同时设上下界
                            e.putInt(dk[n], v);
                            e.putInt("watchMax", v);
                        } else {
                            e.putInt(dk[n], v);
                        }
                        any = true;
                    }
                }
                if (any) { e.apply(); Logs.add("[外部] 已用外部参数覆盖设置"); }
            } catch (Throwable ignored) { }
        }
    }
}