package com.qlks.helper;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * v11.65：进程被系统杀掉后，前台服务和无障碍一起没了 —— App 里没有任何代码还在跑，
 * 只能靠系统闹钟把这条广播送回来：重新挂前台服务，并把无障碍开关重登记一遍。
 * 触发来源：① AlarmManager 每 5 分钟一次；② 开机广播；③ adb：am broadcast -a com.qlks.helper.HEAL
 */
public class HealReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.qlks.helper.HEAL";

    @Override
    public void onReceive(Context c, Intent i) {
        try {
            KeepAlive.start(c);
        } catch (Throwable ignored) { }
        try {
            boolean reg = SecureFix.registered(c);
            boolean ok = false;
            if (!AutoService.ready()) {
                if (reg) ok = SecureFix.toggleOffOn(c);
                if (!ok) ok = SecureFix.repair(c);
                Logs.add("[自愈] 定时唤醒：无障碍登记=" + reg + "，重挂" + (ok ? "已发出" : "失败"));
            }
        } catch (Throwable ignored) { }
    }
}