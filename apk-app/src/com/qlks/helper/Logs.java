package com.qlks.helper;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** 内存日志（环形缓冲，界面实时显示）+ 边跑边写文件（方便排查） */
public class Logs {
    public interface L { void onLog(String line); }

    private static final int MAX = 500;
    private static final List<String> BUF = new ArrayList<String>();
    private static final List<L> LST = new ArrayList<L>();
    private static final SimpleDateFormat F = new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private static File FILE = null;
    private static FileOutputStream OUT = null;

    /** 写盘单开一条线程：日志量很大时，主线程/引擎线程绝不能被磁盘 IO 拖住 */
    private static final java.util.concurrent.BlockingQueue<String> Q =
            new java.util.concurrent.LinkedBlockingQueue<String>();
    private static volatile boolean writerOn = false;

    private static void ensureWriter() {
        if (writerOn) return;
        synchronized (Logs.class) {
            if (writerOn) return;
            writerOn = true;
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    while (true) {
                        try {
                            String s = Q.take();
                            if ("\u0000rotate".equals(s)) { rotate(); continue; }
                            StringBuffer sb = new StringBuffer();
                            sb.append(s);
                            for (int k = 0; k < 200; k++) {
                                String nx = Q.poll();
                                if (nx == null) break;
                                if ("\u0000rotate".equals(nx)) { rotate(); break; }
                                sb.append(nx);
                            }
                            writeOut(sb.toString());
                        } catch (Throwable ignored) { }
                    }
                }
            }, "qlks-log-writer");
            t.setDaemon(true);
            t.start();
        }
    }

    private static void rotate() {
        synchronized (Logs.class) {
            closeOut();
            try {
                if (FILE != null) {
                    if (FILE.getParentFile() != null) FILE.getParentFile().mkdirs();
                    OUT = new FileOutputStream(FILE, false);
                }
            } catch (Throwable ignored) { OUT = null; }
        }
    }

    private static void writeOut(String s) {
        synchronized (Logs.class) {
            if (OUT == null) return;
            try {
                OUT.write(s.getBytes(UTF8));
                OUT.flush();
            } catch (Throwable ignored) { }
        }
    }

    /** 由 AutoService 起来时调用，日志就会边写边落盘 */
    public static void attach(File f) {
        ensureWriter();
        synchronized (BUF) {
            FILE = f;
            Q.offer("\u0000rotate");
        }
    }

    public static File file() {
        synchronized (BUF) { return FILE; }
    }

    private static void closeOut() {
        try { if (OUT != null) OUT.close(); } catch (Throwable ignored) { }
        OUT = null;
    }

    public static void add(String s) {
        if (s == null) return;
        String line = "[" + F.format(new Date()) + "] " + s;
        List<L> copy;
        synchronized (BUF) {
            BUF.add(line);
            while (BUF.size() > MAX) BUF.remove(0);
            copy = new ArrayList<L>(LST);
        }
        if (Q.size() < 20000) Q.offer(line + "\n");
        for (L l : copy) {
            try { l.onLog(line); } catch (Throwable ignored) { }
        }
        try { android.util.Log.i("QLKS", line); } catch (Throwable ignored) { }
    }

    public static String dump() {
        StringBuilder sb = new StringBuilder();
        synchronized (BUF) {
            for (String s : BUF) sb.append(s).append('\n');
        }
        return sb.toString();
    }

    public static void clear() {
        synchronized (BUF) { BUF.clear(); }
    }

    public static void watch(L l) {
        synchronized (BUF) { if (!LST.contains(l)) LST.add(l); }
    }

    public static void unwatch(L l) {
        synchronized (BUF) { LST.remove(l); }
    }

    /** 兜底崩溃记录：真闪退了也要留下现场，写 qlks-crash.txt（下次启动会把原因显示出来） */
    public static void installCrash(final android.content.Context ctx) {
        try {
            final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                @Override public void uncaughtException(Thread t, Throwable e) {
                    try {
                        java.io.File dir = ctx.getExternalFilesDir(null);
                        if (dir == null) dir = ctx.getFilesDir();
                        if (dir != null && !dir.exists()) dir.mkdirs();
                        java.io.FileOutputStream o = new java.io.FileOutputStream(
                                new java.io.File(dir, "qlks-crash.txt"), false);
                        java.io.PrintWriter w = new java.io.PrintWriter(
                                new java.io.OutputStreamWriter(o, UTF8));
                        w.println("时间 " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
                        w.println("线程 " + (t == null ? "?" : t.getName()));
                        e.printStackTrace(w);
                        w.flush();
                        w.close();
                    } catch (Throwable ignored) { }
                    if (old != null) { try { old.uncaughtException(t, e); } catch (Throwable ignored) { } }
                }
            });
        } catch (Throwable ignored) { }
    }

    /** 读上次的崩溃记录（没有就返回 null） */
    public static String lastCrash(android.content.Context ctx) {
        try {
            java.io.File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return null;
            java.io.File f = new java.io.File(dir, "qlks-crash.txt");
            if (!f.exists() || f.length() == 0) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, UTF8) : null;
        } catch (Throwable t) { return null; }
    }
}