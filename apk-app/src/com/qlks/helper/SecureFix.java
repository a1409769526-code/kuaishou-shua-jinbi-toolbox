package com.qlks.helper;

import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;

/**
 * 真正能自己修好无障碍的一段代码。
 *
 * 背景（v10.0）：vivo 这类系统会在「装新版 APK / 把 App 杀过一次 / 重启过」之后，
 * 把无障碍开关留在「开」，但服务进程其实已经没了，系统设置里显示
 * 「无法运行 / 此服务出现故障」。以前 App 用「杀掉自己，让系统重新把服务拉起来」
 * 的土办法 —— 在 Android 14+ 上不但不管用，还会把服务条目从
 * enabled_accessibility_services 里一起删掉，结果变成彻底打不开。
 *
 * 现在改成直接写系统设置：把本服务重新登记进 enabled_accessibility_services，
 * 并把 accessibility_enabled 置 1，系统就会立刻重新绑定服务。
 * 这个写入需要 WRITE_SECURE_SETTINGS（普通权限申请不到，用 USB 授权一次即可）：
 *
 *   adb shell pm grant com.qlks.helper android.permission.WRITE_SECURE_SETTINGS
 *
 * 没授权也能用：只是会退回「跳到系统开关页，手动关一下再打开」。
 */
public class SecureFix {

    private static final String K_SERVICES = "enabled_accessibility_services";
    private static final String K_ON = "accessibility_enabled";

    /** 有没有写入系统设置的权限（USB 授权过就有） */
    public static boolean available(Context c) {
        try {
            return c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 本服务的完整 ID，形如 com.qlks.helper/com.qlks.helper.AutoService */
    public static String selfId(Context c) {
        try {
            return new ComponentName(c, AutoService.class).flattenToString();
        } catch (Throwable t) {
            return c.getPackageName() + "/.AutoService";
        }
    }

    /** 系统设置里现在登记的列表（原样，可能为 null） */
    public static String current(Context c) {
        try {
            return Settings.Secure.getString(c.getContentResolver(), K_SERVICES);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 本服务是否在系统登记列表里（哪怕服务现在没连上，这里也是 true） */
    public static boolean registered(Context c) {
        String s = current(c);
        if (s == null || s.length() == 0) return false;
        String id = selfId(c);
        String shortId = c.getPackageName() + "/.AutoService";
        for (String p : s.split(":")) {
            if (p == null) continue;
            String q = p.trim();
            if (q.equalsIgnoreCase(id) || q.equalsIgnoreCase(shortId)) return true;
        }
        return false;
    }

    /**
     * 把本服务重新挂进系统无障碍列表并打开总开关。
     * 只动自己这一条，别的 App 的服务原样保留。
     */
    public static boolean repair(Context c) {
        if (!available(c)) return false;
        try {
            String id = selfId(c);
            String shortId = c.getPackageName() + "/.AutoService";
            StringBuilder sb = new StringBuilder();
            boolean has = false;
            String cur = current(c);
            if (cur != null) {
                for (String p : cur.split(":")) {
                    if (p == null) continue;
                    String q = p.trim();
                    if (q.length() == 0) continue;
                    if (q.equalsIgnoreCase(id) || q.equalsIgnoreCase(shortId)) {
                        has = true;
                        continue;
                    }
                    sb.append(q).append(':');
                }
            }
            if (!has) sb.append(id).append(':');
            String out = sb.toString();
            // 系统自己写的是「a:b」不带尾部冒号，这里跟它保持一致
            while (out.endsWith("::")) out = out.substring(0, out.length() - 1);
            if (out.endsWith(":")) out = out.substring(0, out.length() - 1);
            Settings.Secure.putString(c.getContentResolver(), K_SERVICES, out);
            Settings.Secure.putInt(c.getContentResolver(), K_ON, 1);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 先【关掉】再【打开】：系统只在状态真的变化时才重新绑定服务 */
    public static boolean toggleOffOn(Context c) {
        if (!available(c)) return false;
        try {
            String cur = current(c);
            if (cur != null) {
                String id = selfId(c);
                String shortId = c.getPackageName() + "/.AutoService";
                StringBuilder sb = new StringBuilder();
                for (String p : cur.split(":")) {
                    if (p == null) continue;
                    String q = p.trim();
                    if (q.length() == 0) continue;
                    if (q.equalsIgnoreCase(id) || q.equalsIgnoreCase(shortId)) continue;
                    sb.append(q).append(':');
                }
                Settings.Secure.putString(c.getContentResolver(), K_SERVICES, sb.toString());
                Thread.sleep(1500);
            }
            return repair(c);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * v11.32 深度重绑：修复「此服务出现故障」（系统把服务标成 crashed）。
     *
     * 实测（vivo Android 16，2026-12-01）：进程被系统杀掉后，无障碍 binder 断开，
     * AccessibilityManagerService 把服务放进 Crashed services 列表、并把 accessibility_enabled 置 0，
     * 此时系统设置里显示「此服务出现故障」，开关都打不开。普通 repair / toggleOffOn 都无效
     * （服务条目还在、写同样的值系统不会重新绑定）。
     * 只有「把服务条目彻底删掉 → 等系统清理 crashed 标记 → 再重新挂回」才真正恢复绑定。
     *
     * 注意：只清自己这一条（保留别的 App 的无障碍服务），且会等待足够时间让系统完成清理。
     */
    public static boolean repairDeep(Context c) {
        if (!available(c)) return false;
        try {
            String id = selfId(c);
            String shortId = c.getPackageName() + "/.AutoService";
            StringBuilder sb = new StringBuilder();
            String cur = current(c);
            if (cur != null) {
                for (String p : cur.split(":")) {
                    if (p == null) continue;
                    String q = p.trim();
                    if (q.length() == 0) continue;
                    if (q.equalsIgnoreCase(id) || q.equalsIgnoreCase(shortId)) continue;
                    sb.append(q).append(':');
                }
            }
            Settings.Secure.putString(c.getContentResolver(), K_SERVICES, sb.toString());
            Thread.sleep(2000);   // 等系统完成对 crashed 标记的清理
            return repair(c);
        } catch (Throwable t) {
            return false;
        }
    }
}