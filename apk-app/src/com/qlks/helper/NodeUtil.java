package com.qlks.helper;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** 无障碍节点工具 */
public class NodeUtil {

    public static final int MAX_NODES = 700;
    public static int SCREEN_W = 1080, SCREEN_H = 2400;

    // ===== v11.16 读屏派生数据缓存 =====
    // vivo 上快手任务中心一次全树遍历要 8~9 秒，而判页/找按钮会对同一批节点反复取
    // text / bounds / visible / id，每次都是一次跨进程 binder。这里在读屏那一次遍历里
    // 把这些信息一次性拷进内存，后面所有查询都走内存，binder 调用量降到 1/N。
    private static final java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, String> TXT_CACHE =
            new java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, String>();
    private static final java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, Rect> RECT_CACHE =
            new java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, Rect>();
    private static final java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, String> ID_CACHE =
            new java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, String>();
    private static final java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, Boolean> VIS_CACHE =
            new java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, Boolean>();
    private static final java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, String> PKG_CACHE =
            new java.util.concurrent.ConcurrentHashMap<AccessibilityNodeInfo, String>();

    /** 缓存太大就整体清一次，避免长时间运行后内存膨胀（旧节点本来也用不到了） */
    private static void trimCache() {
        if (TXT_CACHE.size() > 4000) {
            TXT_CACHE.clear(); RECT_CACHE.clear(); ID_CACHE.clear();
            VIS_CACHE.clear(); PKG_CACHE.clear();
        }
    }

    /** 一次性把节点用到的信息全部拷进内存缓存 */
    public static void prime(AccessibilityNodeInfo n) {
        if (n == null) return;
        try {
            String s = null;
            try {
                CharSequence t = n.getText();
                if (t != null && t.length() > 0) s = t.toString().trim();
            } catch (Throwable ignored) { }
            if (s == null || s.length() == 0) {
                s = "";
                try {
                    CharSequence d = n.getContentDescription();
                    if (d != null && d.length() > 0) s = d.toString().trim();
                } catch (Throwable ignored) { }
            }
            TXT_CACHE.put(n, s);
            Rect r = new Rect();
            try { n.getBoundsInScreen(r); } catch (Throwable ignored) { }
            RECT_CACHE.put(n, r);
            boolean vis = false;
            try { vis = n.isVisibleToUser(); } catch (Throwable ignored) { }
            VIS_CACHE.put(n, vis);
            String pkg = "";
            try {
                CharSequence p = n.getPackageName();
                if (p != null) pkg = p.toString();
            } catch (Throwable ignored) { }
            PKG_CACHE.put(n, pkg);
            String id = "";
            try {
                String i = n.getViewIdResourceName();
                if (i != null) id = i;
            } catch (Throwable ignored) { }
            ID_CACHE.put(n, id);
        } catch (Throwable ignored) { }
        trimCache();
    }

    /**
     * 遍历整棵树并顺手 prime 每个节点；完全在屏幕外的子树直接剪掉。
     * 长列表（任务中心/视频流）里绝大多数节点在屏幕外，剪枝能省掉它们所有后代的上百次 binder。
     */
    public static List<AccessibilityNodeInfo> collect(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> out = new ArrayList<AccessibilityNodeInfo>();
        if (root == null) return out;
        Deque<AccessibilityNodeInfo> q = new ArrayDeque<AccessibilityNodeInfo>();
        prime(root);
        q.add(root);
        while (!q.isEmpty() && out.size() < MAX_NODES) {
            AccessibilityNodeInfo n = q.poll();
            out.add(n);
            int cc = 0;
            try { cc = n.getChildCount(); } catch (Throwable ignored) { }
            for (int i = 0; i < cc; i++) {
                AccessibilityNodeInfo c = null;
                try { c = n.getChild(i); } catch (Throwable ignored) { }
                if (c == null) continue;
                prime(c);
                Rect r = RECT_CACHE.get(c);
                Boolean v = VIS_CACHE.get(c);
                // 只有「明确不可见 + 完全在屏幕外」才剪枝；有的机型对可见容器也报 false，不能一刀切。
                boolean off = r == null || r.width() <= 2 || r.height() <= 2
                        || r.right <= 0 || r.bottom <= 0 || r.left >= SCREEN_W || r.top >= SCREEN_H;
                if (v != null && !v.booleanValue() && off) continue;
                q.add(c);
            }
        }
        return out;
    }

    /** 节点的文字：text 优先，没有就用 contentDescription（优先读内存缓存） */
    public static String txt(AccessibilityNodeInfo n) {
        if (n == null) return "";
        String c = TXT_CACHE.get(n);
        if (c != null) return c;
        CharSequence t = n.getText();
        if (t != null && t.length() > 0) return t.toString().trim();
        CharSequence d = n.getContentDescription();
        if (d != null && d.length() > 0) return d.toString().trim();
        return "";
    }

    /** 节点的资源 id（优先读内存缓存） */
    public static String id(AccessibilityNodeInfo n) {
        if (n == null) return "";
        String c = ID_CACHE.get(n);
        if (c != null) return c;
        try {
            String i = n.getViewIdResourceName();
            return i == null ? "" : i;
        } catch (Throwable ignored) { }
        return "";
    }

    /** 整棵树摊平成列表（BFS，限数量） */
    public static List<AccessibilityNodeInfo> all(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> out = new ArrayList<AccessibilityNodeInfo>();
        if (root == null) return out;
        Deque<AccessibilityNodeInfo> q = new ArrayDeque<AccessibilityNodeInfo>();
        q.add(root);
        while (!q.isEmpty() && out.size() < MAX_NODES) {
            AccessibilityNodeInfo n = q.poll();
            out.add(n);
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return out;
    }

    public static boolean onScreen(AccessibilityNodeInfo n) {
        if (n == null) return false;
        Rect cr = RECT_CACHE.get(n);
        Boolean cv = VIS_CACHE.get(n);
        if (cr != null && cv != null) {
            int cx = cr.centerX(), cy = cr.centerY();
            return cv.booleanValue() && cr.width() > 2 && cr.height() > 2
                    && cx >= 0 && cx < SCREEN_W && cy >= 0 && cy < SCREEN_H;
        }
        if (!n.isVisibleToUser()) return false;
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        int cx = r.centerX(), cy = r.centerY();
        return r.width() > 2 && r.height() > 2
                && cx >= 0 && cx < SCREEN_W && cy >= 0 && cy < SCREEN_H;
    }

    public static boolean containsAny(String s, String[] kws) {
        if (s == null || s.length() == 0) return false;
        for (String k : kws) if (k != null && k.length() > 0 && s.contains(k)) return true;
        return false;
    }

    public static int indexOfAny(String s, String[] kws) {
        if (s == null) return -1;
        for (int i = 0; i < kws.length; i++) if (kws[i].length() > 0 && s.contains(kws[i])) return i;
        return -1;
    }

    /** 返回第一个命中的关键词本身（排查「为什么判成这个页面」时用来记录），没命中返回 null */
    public static String firstHit(String s, String[] kws) {
        if (s == null || s.length() == 0) return null;
        for (String k : kws) if (k != null && k.length() > 0 && s.contains(k)) return k;
        return null;
    }

    /** 找第一个文字命中关键词、且在屏幕上的节点 */
    public static AccessibilityNodeInfo find(AccessibilityNodeInfo root, String[] kws) {
        for (AccessibilityNodeInfo n : all(root)) {
            String t = txt(n);
            if (t.length() == 0) continue;
            if (!onScreen(n)) continue;
            if (NodeUtil.containsAny(t, kws)) return n;
        }
        return null;
    }

    /** 找所有命中关键词的节点 */
    public static List<AccessibilityNodeInfo> findAll(AccessibilityNodeInfo root, String[] kws) {
        List<AccessibilityNodeInfo> out = new ArrayList<AccessibilityNodeInfo>();
        for (AccessibilityNodeInfo n : all(root)) {
            String t = txt(n);
            if (t.length() == 0) continue;
            if (!onScreen(n)) continue;
            if (NodeUtil.containsAny(t, kws)) out.add(n);
        }
        return out;
    }

    /** 找「文字完全等于某词」的节点（比 contains 精准，避免点到长句里的字） */
    public static AccessibilityNodeInfo findExact(AccessibilityNodeInfo root, String word) {
        for (AccessibilityNodeInfo n : all(root)) {
            String t = txt(n);
            if (t.length() == 0) continue;
            if (!onScreen(n)) continue;
            if (t.equals(word)) return n;
        }
        return null;
    }

    public static AccessibilityNodeInfo findExactAny(AccessibilityNodeInfo root, String[] words) {
        for (String w : words) {
            AccessibilityNodeInfo n = findExact(root, w);
            if (n != null) return n;
        }
        return null;
    }

    /** 页面文字拼起来，用来判断当前页面类型 */
    public static String pageText(AccessibilityNodeInfo root) {
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo n : all(root)) {
            String t = txt(n);
            if (t.length() > 0) sb.append(t).append('|');
            if (sb.length() > 4000) break;
        }
        return sb.toString();
    }

    public static Rect rect(AccessibilityNodeInfo n) {
        if (n == null) return new Rect();
        Rect c = RECT_CACHE.get(n);
        if (c != null) return new Rect(c);
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        return r;
    }

    /** 节点中心点 */
    public static int cx(AccessibilityNodeInfo n) {
        Rect r = rect(n);
        return r.centerX();
    }

    public static int cy(AccessibilityNodeInfo n) {
        Rect r = rect(n);
        return r.centerY();
    }

    /** 点：先找自己或父级可点的节点，用 ACTION_CLICK */
    public static boolean click(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        int guard = 0;
        while (cur != null && guard++ < 8) {
            if (cur.isClickable()) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            }
            cur = cur.getParent();
        }
        return false;
    }

    /** 该节点是否属于某个包（防止误点别的 App） */
    public static boolean inPkg(AccessibilityNodeInfo n, String pkg) {
        if (n == null) return false;
        String c = PKG_CACHE.get(n);
        if (c != null) return c.equals(pkg);
        CharSequence p = n.getPackageName();
        return p != null && p.toString().equals(pkg);
    }
}