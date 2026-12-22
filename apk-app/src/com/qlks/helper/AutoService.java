package com.qlks.helper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 无障碍自动化引擎：读屏幕文字 + 模拟点击/滑动。
 * 所有动作都在用户点「开始运行」之后，随时可以停。
 *
 * v7.1 安全守卫：
 *  1) 每一步动作前都检查前台包名，不是目标 App 就退回/重开，绝不在别的 App 里乱点；
 *  2) 只点属于目标 App 的节点；
 *  3) 任务页必须「真·金币页」才动手，搜索页/首页不点。
 */
public class AutoService extends AccessibilityService {

    // Android 16 上 PackageManager 对部分 App 返回 null，硬编码已知 launcher
    private static final Map<String, String> HARDCODED_LAUNCHERS = new HashMap<String, String>();
    static {
        HARDCODED_LAUNCHERS.put("com.phoenix.read", "com.dragon.read.pages.splash.SplashActivity");
    }

    public static volatile AutoService I = null;

    private volatile boolean running = false;
    /** 用户点了「开始」就算在跑：系统重绑服务后靠它自动接着跑（否则会静悄悄停掉） */
    private static volatile boolean RESUME = false;
    /** 这一轮是不是「被系统断线打断」的（被打断就要重连后接着跑，正常跑完就不要） */
    private static volatile boolean DROPPED = false;
    private Thread worker = null;
    private final Handler MAIN = new Handler(Looper.getMainLooper());
    private final Random RND = new Random();
    private int W = 1080, H = 2400;

    /** 控制界面（本 App）是否在前台：在前台时自动化整段暂停，让用户能顺畅点按钮 */
    private static volatile boolean UI_FG = false;
    /** 本轮有没有真的进过目标 App（没进过之前暂停会把自己锁死，所以暂停要等这一步） */
    private volatile boolean everTarget = false;
    private volatile boolean pauseLogged = false;

    /** v10.0：用户主动跳去了系统设置页（修无障碍 / 授权）时置 true。
     *  这段时间自动化完全冻结 —— 既不按返回，也不把目标 App 拉到前台，
     *  否则用户刚打开的设置页会被连按返回顶掉，看起来就像「点一下就退出了」。 */
    private static volatile boolean HOLD = false;

    /** 控制界面进入/离开前台的时刻：防抖用（一闪而过的 onResume 不该把自动化冻住） */
    private static volatile long UI_AT = 0L;

    public static void setUiFront(boolean b) {
        UI_AT = System.currentTimeMillis();
        UI_FG = b;
    }

    public static void setHold(boolean b) { HOLD = b; }
    public static boolean held() { return HOLD; }

    /** v10.1：到底该不该「冻住让用户操作」。
     *  以前只看 UI_FG，于是目标 App 里蹦个激励广告、系统浮层划过一下、窗口事件抖一下，
     *  控制界面的 onResume 一闪，整段就冻住了（日志写「你在操作界面」，其实你根本没开它）。
     *  现在三个条件同时满足才冻：控制界面在前台 ≥0.9 秒、本轮确实进过目标 App、当前前台不是目标 App。 */
    private boolean uiFreeze() {
        if (!UI_FG || !everTarget) return false;
        if (System.currentTimeMillis() - UI_AT < 900L) return false;
        if (onTarget()) return false;
        return true;
    }

    /** 手机桌面：在桌面上按返回没有任何作用，直接重开目标 App 更省时间 */
    private static boolean isLauncher(String p) {
        if (p == null || p.length() == 0) return false;
        if (p.indexOf("launcher") >= 0 || p.indexOf("Launcher") >= 0) return true;
        return p.startsWith("com.miui.home") || p.startsWith("com.bbk.launcher")
                || p.startsWith("com.android.launcher");
    }

    /** 系统里需要用户自己动手的页面：这类页面必须一直等，绝不能按返回 */
    private static boolean isUserPage(String p) {
        if (p == null || p.length() == 0) return false;
        return p.startsWith("com.android.settings")
                || p.startsWith("com.android.permissioncontroller")
                || p.startsWith("com.google.android.permissioncontroller")
                || p.startsWith("com.android.packageinstaller")
                || p.startsWith("com.google.android.packageinstaller")
                || p.startsWith("com.iqoo.secure")
                || p.startsWith("com.vivo.permissionmanager")
                || p.startsWith("com.vivo.abe")
                || p.startsWith("com.vivo.setupwizard");
    }

    /** 这些是系统自己的界面：用户在上面操作时一律等着，绝不能按返回。 */
    private static final String[] SYSUI = {
            "com.android.settings",
            "com.android.systemui",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.iqoo.secure",
            "com.vivo.permissionmanager",
            "com.vivo.abe",
            "com.vivo.setupwizard",
            "com.android.settings.intelligence"
    };

    private static boolean isSysUi(String p) {
        if (p == null || p.length() == 0) return false;
        for (String s : SYSUI) {
            if (p.equals(s) || p.startsWith(s + ".")) return true;
        }
        return p.startsWith("com.vivo.") || p.startsWith("com.android.settings");
    }

    /** 当前一轮的目标包名，守卫用 */
    private volatile String target = "";
    /** 当前选的是哪个 App（分类器要用它决定「首页」这个词表适不适用） */
    private volatile String curKey = "kuaishou";

    /** 必须点不中的词 */
    private static final String[] NEVER = {"快速通", "跳过今日任务", "放弃"};

    /** 会跳到别的 App / 要下载安装的任务，一律不点 */
    private static final String[] SKIP_TASK = {
            "助力", "淘宝", "支付宝", "美团", "拼多多", "京东", "抖音", "微信", "QQ",
            "下载", "安装", "安装后", "登录", "绑定", "授权", "邀请", "分享", "关注",
            "直播间", "开播", "下单", "支付", "充值", "视频号", "快手号", "关注主播",
            "输入", "填写", "手机号", "验证码", "评价", "好评", "五星", "客服"};

    /** 搜索页特征词：出现这些就说明不在 feed/金币页 */
    private static final String[] SEARCH_MARK =
            {"历史搜索", "搜索发现", "猜你想搜", "换一换", "热搜榜", "搜索历史"};

    /** v11.33/v11.34 直播特征：抖音/快手的直播页与直播预览卡都覆盖。
     *  「直播间/说点什么/在线观众/送礼物」等是深直播页特征（命中 ≥2 或含「直播间」即在直播间里，要退出）；
     *  「直播中/点击进入直播间」是预览卡特征（不停留直接划走）。 */
    private static final String[] LIVE_MARK =
            {"直播中", "在线观众", "连麦", "人气榜", "小时榜", "送礼物", "为主播",
             "直播间", "说点什么", "主播", "人气"};

    /** 金币页特征词（A 组与 B 组同时出现才算） */
    private static final String[] EARN_A = {"金币", "元宝", "现金", "余额"};
    private static final String[] EARN_B = {"任务", "宝箱", "打卡", "签到", "去完成", "领取"};

    /** 底栏词：出现说明大概率在首页 feed */
    private static final String[] TAB_HOME = {"首页", "精选", "推荐", "同城", "关注"};

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        I = this;
        try { Logs.installCrash(getApplicationContext()); } catch (Throwable ignored) { }
        syncSize();
        try { Logs.add("[无障碍] 已连接，屏幕 " + W + "x" + H + "，可以开始运行了"); } catch (Throwable ignored) { }
        // 系统重绑（省电策略、用户进出设置页、系统升级）会把服务实例换掉：
        // 之前这一下就把正在跑的任务悄悄结束了。现在记住「刚才在跑」，新实例接着跑。
        try {
            if (RESUME && !running) {
                RESUME = false;
                Logs.add("[无障碍] 断开时任务还在跑，这里接着跑");
                startRun();
            } else if (!running) {
                boolean was = false;
                try {
                    was = getSharedPreferences("qlks", MODE_PRIVATE).getBoolean("runActive", false);
                } catch (Throwable ignored) { }
                if (was) {
                    Logs.add("[无障碍] 上次运行没手动停，服务重连后自动接着跑");
                    startRun();
                }
            }
        } catch (Throwable ignored) { }
    }

    /**
     * 读真实屏幕尺寸，并强制归一化成竖屏（W&lt;H）。
     * v11.7：实测个别时序下 getRealMetrics 返回 2400x1080（宽高反了），
     * 于是滑动 x 坐标算成 W/2=1200（屏幕只有 1080 宽），手势落屏外被丢弃，
     * 表现为「跑完 5 条但一集没翻」。这里统一按竖屏处理，方向盘不会错。
     */
    private void syncSize() {
        try {
            android.view.WindowManager wm = (android.view.WindowManager) getSystemService(WINDOW_SERVICE);
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            boolean got = false;
            if (wm != null && wm.getDefaultDisplay() != null) {
                try {
                    wm.getDefaultDisplay().getRealMetrics(dm);
                    got = dm.widthPixels > 0 && dm.heightPixels > 0;
                } catch (Throwable ignored) { }
            }
            if (!got) dm = getResources().getDisplayMetrics();
            int w = dm.widthPixels, h = dm.heightPixels;
            if (w <= 0 || h <= 0) return;
            if (w > h) { int t = w; w = h; h = t; }   // 强制竖屏
            W = w;
            H = h;
            NodeUtil.SCREEN_W = W;
            NodeUtil.SCREEN_H = H;
        } catch (Throwable ignored) { }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // v9.0：从前台窗口变化事件里记下当前包名。这样判断「现在在哪个 App」不用再读屏（读屏可能卡住）
        try {
            if (event == null) return;
            if (event.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                CharSequence p = event.getPackageName();
                // v11.36：本 App 自己的窗口（悬浮小窗/控制界面）的「变为非活动」事件也会带本包名，
                // 会把它盖在目标 App 的前台包名上，导致 onTarget() 变假、tapNode 守卫连拒
                //（实测：搜索页刚打开时连拒 3 次「前台已变」）。本包的窗口事件一律不记。
                if (p != null && p.length() > 0 && !p.toString().equals(getPackageName())) {
                    String pp = p.toString();
                    // v11.62z：vivo 的「systemuiplugin」是**浮层**（边缘手势提示条/悬浮面板），它弹一下就发
                    // WINDOW_STATE_CHANGED。旧代码把它记成前台包名 → onTarget() 变假 → 守卫拒点、
                    // 引擎整轮卡在「回首页找红包」空转（真机 3 分钟 0 项）。浮层不改前台归属，直接忽略。
                    if (pp.contains("systemuiplugin") || pp.equals("com.android.systemui")
                            || pp.toLowerCase().contains("inputmethod")) return;
                    CUR = pp;
                    try {
                        CharSequence cs = event.getClassName();
                        if (cs != null) CUR_CLASS = cs.toString();
                    } catch (Throwable ignored) { }
                    // v11.57 诊断：每次运行里每种第三方 App 前台只记一条，用来确认跳转事件有没有真的到
                    if (!pp.equals(target) && diagLogged.add(pp)) {
                        Logs.add("[事件] 前台切到 " + pp + (expectJump ? "（跳转任务进行中）" : "（顺带记账）"));
                    }
                    // v11.48：跳转任务期间出现的第三方 App，全部记下来，任务做完统一关掉
                    noteForeign(pp);
                }
            }
        } catch (Throwable ignored) { }
    }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(Intent intent) {
        // 只清自己的登记：系统重绑时会先起新实例、再销毁旧实例，
        // 旧实例无条件 I=null 会把刚连上的新实例也一起抹掉 →
        // 界面永远显示「已开·系统没连上」，点修复也没用（v10.0 修的就是这个）
        if (I == this) {
            I = null;
            if (running) { RESUME = true; DROPPED = true; }   // 断的是「正在跑」的服务：新实例连上后自动接着跑
            running = false;
        }
        Logs.add("[无障碍] 已断开" + (I == null ? "（当前没有实例）" : "（旧实例，新的还在）"));
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        if (I == this) {
            I = null;
            if (running) { RESUME = true; DROPPED = true; }
            running = false;
        }
        super.onDestroy();
    }

    public boolean isRunning() { return running; }

    public static boolean ready() { return I != null; }

    // ================= 控制 =================

    public synchronized void startRun() {
        if (running) { Logs.add("已经在运行了"); return; }
        running = true;
        RESUME = true;
        // v11.64：把「正在跑」落盘 —— 系统把服务实例换掉后（设置页来回、系统自愈），
        // 新实例连上时按这个标记自动接着跑，不用人再点一次开始。
        try {
            getSharedPreferences("qlks", MODE_PRIVATE).edit().putBoolean("runActive", true).commit();
        } catch (Throwable ignored) { }
        dailyStageAt = 0;    // v11.51：每次开跑先补扫一次签到/睡前
        syncSize();          // 每次开跑重新读屏幕尺寸（防横竖屏时序错乱导致滑动坐标越界）
        showOverlayDot();   // 挂隐形小窗，系统才允许从后台拉起目标 App
        loadLeftoverForeign();   // v11.62n：把上次没关掉的跳转 App 接进来，开跑先清一遍
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir != null) Logs.attach(new java.io.File(dir, "qlks-log.txt"));
        } catch (Throwable ignored) { }
        Notifier.show(this, "刷金币助手运行中", "点通知可回到界面；点「停止」结束");
        try { KeepAlive.start(this); } catch (Throwable ignored) { }
        Logs.add("[保活] 已挂前台服务，系统不容易把本 App 清掉（无障碍就不容易被关）");
        worker = new Thread(new Runnable() {
            @Override public void run() { loop(); }
        }, "qlks-run");
        worker.setDaemon(true);
        worker.start();
        Thread wd = new Thread(new Runnable() {
            @Override public void run() {
                int recovered = 0;
                while (running) {
                    if (!nap(10000)) break;
                    try {
                        // v10.0：用户正在操作界面/系统设置页时不要「自动恢复」，
                        // 否则它会把设置页顶掉、把 App 拉到前台，看起来就像「点一下就退出了」。
                        if (HOLD || UI_FG) { STEP_AT = System.currentTimeMillis(); continue; }
                        long idle = (System.currentTimeMillis() - STEP_AT) / 1000;
                        Logs.add("[心跳] 步骤=" + STEP + " | 已停 " + idle + " 秒");
                        if (idle < 75) recovered = 0;   // v11.39：有正常进展就清零，避免偶发停顿累计到 4 次误停整轮
                        if (idle >= 75) {
                            recovered++;
                            Logs.add("[!] 已经 " + idle + " 秒没动静，自动恢复第 " + recovered + " 次（重开 App，不按返回）");
                            // v9.4：不再按返回 —— 按两次返回会把 App 退到桌面，vivo 又不让后台拉起它，
                            // 反而彻底卡死。这里只重新 startActivity（有悬浮窗权限就能从后台拉起）。
                            nap(800);
                            if (target != null && target.length() > 0) {
                                try {
                                    Intent li = getPackageManager().getLaunchIntentForPackage(target);
                                    if (li != null) {
                                        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                        startActivity(li);
                                    }
                                } catch (Throwable ignored) { }
                            }
                            mark("恢复后继续");
                            if (recovered >= 4) {
                                Logs.add("[!] 连续恢复 4 次还是不动，先停下来。点「停止」再点「开始运行」即可重来");
                                running = false;
                                break;
                            }
                        }
                    } catch (Throwable ignored) { }
                }
            }
        }, "qlks-watch");
        wd.setDaemon(true);
        wd.start();
    }

    public void stopRun() {
        running = false;
        RESUME = false;
        try {
            getSharedPreferences("qlks", MODE_PRIVATE).edit().putBoolean("runActive", false).commit();
        } catch (Throwable ignored) { }
        hideOverlayDot();   // 停止时把隐形小窗摘掉
        target = "";
        if (worker != null) worker.interrupt();
        Notifier.hide(this);
        // v11.32：不再撤前台服务！实测（vivo，2026-12-01）：任务跑完撤掉 KeepAlive 后，
        // 51 秒内 vivo 就把进程杀掉 → 无障碍 binder 断开 → 系统把服务标成「已崩溃」，
        // 设置页从此显示「此服务出现故障」，开关都打不开。只要无障碍还开着，前台服务就常驻保进程。
        Logs.add("[停止] 已请求停止");
    }

    // ================= 主循环 =================

    private void loop() {
        Cfg c = Cfg.load(this);
        runCfg = c;
        curKey = c.appKey;
        target = c.pkg();
        try {
            Logs.add("=== 开始：" + c.appName() + " | 任务" + (c.tasks ? "√" : "×")
                    + " 宝箱" + (c.chest ? "√" : "×")
                    + " 广告" + (c.ads ? "√" : "×")
                    + " 视频" + (c.feed ? "√" : "×")
                    + " 循环" + (c.loop ? "√" : "×") + " ===");
            int round = 0;
            while (running) {
                round++;
                if (round > 1) Logs.add("—— 第 " + round + " 轮 ——");
                mark("打开 App");
                if (!openApp(c)) break;
                if (!nap(2500)) break;
                dismissAddWidgetPopup();   // v11.52：先清掉盖住金币页的「添加组件成功」弹窗
                if (c.tasks) { mark("做金币任务"); doTasks(c); }
                if (running && c.videoCheckin) { mark("看视频打卡"); doVideoCheckin(c); }
                // v11.64：宝箱不再依赖「看广告」勾选 —— 二选一弹窗里有「直接领」，不勾广告也能领到。
                // 旧版把它挂在 c.ads 上，用户勾了宝箱没勾广告就整块跳过，表现就是「宝箱根本不会开」。
                if (running && c.chest) { mark("开宝箱"); doChest(c); }
                if (running && c.ads) { mark("看广告"); doAds(c); }
                if (running && c.feed) { mark("刷视频"); doFeed(c); }
                // v11.47：这一段（任务/宝箱/广告/视频）跑完，把这一轮跳转过的第三方 App 全部关掉
                reapForeign("本轮做完");
                if (!c.loop) break;
                mark("本轮结束休息");
            int restSec = c.gapSec > 8 ? 6 : c.gapSec;   // v11.62k：轮间休息压到 6 秒
            if (restSec > 0) {
                Logs.add("本轮结束，休息 " + restSec + " 秒");
                if (!nap(restSec * 1000L)) break;
            }
            }
            mark("已完成");
            Logs.add("=== 全部完成 ===");
        } catch (Throwable t) {
            Logs.add("[错误] " + t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            running = false;
            if (!DROPPED) RESUME = false;   // 走完/被停：别在重连时又自己爬起来；但「断线掉出来」的要留着让它接着跑
            DROPPED = false;
            Notifier.hide(this);
            // v11.32：跑完也不停 KeepAlive —— 这是「此服务出现故障」的根因（见 stopRun 注释）。
            Logs.add("[结束] 已停止运行");
            saveLogFile();
        }
    }

    /** 每轮结束把日志落盘，方便事后查 / 发给我看 */
    private void saveLogFile() {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) return;
            if (!dir.exists()) dir.mkdirs();
            java.io.File f = new java.io.File(dir, "qlks-log.txt");
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, false);
            out.write(Logs.dump().getBytes("UTF-8"));
            out.close();
            Logs.add("[日志] 已存到 " + f.getAbsolutePath());
        } catch (Throwable ignored) { }
    }

    // ================= 打开 App =================

    /** 强制回到快手首页（清掉商城/详情/活动页这些子页面）。openApp 在「已在前台」时会直接返回，清不了栈。 */
    private boolean forceHome(Cfg c) {
        try {
            Intent it = new Intent(Intent.ACTION_MAIN);
            it.addCategory(Intent.CATEGORY_LAUNCHER);
            it.setClassName(c.pkg(), "com.yxcorp.gifshow.HomeActivity");
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(it);
            Logs.add("[导航] 强制回快手首页");
            return true;
        } catch (Throwable e) {
            Logs.add("[导航] 回首页失败：" + e.getMessage());
            return false;
        }
    }

    /**
     * v11.57：页面彻底卡死（按返回、清栈都回不到能用的页面）时的兜底：
     * 把目标 App 的最近任务卡片划掉再重开，等价于用户手动「上划杀 App 再点开」。
     * 实测卡在活动页/话题页/白屏时，只有这一步能恢复。
     */
    private boolean restartTarget(Cfg c) {
        Logs.add("[导航] 页面卡死，划掉「" + c.appName() + "」最近任务卡片后重开");
        swipeRecentCard(c.pkg(), true);
        if (!nap(1000)) return false;
        return openApp(c);
    }

    private boolean openApp(Cfg c) {
        String pkg = c.pkg();
        target = pkg;
        if (pkg.length() > 0 && pkg.equals(curPkg())) return true;
        Logs.add("[打开] " + c.appName() + "（" + pkg + "）");
        Intent li = null;
        // 硬编码表：Android 16 上 PackageManager 对部分 App 返回 null，直接用已知 launcher activity
        String hardcoded = HARDCODED_LAUNCHERS.get(pkg);
        if (hardcoded != null) {
            li = new Intent(Intent.ACTION_MAIN);
            li.addCategory(Intent.CATEGORY_LAUNCHER);
            li.setClassName(pkg, hardcoded);
            Logs.add("[打开] 用硬编码 launcher → " + hardcoded);
        } else {
            try { li = getPackageManager().getLaunchIntentForPackage(pkg); } catch (Throwable ignored) { }
        }
        if (li == null) {
            // 兜底：resolveActivity（有的 App getLaunchIntentForPackage 为 null 但 resolveActivity 能找到）
            try {
                Intent probe = new Intent(Intent.ACTION_MAIN);
                probe.addCategory(Intent.CATEGORY_LAUNCHER);
                probe.setPackage(pkg);
                android.content.pm.ResolveInfo ri = getPackageManager().resolveActivity(probe, 0);
                if (ri != null && ri.activityInfo != null) {
                    li = new Intent(Intent.ACTION_MAIN);
                    li.addCategory(Intent.CATEGORY_LAUNCHER);
                    li.setClassName(pkg, ri.activityInfo.name);
                    Logs.add("[打开] resolveActivity 兜底 → " + ri.activityInfo.name);
                }
            } catch (Throwable ignored) { }
        }
        if (li == null) {
            Logs.add("[!] 这台手机没装 " + c.appName() + "，请先安装它");
            return false;
        }
        li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        // 第一次直接拉（我们的界面还在前台，系统允许）
        try { startActivity(li); } catch (Throwable t) {
            Logs.add("[!] 自动打开失败（" + t.getMessage() + "）");
        }
        for (int k = 0; k < 10 && running; k++) {
            if (pkg.equals(curPkg())) { everTarget = true; Logs.add("[打开] 已进入 " + c.appName()); return true; }
            nap(700);
        }
        // 还不行：先回桌面再拉一次（有的机型第一次会被挡）
        Logs.add("[打开] 没打开，换个方式再试一次");
        try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (Throwable ignored) { }
        nap(800);
        try { startActivity(li); } catch (Throwable ignored) { }
        for (int k = 0; k < 10 && running; k++) {
            if (pkg.equals(curPkg())) { everTarget = true; Logs.add("[打开] 已进入 " + c.appName()); return true; }
            nap(700);
        }
        // v9.5：第三种拉法 —— 直接发 CATEGORY_LAUNCHER 的 MAIN intent（有的系统只认这条）
        Logs.add("[打开] 当前前台是 " + shortPkg() + "，再换一种方式拉一次");
        try {
            Intent t2 = new Intent(Intent.ACTION_MAIN);
            t2.addCategory(Intent.CATEGORY_LAUNCHER);
            t2.setPackage(pkg);
            t2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(t2);
        } catch (Throwable ignored) { }
        for (int k = 0; k < 12 && running; k++) {
            if (pkg.equals(curPkg())) { everTarget = true; Logs.add("[打开] 已进入 " + c.appName()); return true; }
            nap(600);
        }
        // v11.0：vivo / 小米这类机型会拦「后台拉起别的 App」，startActivity 会被静默丢掉
        // （不报错、也不打开，前台还停在桌面）。最稳的绕过办法：回桌面，直接点它的图标。
        Logs.add("[打开] 系统不让我直接拉起，改用桌面图标点开");
        if (tapLauncherIcon(c)) { Logs.add("[打开] 已通过桌面图标进入 " + c.appName()); return true; }
        Logs.add("[等待] 请手动点开 " + c.appName() + "，我在等（最多 25 秒）");
        Logs.add("[提示] 如果每次都打不开：设置 → 应用 → 刷金币助手 → 权限 → 打开「后台弹出界面 / 自启动」");
        for (int i = 0; i < 25 && running; i++) {
            if (pkg.equals(curPkg())) { everTarget = true; Logs.add("[打开] 已进入 " + c.appName()); return true; }
            nap(1000);
        }
        Logs.add("[!] 等不到 " + c.appName() + " 的前台界面，本轮放弃");
        return false;
    }

    /**
     * 回桌面，按名字找到 App 图标点开。
     * 这是 vivo/小米「拦截后台拉起」的兜底：点图标的启动请求来自桌面，系统不会拦。
     * 先在本页找，找不到就左右翻页，最后再从底部上滑打开应用抽屉再找一遍。
     */
    private boolean tapLauncherIcon(Cfg c) {
        String pkg = c.pkg();
        if (pkg.length() == 0) return false;
        String name = c.appName();
        String n2 = name.replace("极速版", "").replace("火山版", "").replace("剧场", "");
        String n3 = n2.length() >= 2 ? n2.substring(0, 2) : n2;
        // 第一轮只认全名（「抖音极速版」），避免把「抖音」主 App 当成目标点开
        String[] exact = new String[]{name};
        String[] fuzzy = new String[]{name, n2, n3};
        for (int round = 0; round < 2 && running; round++) {
            String[] use = round == 0 ? exact : fuzzy;
            boolean exactOnly = round == 0;
            try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (Throwable ignored) { }
            nap(1200);
            try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (Throwable ignored) { }
            nap(400);
            for (int page = 0; page < 5 && running; page++) {
                Logs.add("[打开] " + (exactOnly ? "找全名" : "找简称") + "·桌面第 " + (page + 1) + " 页，读到 " + nodes().size() + " 个节点");
                if (tapIconOnScreen(use, pkg, exactOnly)) return true;
                swipeTo(-1);          // 往左翻一页
                nap(950);
            }
            // 桌面翻完了还没找到：从底部上滑，打开应用抽屉（竖向滚动列表）
            try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (Throwable ignored) { }
            nap(600);
            swipeLine(W / 2, (int) (H * 0.90f), W / 2, (int) (H * 0.14f), 200);
            nap(1600);
            for (int page = 0; page < 8 && running; page++) {
                Logs.add("[打开] " + (exactOnly ? "找全名" : "找简称") + "·抽屉第 " + (page + 1) + " 屏，读到 " + nodes().size() + " 个节点");
                if (tapIconOnScreen(use, pkg, exactOnly)) return true;
                swipeLine(W / 2, (int) (H * 0.78f), W / 2, (int) (H * 0.28f), 340);
                nap(900);
            }
        }
        return false;
    }

    /** 在眼前这一屏上找 App 图标并点开；exactOnly=true 时只认全名。
     *  同一个名字在节点树里可能有多份（桌面预览藏在文件夹浮层后面），所以逐个试。 */
    private boolean tapIconOnScreen(String[] names, String pkg, boolean exactOnly) {
        invalidate();
        java.util.List<AccessibilityNodeInfo> hits = new java.util.ArrayList<AccessibilityNodeInfo>();
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String t = NodeUtil.txt(n).trim();
            if (t.length() < 2 || t.length() > 12) continue;
            boolean ok = false;
            for (String w : names) {
                if (w != null && w.length() >= 2 && t.equals(w)) { ok = true; break; }
            }
            if (ok) hits.add(n);
        }
        if (hits.isEmpty() && !exactOnly) {
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n)) continue;
                String t = NodeUtil.txt(n).trim();
                if (t.length() < 2 || t.length() > 12) continue;
                boolean ok = false;
                for (String w : names) {
                    if (w != null && w.length() >= 2 && t.indexOf(w) >= 0) { ok = true; break; }
                }
                if (ok) hits.add(n);
            }
        }
        if (hits.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            int c2 = 0;
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n)) continue;
                String t = NodeUtil.txt(n).trim();
                if (t.length() == 0 || t.length() > 12) continue;
                if (sb.indexOf(t) >= 0) continue;
                sb.append(t).append(" ");
                if (++c2 >= 8) break;
            }
            Logs.add("[打开] 这一屏没找到「" + names[0] + "」，看到的是：" + sb);
            return false;
        }
        int tried = 0;
        for (AccessibilityNodeInfo n : hits) {
            if (!running) return false;
            int hx = NodeUtil.cx(n), hy = NodeUtil.cy(n);
            if (hx <= 0 || hy <= 0) continue;
            if (tried++ >= 5) break;
            Logs.add("[打开] 点图标「" + NodeUtil.txt(n) + "」 " + hx + "," + hy + "（第 " + tried + " 个候选）");
            tapAt(hx, hy);
            boolean wrong = false;
            for (int k = 0; k < 5 && running; k++) {
                if (pkg.equals(curPkg())) { everTarget = true; return true; }
                String cp = curPkg();
                if (cp.length() > 0 && !isLauncher(cp) && !cp.equals(getPackageName())) wrong = true;
                nap(400);
            }
            if (wrong) {
                Logs.add("[打开] 点开的不是目标，回桌面重新找");
                try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (Throwable ignored) { }
                nap(800);
                return false;
            }
        }
        return false;
    }
    /** dir<0 往左翻一页（看右边那一页），dir>0 往右翻 */
    private void swipeTo(int dir) {
        try {
            int y = (int) (H * 0.45f);
            int x1 = dir < 0 ? (int) (W * 0.82f) : (int) (W * 0.18f);
            int x2 = dir < 0 ? (int) (W * 0.18f) : (int) (W * 0.82f);
            swipeLine(x1, y, x2, y, 260);
        } catch (Throwable ignored) { }
    }
    // ================= v11.0 隐形悬浮窗（拉起别的 App 的通行证） =================

    /**
     * 安卓 10 以后，后台 App 想拉起别的 App，系统会直接丢掉 startActivity 且不报错。
     * 唯一的正当代价最小的豁免是：本 App 有「悬浮窗」权限，并且屏幕上真的挂着一个窗口。
     * 所以这里挂一个 2×2 像素、不接收触摸的透明小窗——用户看不见，但系统认。
     */
    private android.view.View ovDot = null;

    private void showOverlayDot() {
        if (ovDot != null) return;
        try {
            if (!android.provider.Settings.canDrawOverlays(this)) {
                Logs.add("[悬浮窗] 没给悬浮窗权限，拉起 App 可能会被系统拦掉");
                return;
            }
            android.view.WindowManager wm = (android.view.WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm == null) return;
            ovDot = new android.view.View(this);
            int type = android.os.Build.VERSION.SDK_INT >= 26
                    ? android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : android.view.WindowManager.LayoutParams.TYPE_PHONE;
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                    2, 2, type,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                    android.graphics.PixelFormat.TRANSLUCENT);
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
            lp.x = 0;
            lp.y = 0;
            wm.addView(ovDot, lp);
            Logs.add("[悬浮窗] 隐形小窗已挂上，系统才会允许我拉起别的 App");
        } catch (Throwable t) {
            ovDot = null;
            Logs.add("[!] 隐形小窗挂不上（" + t.getMessage() + "）");
        }
    }

    private void hideOverlayDot() {
        if (ovDot == null) return;
        try {
            android.view.WindowManager wm = (android.view.WindowManager) getSystemService(WINDOW_SERVICE);
            if (wm != null) wm.removeView(ovDot);
        } catch (Throwable ignored) { }
        ovDot = null;
    }
    // ================= 守卫 =================

    /** 前台是不是目标 App */
    private boolean onTarget() {
        String t = target;
        if (t == null || t.length() == 0) return true;
        return t.equals(curPkg());
    }

    /** 确保在目标 App 里：先退，退不回来就重开。返回是否成功 */
    private boolean guard(Cfg c) {
        if (!running) return false;
        // v10.0：用户点了「修复」→ 我们要去系统设置页，这段时间彻底冻结
        if (HOLD) return waitHold(c);
        noteForeign(curPkg());
        if (onTarget()) { everTarget = true; return true; }
        // v10.0：前台是系统自己的页面（设置 / 权限 / 安装器）→ 等着，绝不按返回把它顶掉
        if (isSysUi(curPkg())) return waitSysPage(c);
        // v11.57：MIUI 的 systemui 插件页（miui.systemui.plugin）会盖在快手上面，点不动、读不到底栏。
        // 以前只在日志里刷「退出当前页面」×5 再盲点首页，条件不满足就一直卡着；这里直接返回 + 重开。
        String cpNow = curPkg();
        if (cpNow != null && (cpNow.startsWith("miui.systemui") || cpNow.startsWith("com.miui.systemui"))) {
            Logs.add("[守卫] 系统浮层「" + cpNow + "」，按一次返回再重开 " + c.appName());
            backOnce();
            if (!nap(800)) return false;
            return openApp(c);
        }
        // 前台包名是「我们自己的控制界面」：可能是你真打开了它，也可能是窗口事件抖了一下
        if (this.getPackageName().equals(curPkg())) {
            // v10.1：先等 0.9 秒确认，别被一闪而过的 onResume 冻住整段
            for (int i = 0; i < 6 && running; i++) {
                if (uiFreeze()) break;
                if (!nap(150)) return false;
            }
            if (!uiFreeze()) {
                Logs.add("[守卫] 控制界面闪了一下（没有真停在这里），不按返回，继续跑");
                if (onTarget()) return true;
                return openApp(c);
            }
            if (!pauseLogged) { pauseLogged = true; Logs.add("[暂停] 你打开了控制界面，自动化先冻住；切回目标 App 或关掉面板后自动继续"); }
            long t0 = System.currentTimeMillis();
            while (running && this.getPackageName().equals(curPkg()) && uiFreeze()) {
                if (System.currentTimeMillis() - t0 > 120000) break;
                try { Thread.sleep(150); } catch (InterruptedException e) { return false; }
            }
            pauseLogged = false;
            if (!running) return false;
            if (onTarget()) return true;
        }
        // v10.1：手机桌面按返回没用，直接重开，省掉 3 次白按
        if (isLauncher(curPkg())) {
            Logs.add("[守卫] 现在在手机桌面，直接重开 " + c.appName());
            return openApp(c);
        }
        Logs.add("[守卫] 跑到「" + shortPkg() + "」去了，退回 " + c.appName());
        for (int i = 0; i < 3 && running; i++) {
            backOnce();
            if (!nap(900)) return false;
            if (onTarget()) { Logs.add("[守卫] 已回到 " + c.appName()); return true; }
        }
        return openApp(c);
    }

    /** v11.47：记下「被跳转到的第三方 App」。守卫每轮都会看到前台包名，顺手记一笔，
     *  这样不用额外的读屏开销，也不会漏掉任何一个跳转落地 App。 */
    private void noteForeign(String p) {
        // v11.58：不再要求 expectJump——真机发现广告落地页（如微博）、宝箱面板里点开的 App
        // 都会在记账窗口之外切前台，旧门控直接漏记，于是「做完任务软件还留在后台」。
        // 现在只要不是本 App/目标 App/桌面/输入法/无图标组件，一律记下，做完统一关掉。
        if (p == null || p.length() == 0) return;
        if (target == null || target.length() == 0) return;   // v11.60：target 空窗期不记账，防目标 App 被误记
        if (p.equals(target)) return;
        if (p.equals(getPackageName())) return;      // 自己的控制界面
        try {
            if (isLauncher(p) || isSysUi(p)) return; // 桌面 / 系统页不归我们管
        } catch (Throwable ignored) { }
        // v11.49：输入法/系统组件没有桌面启动图标，绝不可能是任务跳转目标。
        // 实测：搜索任务弹出讯飞键盘时窗口事件会把 com.iflytek.inputmethod.miui 记成「落地 App」，
        // 任务做完就把用户输入法杀了——必须排除。
        try {
            String low = p.toLowerCase();
            if (low.contains("inputmethod") || low.contains(".ime")) return;
            // v11.62p：不再要求「能查到桌面入口」——支付宝/淘宝这类包在真机上
            // getLaunchIntentForPackage 常返回 null（包可见性），旧逻辑直接把最重要的跳转 App 漏记，
            // 于是「做完任务支付宝还在后台」。改成只排除系统/输入法/厂商壳，其余一律记账。
            if (low.startsWith("com.android.") || low.startsWith("com.google.")
                    || low.startsWith("com.miui") || low.startsWith("com.vivo")
                    || low.startsWith("com.bbk") || low.startsWith("com.oppo")
                    || low.startsWith("com.sec.") || low.startsWith("com.samsung")
                    || low.startsWith("com.coloros") || low.startsWith("com.oplus")
                    || low.contains("launcher") || low.contains("systemui")
                    || low.contains("permission") || low.contains("packageinstaller")) return;
        } catch (Throwable ignored) { }
        if (foreignPkgs.add(p)) Logs.add("[清理] 记下跳转落地 App：" + p + "（做完这个任务就关掉）");
    }

    /**
     * v11.57：读 App 的桌面显示名——最近任务的卡片上写的是这个名字。
     */
    private String appLabelOf(String p) {
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(p, 0);
            CharSequence cs = pm.getApplicationLabel(ai);
            return cs == null ? "" : cs.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * v11.57：在「最近任务」里把这个 App 的卡片向上划掉。
     * 用户报「跳转软件还是没清理干净」：以 App 身份执行 am force-stop 会被系统拒绝，
     * killBackgroundProcesses 在 MIUI 上也只是回收内存，App 仍挂着（实测喜番/淘宝/美团整晚常驻）。
     * 划掉最近任务卡片是**没有 root 时唯一确定有效**的关闭方式。
     * 返回 true = 划到了并已退回原界面；false = 清理最近任务里没这个卡片。
     */
    private boolean swipeRecentCard(String p) {
        return swipeRecentCard(p, false);
    }

    /** v11.60：allowTarget=true 只给 restartTarget 用；其余场景绝不划目标卡片 */
    private boolean swipeRecentCard(String p, boolean allowTarget) {
        if (p == null || p.length() == 0) return false;
        if (!allowTarget && p.equals(target)) return false;
        String label = appLabelOf(p);
        if (label.length() == 0) return false;
        try {
            performGlobalAction(GLOBAL_ACTION_RECENTS);
        } catch (Throwable ignored) {
            return false;
        }
        if (!nap(800)) return false;
        for (int i = 0; i < 4 && running; i++) {
            invalidate();
            AccessibilityNodeInfo hit = null;
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n)) continue;
                String np = n.getPackageName() == null ? "" : n.getPackageName().toString();
                if (!isLauncher(np) && !isSysUi(np) && !np.contains("recents")) continue;  // v11.60：只认系统最近任务界面
                String t = NodeUtil.txt(n);
                if (t.length() == 0 || t.length() > 20) continue;
                // v11.61：卡片名和 App 名常有一边是缩写（「通义千问」vs「千问」），双向包含都认，
                // 否则会出现「有时候关得掉、有时候找不到卡片」这种不稳定（用户报的）。
                if (!t.contains(label) && !(t.length() >= 2 && label.contains(t))) continue;
                Rect rr = NodeUtil.rect(n);
                if (rr.centerY() < H * 0.10f) continue;   // 顶部状态栏/标题不算
                hit = n;
                break;
            }
            if (hit != null) {
                Rect rr = NodeUtil.rect(hit);
                Logs.add("[清理] 最近任务里找到「" + label + "」卡片，向上划掉");
                swipeLine(rr.centerX(), Math.max((int) (H * 0.18f), rr.centerY() - (int) (H * 0.05f)),
                        rr.centerX(), 0, 260);
                if (!nap(600)) return false;
                try { performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable ignored) { }
                nap(350);
                return true;
            }
            if (!nap(600)) return false;
            if (i == 0) {
                swipeLine((int) (W * 0.85f), (int) (H * 0.5f), (int) (W * 0.25f), (int) (H * 0.5f), 320);
                if (!nap(500)) return false;
            }
        }
        // v11.61：找不到卡片时把最近任务里读到的文字记一条，便于对照标签（不是每次都能读到卡片文字）
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String np = n.getPackageName() == null ? "" : n.getPackageName().toString();
            if (!isLauncher(np) && !isSysUi(np) && !np.contains("recents")) continue;
            String t = NodeUtil.txt(n);
            if (t.length() == 0 || t.length() > 12) continue;
            if (sb.length() > 90) break;
            sb.append(t).append(" | ");
        }
        if (sb.length() > 0) Logs.add("[清理] 最近任务里的文字：" + sb);
        try { performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable ignored) { }
        nap(250);
        return false;
    }

    /**
     * v11.57：把被跳转的第三方 App 真正关掉（用户要求「做完一个就及时关闭软件，不要在后台占资源」）。
     * 顺序：系统 kill（有 root/部分 ROM 有效）→ am force-stop（兜底）→ **最近任务划卡片**（无 root 唯一有效）。
     */
    private void reapForeign(String why) {
        if (!running) return;
        if (foreignPkgs.isEmpty()) return;
        java.util.List<String> list = new java.util.ArrayList<String>(foreignPkgs);
        java.util.List<String> still = new java.util.ArrayList<String>();
        for (String p : list) {
            if (!running) return;
            if (p.equals(target)) continue;   // v11.60：绝不划掉目标 App 自己的卡片
            Logs.add("[清理] " + why + " → 关掉 " + p);
            boolean gone = false;
            for (int att = 0; att < 2 && !gone; att++) {
                try {
                    android.app.ActivityManager am =
                            (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
                    if (am != null) am.killBackgroundProcesses(p);
                } catch (Throwable ignored) { }
                try {
                    Runtime.getRuntime().exec(new String[]{"am", "force-stop", "--user", "0", p});
                } catch (Throwable ignored) { }
                if (!nap(200)) return;
                if (forceStopViaSettings(p)) {
                    Logs.add("[清理] " + p + " 已在系统里强行停止");
                    returnToTarget();
                    if (!nap(500)) return;
                } else if (swipeRecentCard(p)) {
                    Logs.add("[清理] " + p + " 已在最近任务里划掉");
                }
                // v11.64：不再「划完就当死了」——用 pidof 复核，还活着就再来一轮；
                // 两轮都还活着就记下来留到下一轮（系统限制的常驻进程是真的杀不掉）。
                if (!nap(400)) return;
                gone = !pkgRunning(p);
                if (gone) Logs.add("[清理] " + p + " 进程已消失（已复核）");
            }
            if (!gone) {
                Logs.add("[清理] " + p + " 没关掉，留到下一轮再清");
                still.add(p);
            }
            if (!nap(100)) return;
        }
        foreignPkgs.clear();
        foreignPkgs.addAll(still);
        // v11.68：没关掉的写进 prefs，下次开跑先接着清（旧版只放内存，进程一重启就忘了 → 「有时候老是没有清到」）
        try {
            android.content.SharedPreferences sp = getSharedPreferences("qlks", MODE_PRIVATE);
            if (still.isEmpty()) sp.edit().remove("leftover").apply();
            else sp.edit().putString("leftover", android.text.TextUtils.join(",", still)).apply();
        } catch (Throwable ignored) { }
        expectJump = false;                          // v11.48：这一项任务结束，记账窗口关闭
        nap(300);
    }

    /** v11.62：无 root 下最可靠的「真关掉」——系统应用信息页点「强行停止」→ 确定。
     *  最近任务划卡片要靠读卡片文字，实测菜鸟/闲鱼反复「没找到卡片」，用户报的「有时候关有时候不关」就是它。 */
    private boolean forceStopViaSettings(String p) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(android.net.Uri.parse("package:" + p));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        } catch (Throwable t) { return false; }
        // v11.62h：应用信息页是异步加载的，1.5 秒常常还没渲染出来 → 轮询最多 4 秒
        AccessibilityNodeInfo b = null;
        for (int i = 0; i < 8; i++) {
            try { Thread.sleep(500); } catch (Throwable ignored) { }
            invalidate();
            b = findExactN("强行停止");
            if (b == null) b = findExactN("结束运行");
            if (b != null) break;
        }
        if (b == null) {
            Logs.add("[清理] 应用信息页没找到「强行停止」，改走卡片");
            backOnce();
            nap(400);
            return false;
        }
        Logs.add("[清理] 应用信息页点「" + NodeUtil.txt(b) + "」");
        tapAt(NodeUtil.cx(b), NodeUtil.cy(b));
        boolean ok = false;
        for (int i = 0; i < 6; i++) {
            try { Thread.sleep(400); } catch (Throwable ignored) { }
            invalidate();
            AccessibilityNodeInfo d = findExactN("确定");
            if (d != null) { tapAt(NodeUtil.cx(d), NodeUtil.cy(d)); ok = true; break; }
        }
        if (!ok) Logs.add("[清理] 没等到确认框");
        try { Thread.sleep(800); } catch (Throwable ignored) { }
        boolean dead = !pkgRunning(p);
        Logs.add("[清理] " + p + (dead ? " 已停止" : " 还在跑"));
        return dead;
    }

    /** v11.62n：开跑时把上次遗留的跳转 App 装回待清理列表 */
    private void loadLeftoverForeign() {
        try {
            String s = getSharedPreferences("qlks", MODE_PRIVATE).getString("leftover", "");
            if (s == null || s.length() == 0) return;
            for (String q : s.split(",")) {
                q = q.trim();
                if (q.length() > 0) foreignPkgs.add(q);
            }
            if (!foreignPkgs.isEmpty()) Logs.add("[清理] 上次遗留 " + foreignPkgs.size() + " 个 App，开跑先清");
        } catch (Throwable ignored) { }
    }

    /** 调试入口：adb 广播 TEST_CLOSE 直接验证「强行停止」链路 */
    public void testClose(String p) {
        if (p == null || p.length() == 0) return;
        boolean ok = forceStopViaSettings(p);
        Logs.add("[外部] 关闭结果 " + p + " = " + ok);
        returnToTarget();
    }

    /** 从系统设置页回到目标 App（清理完必须立刻回到刷金币界面，不能停在任何系统页） */
    private void returnToTarget() {
        try {
            Intent li = getPackageManager().getLaunchIntentForPackage(target);
            if (li != null) {
                li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                startActivity(li);
                nap(700);
                return;
            }
        } catch (Throwable ignored) { }
    }

    /** v11.49：查这个包还有没有活着的进程（pidof 只读，不依赖系统权限） */
    private boolean pkgRunning(String p) {
        try {
            Process pr = Runtime.getRuntime().exec(new String[]{"sh", "-c", "pidof " + p});
            java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(pr.getInputStream()));
            String line = br.readLine();
            br.close();
            pr.waitFor();
            return line != null && line.trim().length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private String shortPkg() {
        String p = curPkg();
        if (p == null || p.length() == 0) return "未知界面";
        return p;
    }

    /** 等用户把系统设置页弄完（冻结期间不做任何点击） */
    private boolean waitHold(Cfg c) {
        if (!pauseLogged) {
            pauseLogged = true;
            Logs.add("[暂停] 你去了系统设置页，自动化全程等着，不会按返回、不会抢回前台");
        }
        long t0 = System.currentTimeMillis();
        while (running && HOLD) {
            if (System.currentTimeMillis() - t0 > 900000L) break; // 15 分钟上限，防止永久卡死
            try { Thread.sleep(150); } catch (InterruptedException e) { return false; }
        }
        pauseLogged = false;
        if (!running) return false;
        return onTarget() || openApp(c);
    }

    /** 等用户离开系统页面：需要你动手的页面长等，一闪而过的浮层短等 */
    private boolean waitSysPage(Cfg c) {
        boolean user = isUserPage(curPkg());
        final long cap = user ? 600000L : 5000L;
        if (!pauseLogged) {
            pauseLogged = true;
            Logs.add(user
                    ? "[暂停] 系统页面「" + shortPkg() + "」在前台，等你操作完再继续"
                    : "[暂停] 系统浮层「" + shortPkg() + "」挡了一下，等它自己消失");
        }
        long t0 = System.currentTimeMillis();
        while (running && !HOLD && isSysUi(curPkg())) {
            if (System.currentTimeMillis() - t0 > cap) break;
            try { Thread.sleep(150); } catch (InterruptedException e) { return false; }
        }
        pauseLogged = false;
        if (!running) return false;
        if (HOLD) return waitHold(c);
        if (onTarget()) { everTarget = true; return true; }
        return true;
    }

    // ================= 做任务 =================

    private static final String[] BTN_DO = {
            "去领取", "立即领取", "去抽奖", "去瓜分", "领金币", "去逛逛", "去观看",
            "去阅读", "去看看", "去完成", "去看剧", "领取奖励", "点击领取"};

    /** 这一行标题里出现这些词，就整行不点（危险操作 / 游戏 / 拉人头 / 要下载安装）。
     *  v11.34：**去掉了 淘宝/支付宝/京东 等 App 名**——用户要求做「软件跳转领金币」任务，
     *  跳转目标就是这些 App，跳转任务的行标题会带 App 名，不能再拦。跳转本身只跳过去待几秒，
     *  危险按钮由目标 App 内的 DANGER 词表和守卫兜底。 */
    private static final String[] ROW_SKIP = {
            "搜索", "下载", "安装", "桌面", "添加快捷", "领钱助手", "邀请", "分享", "关注",
            "直播", "游戏", "充值", "借款", "保险", "贷款", "信用卡", "外卖", "打车",
            "酒店", "机票", "招聘", "课程", "银行卡", "手机号", "绑定", "授权", "订阅",
            "投币", "瓜分", "PK", "对战", "萌宠", "抽奖", "转盘", "彩票", "开店", "商家", "团购", "翻倍", "带货", "店铺",
            "邀", "领养", "抓鸭", "开通", "会员", "助力", "新人", "好友", "福利社", "养鸡", "种树",
            "盲盒", "摇一摇", "转一转", "刮刮乐",
            // v11.34：小米任务中心实测漏网的危险/游戏任务——「绑卡立得」（绑银行卡）、「掼蛋对局」（牌类游戏）
            "绑卡", "掼蛋", "对局", "麻将", "斗地主"};

    /** 一行任务：左边标题 + 右边按钮 */
    private static class Row {
        String title, btn, key;
        int bx, by;
        boolean simple;   // v11.39：pickRow 判定的简单任务标志，afterTask 据此走跳转计时（修「打开X」跳转任务奖励丢失）
        int sec;          // v11.57：任务要求观看的秒数（0=行里没写时长）
    }

    /** 明确不能点的按钮文字（点了一下就跳走/要付钱/要授权） */
    private static final String[] BTN_BAD = {
            "去邀请", "去开通", "去下载", "去安装", "去支付", "去充值", "去借款", "去申请",
            "去认证", "去绑定", "去登录", "去授权", "去领养", "去抓鸭", "去PK", "去助力",
            "去购买", "去下单", "去分享", "去关注", "去开播", "去提现", "去实名", "去添加",
            "去签约", "去激活", "去贷款", "去办卡", "去预约", "去报名", "去加盟", "去投保",
            "去打开", "去逛逛", "去参与", "去体验", "去兑换", "去查看", "点击切换", "切换性别"};
    private static final String[] BTN_HEAD = {"去", "领", "立即", "点击", "签到", "开宝箱", "拆"};

    private boolean isDoButton(String t) {
        if (t.length() == 0 || t.length() > 8) return false;
        if (t.startsWith("收藏") || t.startsWith("已收藏")) return false;
        // 图片 base64 / 资源名会被读成文字，长得像按钮，绝不能点
        if (t.indexOf("AAAA") >= 0 || t.startsWith("resource.") || t.startsWith("XGc")) return false;
        if (NodeUtil.containsAny(t, BTN_BAD)) return false;
        if (NodeUtil.indexOfAny(t, BTN_DO) >= 0) return true;
        for (String h : BTN_HEAD) if (t.startsWith(h)) return true;
        return false;
    }

    private void doTasks(Cfg c) {
        if (!guard(c)) return;
        Logs.add("[任务] 去金币任务页");
        if (!earnStrict()) {
            if (!enterEarn(c)) { Logs.add("[任务] 没进到金币任务页，跳过"); return; }
        }
        if (!nap(1500)) return;

        HashSet<String> done = new HashSet<String>();
        skipLogged.clear();   // v11.57：新一轮任务重新允许记录跳过日志
        int got = 0, idle = 0, noRead = 0;
        int scrollDir = 1;   // v11.36：1=往下翻，-1=往上翻（找不到行时换方向）
        // v11.46：记录翻过的页面（去掉数字后的文字签名）。翻回看过的页面说明这一屏找完了，
        // 立刻结束，避免「往下翻 8 次又往上翻 8 次」来回空滑（用户报的「一直滑动」）。
        HashMap<String, Integer> seenPage = new HashMap<String, Integer>();
        int searchReps = 0;   // v11.62c：「搜索看广告 0/100」这类按次计数的任务，同一轮允许连做 3 次
        // v11.47：上一轮处理弹窗/签到时的页面签名。同一屏不重复清弹窗、不重复扫签到，
        // 省掉每做一项任务都要白读 3~6 次屏的开销（用户报的「做任务效率很差」）。
        String lastPageSig = "";
        // v11.50：签到/睡前已经在 dailyExtrasStage 全量扫过一遍，主循环里再扫只补一次（新冒出来的），
        // 之后不再扫——每轮都扫 3~4 屏正是用户说的「一直滑动、效率差」。
        boolean dailyScanned = false;
        long deadline = System.currentTimeMillis() + 8 * 60 * 1000L;
        // 签到 / 睡前的入口在「视频流左上角红包」打开的金币页里，不在底栏「去赚钱」页。
        // 所以任务一开始先去那个页面把这两件事做掉，再回来做普通任务。
        // v11.51：签到/睡前是「每日」任务，一轮跑完下一轮又扫 3~4 屏纯属白滑（实测每轮白花 13~20 秒）。
        // 每个运行周期最多扫一次，跨 3 小时再补扫一次（防止挂夜跑错过第二天的签到）。
        if (System.currentTimeMillis() - dailyStageAt > 3 * 3600 * 1000L) {
            dailyStageAt = System.currentTimeMillis();
            dailyExtrasStage(c, done);
        }
        // v11.36：签到/睡前阶段会把任务列表滚到底部（实测），喜番/搜索这些行在列表上方，
        // 主循环从底部开始只能反复读到底部那几行、简单任务永远选不到。开始前先往上翻回顶部。
        // v11.46：签到/睡前阶段会把列表滚到底，必须翻 3 次才回得到顶部（添加组件/喜番这些行在顶部）；
        // 每次只等 400ms（读屏本身 2~4 秒，足够页面滚动到位），别为了省一次滑动把顶部任务漏掉。
        for (int k = 0; k < 3 && running; k++) {
            scrollUp();
            if (!nap(400)) return;
        }
        invalidate();
        while (running && got < 24 && System.currentTimeMillis() < deadline) {
            // v11.34：每轮刷心跳——旧版做任务时长时间不 mark()，看门狗误判「卡住」重开 App
            // （华为实测：任务流里触发一次「恢复后继续」）。
            mark("做任务 已做 " + got + " 项");
            if (!guard(c)) return;
            // v11.48：上一项如果当时还在第三方 App 里（没法安全杀），回到任务页这一轮补一次清理
            reapForeign("回合开始补清理");
            long s0 = stuckCount;          // v9.6：从循环开头算，earnStrict 里的超时也算上
            if (escapeNoisePage()) continue;
            if (!earnStrict()) {
                Logs.add("[任务] 不在金币页，重新进");
                if (!enterEarn(c)) { Logs.add("[任务] 进不回去，结束"); break; }
                if (!nap(1200)) return;
            }
            if (lastReadStale) {
                Logs.add("[任务] 画面快照已过期，刷新后再选，不点旧按钮");
                invalidate();
                if (!nap(800)) return;
                continue;
            }
            // v11.47：弹窗清理和签到扫描只在「页面变了」时做一次。
            // 旧版每做完一项任务都固定跑一遍 closePopups（最多 3 次读屏）+ doDailyExtras（2 次全量扫），
            // 单项白花 5~10 秒，这就是用户看到的「效率很差」。
            String sigNow = scrollSig(pageTextN());
            if (!sigNow.equals(lastPageSig)) {
                lastPageSig = sigNow;
                closePopups();
                if (!running) return;
                // 每日签到 / 睡前领金币：按钮不是「去XX」格式，普通任务行识别不到，单独处理
                if (!dailyScanned) {
                    dailyScanned = true;
                    if (doDailyExtras(c, done)) continue;
                }
            }
            // v11.47：喜番是用户点名要做的任务，同一屏里先挑喜番，挑不到再做别的（修「看不了喜番」）
            Row r = pickRow(done, c, "喜番");
            if (r == null) r = pickRow(done, c);
            if (r == null) {
                // v11.61：遮罩/弹窗遮住任务列表时，旧逻辑只会「往下翻」——翻不动也不识别，卡在那儿。
                // 这里先看页面有没有弹窗标记，认出就先关掉再继续找（同一段文字只试一次，防死循环）。
                String ptx = pageTextN();
                if (NodeUtil.containsAny(ptx, new String[]{"关闭", "跳过", "以后再说", "我知道了", "暂不", "放弃"})
                        && !ptx.equals(popupWatchSig)) {
                    popupWatchSig = ptx;
                    Logs.add("[弹窗] 认出遮罩/弹窗，先关掉再找任务");
                    closePopups();
                    if (!running) return;
                    continue;
                }
                if (stuckCount > s0) {
                    // 这一屏读不出来（目标 App 卡），别再拿旧画面瞎翻，回首页重新进金币页
                    Logs.add("[任务] 这一屏读不出来，先回首页再重新进金币页");
                    if (!tapHomeTab()) tapHomeTabBlind();
                    if (!nap(1500)) return;
                    invalidate();
                    if (!enterEarn(c)) { Logs.add("[任务] 回不去金币页，结束这一轮"); break; }
                    if (!nap(2000)) return;
                    idle = 0;
                    continue;
                }
                if (nodes().isEmpty()) {
                    if (++noRead > 6) { Logs.add("[任务] 一直读不到画面，这一轮先结束"); break; }
                    Logs.add("[任务] 画面还没加载出来，等 2 秒再看（第 " + noRead + " 次）");
                    if (!nap(2000)) return;
                    invalidate();
                    continue;
                }
                noRead = 0;
                // v11.46：翻页签名（去数字）。翻回看过的页面 = 这一屏能做的已经找完，立刻收工；
                // 旧版只看「文字完全一样」，列表带金币数/倒计时时签名永远不同，会空翻十几秒。
                String curSig = scrollSig(pageTextN());
                Integer sigN = seenPage.get(curSig);
                int sigCount = sigN == null ? 0 : sigN;
                seenPage.put(curSig, sigCount + 1);
                if (sigCount >= 2) {
                    Logs.add("[任务] 同一页翻回来两次，这一屏能做的都做了");
                    break;
                }
                if (++idle > 5) { Logs.add("[任务] 这一页能做的都做了"); break; }
                // v11.36：往下翻没进展（列表已到底部，或简单任务在上方）时改往上翻，
                // 否则会反复读到同几行、喜番/搜索永远选不到。
                if (scrollDir == 1 && idle >= 3) {
                    Logs.add("[任务] 往下翻没进展，往上翻再找");
                    scrollUp();
                    scrollDir = -1;
                    idle = 0;
                } else {
                    Logs.add(scrollDir == -1 ? "[任务] 往上翻找" : "[任务] 这屏没有能做的，往下翻");
                    if (scrollDir == -1) scrollUp(); else scrollDown();
                }
                if (!nap(600)) return;
                invalidate();
                continue;
            }
            idle = 0;
            noRead = 0;
            seenPage.clear();   // v11.46：做成一项后列表变了，重新开始记录翻页
            boolean repeatable = r.title.contains("搜索") && searchReps < 3;
            if (repeatable) searchReps++; else done.add(r.key);
            got++;
            lastSimple = r.simple;   // v11.39：用 pickRow 判定结果（含「打开X看N秒」跳转任务），不要对截断标题重算关键词
            lastXifan = r.title.contains("喜番");                       // v11.36：喜番页只等不点
            lastSearch = r.title.contains("搜索");                       // v11.36：搜索页要走搜索流程
            lastFeedTask = r.title.contains("刷视频");                   // v11.37：打开刷视频，留在视频流看
            lastLingqian = r.title.contains("领钱助手");                 // v11.37：加桌面快捷方式→领金币→删组件
            lastBrowse = r.title.contains("浏览") || r.title.contains("逛") || r.title.contains("短剧") || r.title.contains("同城") || r.title.contains("观看"); // v11.62
            lastTaskSec = r.sec;                 // v11.57：任务写的观看时长（喜番/看N秒 按它看满）
            expectJump = r.simple;               // v11.48：跳转任务开始记账，落地 App 任务做完就关掉
            Logs.add("[任务 " + got + "] " + trim(r.title) + " →「" + r.btn + "」");
            tapAt(r.bx, r.by);
            // v11.61：等 1.2 秒让页面开始跳转就够（旧 2 秒 × 每项任务是白等）
            if (!nap(1200)) return;
            invalidate();
            afterTask(c);
            // v11.47：做完这一项，立刻把刚刚跳转过去的第三方 App 从后台关掉，别让它常驻占资源
            reapForeign("做完第 " + got + " 项");
            lastSimple = false;
            lastXifan = false;
            lastSearch = false;
            lastFeedTask = false;
            lastLingqian = false;
            lastBrowse = false;
            lastTaskSec = 0;
        }
        if (running) Logs.add("[任务] 一共做了 " + got + " 项");
    }

    /** 任务开始前：逐屏找「每日签到」「睡前领金币」并做掉，再回任务页做普通任务 */
    private void dailyExtrasStage(Cfg c, HashSet<String> done) {
        if (done.contains("ext:checkin") && done.contains("ext:sleep")) return;
        // v11.73：签到/睡前是「每天一次」的活，旧版每轮开跑都全量扫 3~4 屏（实测多花 20 秒）。
        // 当天做完就记下来，后面再开跑直接跳过；过了 20 点睡前任务才出现，没到点先不缓存。
        String dayKey = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                .format(new java.util.Date());
        android.content.SharedPreferences sp = getSharedPreferences("qlks", MODE_PRIVATE);
        if (dayKey.equals(sp.getString("dailyDone", ""))) {
            done.add("ext:checkin");
            done.add("ext:sleep");
            return;
        }
        Logs.add("[每日] 先找签到/睡前任务");
        // 签到、睡前都在「视频流左上角红包」打开的金币页里，优先去那页找
        if (enterCoinPage(c)) {
            for (int i = 0; i < 3 && running; i++) {
                if (!doDailyExtras(c, done)) break;
                if (!nap(1300)) return;
            }
        }
        if (done.contains("ext:checkin") && done.contains("ext:sleep")) return;
        // 兜底：回任务页从上往下滚着找（v11.37：华为上滚一下就把金币页带走了，
        // 每滚一次都验屏，被带走了就停，别继续滚出一堆无效动作）
        for (int k = 0; k < 2 && running; k++) {
            scrollUp();
            if (!nap(500)) return;
            invalidate();
            if (!earnStrict()) break;
        }
        invalidate();
        for (int page = 0; page < 3 && running; page++) {
            if (!earnStrict() && !enterEarn(c)) break;
            for (int i = 0; i < 2 && running; i++) {
                if (!doDailyExtras(c, done)) break;
                if (!nap(1200)) return;
            }
            if (done.contains("ext:checkin") && done.contains("ext:sleep")) break;
            Logs.add("[每日] 这一屏没有，往下翻找");
            scrollDown();
            if (!nap(1000)) return;
            invalidate();
            if (!earnStrict()) break;
        }
        Logs.add("[每日] 签到/睡前这一轮处理完");
        try {
            int hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
            if (done.contains("ext:checkin") && (done.contains("ext:sleep") || hr < 20)) {
                sp.edit().putString("dailyDone", dayKey).commit();
            }
        } catch (Throwable ignored) { }
    }

    /** 每日签到 / 睡前领金币：这两个按钮不是「去XX」格式，单独识别，各做一次 */
    private boolean doDailyExtras(Cfg c, HashSet<String> done) {        if (lastReadStale) return false;
        // ① 每日签到（任务行「连续签到14天…」右边是「查看日历」）
        if (!done.contains("ext:checkin")) {
            AccessibilityNodeInfo n = findExtraButton(
                    new String[]{"查看日历", "去签到", "立即签到", "签到领金币"},
                    new String[]{"签到", "日历"},
                    new String[]{"广告", "今日已签到", "明天再来", "支付宝", "淘宝", "菜鸟"});
            if (n != null) {
                done.add("ext:checkin");
                Logs.add("[签到] 点「" + trim(NodeUtil.txt(n)) + "」进签到页");
                tapNode(n);
                if (!nap(3000)) return true;
                doCheckin(c);
                backToEarn(c);
                return true;
            }
        }
        // ② 睡前领金币（20:00 之后那一行的按钮才变成「待睡觉」）
        if (!done.contains("ext:sleep")) {
            AccessibilityNodeInfo n = findExtraButton(
                    new String[]{"待睡觉", "去睡觉", "立即睡", "去入睡", "领睡觉金币"},
                    new String[]{"睡觉", "入睡", "晚安"},
                    new String[]{"广告", "20:00后", "后可睡", "支付宝", "淘宝", "菜鸟"});
            if (n != null) {
                done.add("ext:sleep");
                Logs.add("[睡前] 点「" + trim(NodeUtil.txt(n)) + "」");
                tapNode(n);
                if (!nap(3000)) return true;
                doSleep(c);
                backToEarn(c);
                return true;
            }
        }
        return false;
    }

    /** 在任务行里找指定按钮：按钮文字匹配 + 同一行标题含关键词 + 整行没有禁用词 */
    private AccessibilityNodeInfo findExtraButton(String[] btnWords, String[] rowWords, String[] rowNo) {
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
            String t = NodeUtil.txt(n);
            if (t.length() == 0 || t.length() > 8) continue;
            if (!NodeUtil.containsAny(t, btnWords)) continue;
            if (isDanger(t)) continue;
            Rect r = NodeUtil.rect(n);
            // 签到「查看日历」、睡前「待睡觉」这些文案是唯一的，不强制必须在最右侧
            if (r.centerX() < W * 0.45 || r.centerY() > H * 0.90) continue;
            String row = rowText(r.centerY(), r.centerX());
            if (!NodeUtil.containsAny(row, rowWords)) continue;
            if (NodeUtil.containsAny(row, rowNo)) continue;
            if (NodeUtil.containsAny(row, NEVER)) continue;
            return n;
        }
        return null;
    }

    /** 签到页：点「立即签到 / 签到」并收下奖励，全程只点节点，不点任何外跳按钮 */
    private void doCheckin(Cfg c) {
        for (int i = 0; i < 3 && running; i++) {
            closePopups();          // v11.33：先关「明日签到可领」等弹窗，否则按钮被挡住会重复点
            if (handleTaskPopup(c)) continue;
            invalidate();
            AccessibilityNodeInfo n = findInTargetExact(new String[]{"立即签到", "签到领金币", "点击签到", "去签到"});
            if (n == null) {
                // 有的版本按钮就叫「签到」：只认右侧那个短按钮，别点标题
                for (AccessibilityNodeInfo x : nodes()) {
                    if (!NodeUtil.onScreen(x) || !NodeUtil.inPkg(x, target)) continue;
                    if (!"签到".equals(NodeUtil.txt(x))) continue;
                    if (NodeUtil.rect(x).centerX() < W * 0.60) continue;
                    n = x;
                    break;
                }
            }
            if (n == null) break;
            if (isDanger(NodeUtil.txt(n))) break;
            Logs.add("[签到] 点「" + trim(NodeUtil.txt(n)) + "」");
            tapNode(n);
            if (!nap(2200)) return;
            invalidate();
            AccessibilityNodeInfo ok = findInTarget(new String[]{"开心收下", "知道了", "好的", "确定", "收下"});
            if (ok != null) {
                Logs.add("[签到] 收下「" + trim(NodeUtil.txt(ok)) + "」");
                tapNode(ok);
                if (!nap(1400)) return;
            }
            invalidate();
            if (!pageTextN().contains("签到")) break;
        }
        Logs.add("[签到] 签到页处理完");
    }

    /** 睡前页：点「开始睡觉 / 立即入睡」并收下奖励 */
    private void doSleep(Cfg c) {
        for (int i = 0; i < 3 && running; i++) {
            if (handleTaskPopup(c)) continue;
            invalidate();
            AccessibilityNodeInfo n = findInTarget(new String[]{"开始睡觉", "立即入睡", "开始入睡", "立即睡觉", "开始睡", "睡前领金币"});
            if (n == null) { claimReward(); break; }
            if (isDanger(NodeUtil.txt(n))) break;
            Logs.add("[睡前] 点「" + trim(NodeUtil.txt(n)) + "」");
            tapNode(n);
            if (!nap(2500)) return;
            invalidate();
            AccessibilityNodeInfo ok = findInTarget(new String[]{"开心收下", "知道了", "好的", "确定", "收下"});
            if (ok != null) {
                Logs.add("[睡前] 收下「" + trim(NodeUtil.txt(ok)) + "」");
                tapNode(ok);
                if (!nap(1400)) return;
            }
        }
        Logs.add("[睡前] 睡前页处理完");
    }

    /** 签到/睡前页处理完，回到金币任务页（最多 3 次，不连按返回） */
    private void backToEarn(Cfg c) {
        for (int i = 0; i < 3 && running; i++) {
            if (handleTaskPopup(c)) continue;
            invalidate();
            if (earnStrict()) return;
            Logs.add("[签到/睡前] 返回任务页（第 " + (i + 1) + " 次）");
            backOnce();
            if (!nap(1600)) return;
        }
    }

    /** 按「整行」判断：右边有领取按钮 + 左边标题看着能点，才返回 */
    private Row pickRow(HashSet<String> done, Cfg c) { return pickRow(done, c, null); }

    /** v11.47：must 不为空时只挑「行文字里含这个词」的任务，用来让用户点名的任务优先做
     *  （喜番这种任务在列表上方，旧版经常被别的行先抢掉）。 */
    /** v11.57：同一行任务的「跳过」只记一次，避免日志被重复行淹掉（功能不变） */
    private void skipLog(String row, String msg) {
        if (skipLogged.add(norm(row))) Logs.add(msg);
    }

    private Row pickRow(HashSet<String> done, Cfg c, String must) {
        if (lastReadStale) return null;
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String t = NodeUtil.txt(n);
            // v11.37：「去添加 / 去打开」原本在 BTN_BAD 里被硬拦，但用户要求做
            // 「添加领钱助手到桌面（按钮=去添加）」和「打开刷视频（按钮=去打开）」两个任务。
            // 这里先放行，后面按行文字判断：只有白名单简单任务的行才点，其它行照旧拒。
            boolean addOpen = t.equals("去添加") || t.equals("去打开");
            if (!isDoButton(t) && !addOpen) continue;
            if (!NodeUtil.inPkg(n, target)) continue;
            Rect rb = NodeUtil.rect(n);
            if (rb.centerX() < W * 0.60) continue;        // 只要右侧按钮
            if (rb.centerY() > H * 0.90) continue;        // 底栏不要
            if (isDanger(t)) continue;
            // 「领福利 / 领金币 / 立即领取」是激励广告入口，交给广告阶段处理，任务阶段不点
            if (t.equals("领福利") || t.equals("领金币") || t.equals("立即领取")) continue;
            String row = rowText(rb.centerY(), rb.centerX());
            if (row.length() == 0) continue;
            // v11.62c：图片节点会把资源名当文字读出来（item_image_27），标题认不出就别点，免得点错任务
            if (row.startsWith("item_") || row.contains("item_image") || t.startsWith("item_")) continue;
            // v11.63c：首页快捷工具条（扫一扫/快手小店/常用功能）和侧边栏残留会被 rowText 拼进任务行，
            // 生出一串假任务（19:17 连点 4 次「去搜索」就是它），真任务被挤掉。
            if (row.contains("扫一扫") || row.contains("常用功能") || row.contains("侧边栏")) continue;
            // v11.56：顶部「金币 8842 瓜分百亿 现金:17.22」状态条也带「去搜索」，被误当跳转任务白等 100 秒
            if (row.contains("瓜分百亿") || row.contains("现金:")) continue;
            if (rb.centerY() < H * 0.10f) continue;
            if (row.contains("40分钟")) continue;   // 长时观看会挡住当日签到和广告打卡，本轮先跳过
            if (must != null && !row.contains(must)) continue;
            // v11.37：用户指定做 **喜番 / 跳转 / 搜索 / 刷视频 / 领钱助手** 五类简单任务，
            // 命中 ROW_SKIP 也放行；**金币低于 80 的任务一律不做（简单任务同样适用）**。
            boolean simple = isSimpleTask(row);
            if (addOpen && !simple) continue;   // 非白名单行上的「去添加/去打开」照旧拒
            if (NodeUtil.containsAny(row, ROW_SKIP) && !simple) continue;
            int reward = rewardOf(row);
            // v11.47：用户点名要做的五类简单任务不再卡 80 金币门槛。
            // 喜番任务常见 60~70 金币，旧逻辑按「低于 80 不做」全筛掉 —— 用户报的「看不了喜番」就是这条造成的。
            if (reward > 0 && reward < 80 && !simple) {
                skipLog(row, "[任务] 跳过低金币任务（" + reward + " 金币）：「" + trim(row) + "」");
                continue;
            }
            if (!simple) {
                skipLog(row, "[任务] 非简单任务（只做喜番/跳转/搜索/刷视频/领钱助手），跳过：「" + trim(row) + "」");
                continue;
            }
            if (!c.ads && row.contains("广告") && !simple) continue;   // 没勾「看广告」就不碰广告任务（简单任务除外：搜索看广告的完成动作只是搜一次，用户要的就是做它）
            if (NodeUtil.containsAny(row, NEVER)) continue;
            if (done.contains(norm(row))) continue;
            Row r = new Row();
            r.key = norm(row);
            r.title = row.length() > 22 ? row.substring(0, 22) : row;
            r.btn = t;
            r.bx = rb.centerX();
            r.by = rb.centerY();
            r.simple = simple;   // v11.39：把 pickRow 的判定结果带给 afterTask（含「打开X看N秒」跳转任务）
            r.sec = taskSecondsOf(row);   // v11.57：记住任务写了要看多久，喜番按它看满
            return r;
        }
        return null;
    }

    /** v11.57：从任务行里读「看N分钟 / N秒」——决定这条任务至少要停留多久。
     *  以前喜番固定等 80 秒，任务写「看剧1分钟」时刚好被加载和跳转吃掉几秒，到点拉回还没算完成（用户实测没完成）。 */
    private int taskSecondsOf(String row) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d{1,2})\\s*分钟").matcher(row);
            if (m.find()) return Integer.parseInt(m.group(1)) * 60;
            m = java.util.regex.Pattern.compile("(\\d{1,3})\\s*秒").matcher(row);
            if (m.find()) return Integer.parseInt(m.group(1));
        } catch (Throwable ignored) { }
        return 0;
    }

    /** v11.37 用户最新指定：做 **喜番（看剧）/ 跳转（软件跳转）/ 搜索（搜索看广告）/
    *  刷视频（打开刷视频看一段时间）/ 领钱助手（加桌面快捷方式→桌面点它领金币→删组件）** 五类简单任务，
    *  游戏/绑卡/饭补/连续打卡等一律不做。
    *  「跳转」= 点击软件跳转领金币（含「打开X看N秒/分钟」型）。 */
    private static final String[] SIMPLE_TASK = {
            "喜番", "跳转", "搜索", "刷视频", "领钱助手", "浏览", "逛", "短剧", "同城"
    };

    /** v11.33：白名单 = 关键词命中，或「打开某App看N秒/N分钟」这类短时跳转任务（用户要求做跳转领金币）。
     *  40 分钟以上的长时任务在 pickRow 里已先行排除。 */
    private boolean isSimpleTask(String row) {
        if (row == null) return false;
        if (NodeUtil.containsAny(row, SIMPLE_TASK)) return true;
        if (row.contains("打开") && (row.contains("秒") || row.contains("分钟")) && !row.contains("40分钟")) return true;
        return false;
    }

    /** 从任务行文字里解析金币数额：匹配「300金币 / 得300 / 300元」这类，解析不到返回 0（不跳过） */
    private static int rewardOf(String row) {
        if (row == null || row.length() == 0) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,6})\\s*(?:金币|元)").matcher(row);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Throwable ignored) { }
        }
        // 「得300金币」的变体：数字后紧跟金币（上面已覆盖）；再兜底「N金币」无空格
        m = java.util.regex.Pattern.compile("(\\d{1,6})金币").matcher(row);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Throwable ignored) { }
        }
        return 0;
    }

    /** 把按钮左边、同一行的文字拼起来，用来判断这一行是什么任务 */
    private String rowText(int cy, int bx) {
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            if (!NodeUtil.inPkg(n, target)) continue;
            String t = NodeUtil.txt(n);
            if (t.length() == 0) continue;
            Rect r = NodeUtil.rect(n);
            if (r.left >= bx) continue;
            if (Math.abs(r.centerY() - cy) > 95) continue;
            if (r.centerX() > W * 0.62) continue;
            if (sb.indexOf(t) >= 0) continue;
            if (t.length() <= 1) continue;
            boolean allDigit = true;
            for (int i = 0; i < t.length(); i++) {
                char ch = t.charAt(i);
                if ((ch >= '0' && ch <= '9') || ch == ' ' || ch == ':' || ch == '.' || ch == '/' || ch == '%') continue;
                allDigit = false; break;
            }
            if (allDigit) continue;
            sb.append(t).append(' ');
            if (sb.length() > 60) break;
        }
        return sb.toString().trim();
    }

    /** 处理打卡页上的任务选择弹窗；返回 true 表示本轮已经处理，调用方应重新验屏。 */
    private boolean handleTaskPopup(Cfg c) {
        String t = pageTextN();
        AccessibilityNodeInfo videoGo = findInTargetExact(new String[]{"去看视频"});
        if ((videoGo != null && t.contains("可任选")) || t.contains("今日视频任务")) {
            Logs.add("[任务] 关闭 40 分钟视频弹窗，不点付费快速通");
            tapAt((int) (W * 0.93f), (int) (H * 0.443f));
            nap(1200);
            return true;
        }
        if (t.contains("今日广告任务") || t.contains("广告完成任务")
                || findInTargetExact(new String[]{"去看看广告", "去看广告"}) != null) {
            AccessibilityNodeInfo go = c.ads
                    ? findInTargetExact(new String[]{"去看看广告", "去看广告", "立即观看"}) : null;
            if (go != null) {
                Logs.add("[广告] 点任务弹窗「" + trim(NodeUtil.txt(go)) + "」");
                tapNode(go);
                if (!nap(2800)) return true;
                waitAd(c, false, true);
            } else {
                Logs.add("[广告] 没有免费观看按钮，按一次返回关闭，不点快速通");
                backOnce();
                nap(1200);
            }
            return true;
        }
        // v11.32：挽留弹窗（「确认要离开吗 / 做任务得翻倍奖励 / 1600金币 / 离开 | 去看广告」，
        // 错2 视频里卡 50 秒的就是它）。金币导向：勾了看广告就点「去看广告」进广告流程拿金币，
        // 绝不点「离开/放弃」把金币扔了；没勾广告才按返回关闭。
        if ((t.contains("确认要离开") || t.contains("真的要离开") || t.contains("退出将无法")
                || t.contains("别走")) && c.ads) {
            AccessibilityNodeInfo ad = findNextAdButton();
            if (ad != null) {
                Logs.add("[弹窗] 挽留弹窗，点「" + trim(NodeUtil.txt(ad)) + "」拿金币，不点离开");
                tapNode(ad);
                if (!nap(2800)) return true;
                waitAd(c, false, true);
                return true;
            }
        }
        // v11.32：用户要求「提醒可以领更多就看视频，看完 × 领取」——
        // 「看视频可领更多金币 / 再领更多 / 领更多金币」这类提示，点「去观看/去看视频」看视频，
        // 由 waitAd 等完倒计时、× 结算、自动领取。绝不点关闭词把金币放弃。
        if ((t.contains("可领更多") || t.contains("领更多") || t.contains("看视频可领")) && c.ads) {
            AccessibilityNodeInfo go = findInTargetExact(new String[]{"去观看", "去看视频", "立即观看", "去看广告"});
            if (go != null) {
                Logs.add("[弹窗] 提醒可领更多金币，点「" + trim(NodeUtil.txt(go)) + "」看视频领取");
                tapNode(go);
                if (!nap(2800)) return true;
                waitAd(c, false, true);
                return true;
            }
        }
        return false;
    }

    /**
     * v11.36：搜索任务流程。当前应在搜索页（SearchActivity）：直接往搜索框（id 含 editor 的 EditText）
     * 写入一个关键词，再点「搜索」提交。搜一次任务进度 +1（真机实测 0/100 → 1/100）。
     * 找不到搜索框时退回「点一个热搜词」的方案（排除换一换/历史搜索等 UI 词）。
     */
    private boolean doSearchOnce(Cfg c) {
        // v11.46：点「去搜索」后搜索页有 2~5 秒加载/转场，旧版只读一次就判「没找到热搜词/提交按钮」，
        // 实测搜索任务经常整条丢掉。现在最多等 4 轮（约 5 秒）再放弃。
        AccessibilityNodeInfo box = null;
        for (int wait = 0; wait < 4 && running; wait++) {
            invalidate();
            if (lastReadStale) { if (!nap(1200)) return false; continue; }
            box = null;
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
                String id = NodeUtil.id(n);
                Rect br = NodeUtil.rect(n);
                if (br.centerY() > H * 0.18f) continue;   // 只要顶部区域
                // 优先真正的输入框（EditText），其次 id，再退回顶部带文字的节点
                try { if (n.isEditable()) { box = n; break; } } catch (Throwable ignored) { }
                if (id.contains("editor") || id.contains("search_content")) { box = n; break; }
                String btxt = NodeUtil.txt(n);
                if (btxt.length() >= 2 && !btxt.equals("搜索")
                        && !btxt.contains("取消") && !btxt.contains("返回") && !btxt.contains("关闭")) {
                    box = n; break;
                }
            }
            if (box != null) break;
            if (wait < 3) {
                Logs.add("[任务] 搜索页还没加载出来，等 1 秒再看（第 " + (wait + 1) + " 次）");
                if (!nap(1200)) return false;
            }
        }
        if (box != null) {
            // 直接写入关键词：比点热搜词稳（热搜区混着「换一换 / 今日任务进行中」这类 UI 词，点错不搜索）
            Logs.add("[任务] 搜索框已定位");
            boolean wrote = false;
            try {
                android.os.Bundle b = new android.os.Bundle();
                b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "搞笑视频");
                wrote = box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
                if (!wrote) {
                    AccessibilityNodeInfo par = box.getParent();
                    if (par != null) wrote = par.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
                }
                if (!wrote) {
                    // v11.55：WebView 输入框不接受 ACTION_SET_TEXT，点一下框再用输入法敲字（ASCII 关键词最稳）
                    Logs.add("[任务] 输入框不支持直写，改点框 + 输入法打字");
                    Rect br = NodeUtil.rect(box);
                    tapAt(br.centerX(), br.centerY());
                    if (!nap(1500)) return false;
                    try { Runtime.getRuntime().exec(new String[]{"sh", "-c", "input text gaoxiao"}).waitFor(); } catch (Throwable ignored) { }
                    if (!nap(1200)) return false;
                    invalidate();
                    wrote = true;
                }
                if (wrote) {
                    Logs.add("[任务] 搜索框写入关键词");
                    if (!nap(1500)) return false;
                    invalidate();
                    // v11.54：先按输入法回车提交——很多搜索页的「搜索」按钮不暴露给无障碍，坐标点击也常打偏
                    String beforeEnter = pageTextN();
                    pressEnter();
                    if (!nap(2500)) return false;
                    invalidate();
                    if (!pageTextN().equals(beforeEnter)) {
                        Logs.add("[任务] 回车提交成功");
                        return true;
                    }
                }
            } catch (Throwable ignored) { }
        } else {
            // 兜底：点一个热搜词填进搜索框
            AccessibilityNodeInfo sug = null;
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
                String t = NodeUtil.txt(n);
                if (t.length() < 3 || t.length() > 24) continue;
                Rect r = NodeUtil.rect(n);
                if (r.centerY() < H * 0.12f || r.centerY() > H * 0.78f) continue;   // 搜索页中下部
                if (r.centerX() > W * 0.78f && r.centerY() < H * 0.14f) continue;  // 排除右上「搜索」按钮
                if (t.equals("搜索") || t.equals("查找") || t.equals("换一换") || t.contains("历史搜索")
                        || t.contains("搜索发现") || t.contains("想看的人") || t.contains("语音搜索")
                        || t.contains("任务") || t.contains("进行中")
                        // v11.37：华为搜索页上混着「关闭弹窗」这类 UI 词，点错不搜索，全部排除
                        || t.contains("关闭") || t.contains("弹窗") || t.contains("取消")
                        || t.contains("确定") || t.contains("返回") || t.contains("规则")) continue;
                if (isDanger(t)) continue;
                sug = n;
                break;
            }
            if (sug != null) {
                Logs.add("[任务] 点热搜词「" + trim(NodeUtil.txt(sug)) + "」");
                tapNode(sug);
                if (!nap(1500)) return false;
                invalidate();
            }
        }
        // ② 点「搜索」提交
        // v11.40：搜索页偶尔会闪一下别的窗口，tapNode 的 onTarget 守卫会拒点，旧代码却照样 return true
        // → 搜索没提交、任务没完成却假装成功。改成：点前确认在目标 App、点完验证页面真的变了，
        // 没变就重试一次，还不行返回 false 让上层按返回退出（不假装成功）。
        for (int attempt = 0; attempt < 2 && running; attempt++) {
            // v11.52：这里原来有一道 `if (!onTarget()) continue;` —— 搜索页弹出输入法后活动窗口是输入法，
            // onTarget() 变 false，两次 attempt 全部空转，任务被判失败。findSearchSubmit 本身只认目标 App 的节点，
            // 不需要这道门，直接删掉。
            AccessibilityNodeInfo go = attempt == 0 ? findSearchSubmit() : null;
            String before = pageTextN();
            if (go != null && !isDanger(NodeUtil.txt(go))) {
                Logs.add("[任务] 点「搜索」提交");
                tapNode(go);
            } else {
                // v11.53：真机上「搜索」文字节点常被 WebView 吞掉，点节点也不一定生效；
                // 第一次没改变页面时，第二次直接按搜索页右上角按钮位置点（截图实测 0.87W/0.058H）。
                Logs.add("[任务] 按右上角位置点「搜索」");
                tapAt((int) (W * 0.87f), (int) (H * 0.058f));
            }
            if (!nap(3000)) return false;
            invalidate();
            if (!pageTextN().equals(before)) return true;   // 页面变了 = 提交成功
            Logs.add("[任务] 搜索提交后页面没变，重试（第 " + (attempt + 1) + " 次）");
        }
        return false;
    }

    /** v11.46：搜索页的「搜索」提交按钮——顶部区域优先，优先可点击节点（页面标题也叫「搜索」时别点错） */
    private AccessibilityNodeInfo findSearchSubmit() {
        AccessibilityNodeInfo fallback = null;
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
            if (!"搜索".equals(NodeUtil.txt(n).trim())) continue;
            Rect r = NodeUtil.rect(n);
            if (r.centerY() > H * 0.22f) continue;
            if (isDanger(NodeUtil.txt(n))) continue;
            try { if (n.isClickable()) return n; } catch (Throwable ignored) { }
            if (fallback == null) fallback = n;
        }
        return fallback;
    }

    /**
     * v11.37：喜番 App 里的弹窗关闭。closePopups 开头有「!onTarget 就返回」的门，
     * 在喜番 App（com.kwai.theater）里永远不动作 → 弹窗卡住把看剧挡住。这里只找关闭按钮点掉，
     * 绝不按返回、绝不点领取以外的按钮。
     */
    private void closeXifanPopups() {
        for (int i = 0; i < 2 && running; i++) {
            invalidate();
            AccessibilityNodeInfo x = findClose();
            if (x == null) return;
            Logs.add("[喜番] 关掉弹窗「" + trim(NodeUtil.txt(x)) + "」");
            tapAt(NodeUtil.cx(x), NodeUtil.cy(x));
            if (!nap(1000)) return;
        }
    }

    /**
     * v11.37：领钱助手任务第一步——「去添加」打开的是桌面「添加快捷方式」页（AddItemActivity）：
     * 点「添加到桌面」→ 弹出「添加到主屏幕」确认框 → 点「添加」。返回 true = 快捷方式已加。
     * v11.46（小米13 / 快手极速版真机）：点「去添加」后页面要 4~6 秒才渲染，旧版只等 3.2 秒就
     * 「添加页没找到『添加到桌面』」直接返回；而且「添加」确认框和「恭喜成功添加桌面组件 /
     * 点我再领100金币」弹窗都是延迟/跨包窗口，旧版没有分支也没有轮询。现在整段轮询三种界面都接住。
     */
    private boolean doAddLingqianShortcut(Cfg c) {
        boolean tappedOption = false;   // 点过「添加到桌面」
        boolean tappedConfirm = false;  // 点过确认框「添加」
        boolean sawSuccess = false;     // 看到/点过「恭喜成功添加桌面组件」
        int confirmGone = 0;            // 确认框已消失的连续轮数（组件加成功后提前收工）
        for (int round = 0; round < 7 && running; round++) {
            invalidate();
            String pt = pageTextN();

            // ① 加组件成功弹窗：点「点我再领100金币」把奖励领掉，再回桌面
            if (pt.contains("添加桌面组件") || pt.contains("恭喜成功添加")
                    || pt.contains("点我再领") || (pt.contains("成功添加桌面") && pt.contains("金币"))) {
                Logs.add("[任务] 出现「添加组件成功」弹窗，点「再领金币」");
                AccessibilityNodeInfo reward = findAddRewardBtn();
                if (reward != null) {
                    Logs.add("[任务] 点「" + trim(NodeUtil.txt(reward)) + "」领加组件奖励");
                    tapAt(NodeUtil.cx(reward), NodeUtil.cy(reward));
                } else {
                    // 截图实测：红色大按钮「点我再领100金币」在屏幕中下部
                    Logs.add("[任务] 没读到「再领金币」按钮，按弹窗按钮位置点");
                    tapAt((int) (W * 0.5f), (int) (H * 0.82f));
                }
                sawSuccess = true;
                if (!nap(2200)) return true;
                invalidate();
                // 点完可能跳奖励页：有明确的收下按钮就点一下
                AccessibilityNodeInfo claim = findInTargetExact(new String[]{"开心收下", "立即领取", "收下"});
                if (claim != null && !isDanger(NodeUtil.txt(claim))) {
                    Logs.add("[任务] 点「" + trim(NodeUtil.txt(claim)) + "」收下加组件奖励");
                    tapAt(NodeUtil.cx(claim), NodeUtil.cy(claim));
                    if (!nap(1500)) return true;
                    invalidate();
                }
                closeAddWidgetPopups();
                return true;
            }

            // ② 「添加到主屏幕」确认框：按钮就是「添加」（跨包/独立窗口，tapAt 绕过 tapNode 守卫）
            if (pt.contains("添加到主屏幕")) {
                AccessibilityNodeInfo ok = findAddConfirmBtn();
                if (ok != null) {
                    Logs.add("[任务] 出现「添加到主屏幕」确认框，点「" + trim(NodeUtil.txt(ok)) + "」");
                    tapAt(NodeUtil.cx(ok), NodeUtil.cy(ok));
                } else {
                    // 两种实测布局都点一下：快手自己的 sheet 按钮在底部通栏（0.5W/0.93H），
                    // 系统 launcher 的按钮在右下（0.76W/0.63H）；点空位置不会误触别的按钮。
                    Logs.add("[任务] 没读到「添加」按钮，按确认框按钮位置点");
                    tapAt((int) (W * 0.5f), (int) (H * 0.93f));
                    if (!nap(900)) return true;
                    tapAt((int) (W * 0.76f), (int) (H * 0.63f));
                }
                tappedConfirm = true;
                if (!nap(2000)) return true;
                continue;
            }

            // v11.46：确认框已经消失、也没出现成功弹窗 → 组件已加上，别在引导页空转 7 轮
            if (tappedConfirm && !pt.contains("添加到主屏幕")) {
                if (++confirmGone >= 2) {
                    Logs.add("[任务] 「添加」确认框已关闭，组件已添加");
                    return true;
                }
            } else if (!tappedConfirm) {
                confirmGone = 0;
            }

            // ③ 「添加到桌面」选项页：点选项
            if (!tappedOption) {
                AccessibilityNodeInfo add = null;
                for (AccessibilityNodeInfo n : nodes()) {
                    if (!NodeUtil.onScreen(n)) continue;
                    String t = NodeUtil.txt(n);
                    if (t.contains("添加到桌面") && !t.contains("添加到主屏幕")) { add = n; break; }
                }
                if (add != null) {
                    Logs.add("[任务] 点「添加到桌面」");
                    tapAt(NodeUtil.cx(add), NodeUtil.cy(add));
                    tappedOption = true;
                    if (!nap(2000)) return false;
                    continue;
                }
            }

            // ④ 还停在金币任务页：第一次点「去添加」可能被读屏延迟吞掉，补点一次
            if (!tappedOption && round < 2) {
                AccessibilityNodeInfo go = findExactN("去添加");
                if (go != null && NodeUtil.inPkg(go, target)) {
                    Logs.add("[任务] 还停在任务页，补点「去添加」（第 " + (round + 1) + " 次）");
                    tapAt(NodeUtil.cx(go), NodeUtil.cy(go));
                    if (!nap(1800)) return false;
                    continue;
                }
            }
            // ⑤ 页面/弹窗还在加载：等一轮再读
            if (!nap(1400)) break;
        }
        if (tappedConfirm || sawSuccess || tappedOption) return true;
        Logs.add("[任务] 添加页/确认框/成功弹窗都没等到");
        return false;
    }

    /** v11.46：确认框「添加到主屏幕」的「添加」按钮——精确匹配优先，限定屏幕下半部，避开标题/选项文字 */
    private AccessibilityNodeInfo findAddConfirmBtn() {
        String[] exact = {"添加", "确定", "立即添加", "添加快捷方式"};
        for (String w : exact) {
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n)) continue;
                if (!w.equals(NodeUtil.txt(n).trim())) continue;
                if (isDanger(NodeUtil.txt(n))) continue;
                Rect r = NodeUtil.rect(n);
                if (r.centerY() < H * 0.35f) continue;
                return n;
            }
        }
        return null;
    }

    /** v11.46：「恭喜成功添加桌面组件」弹窗里的「点我再领100金币」按钮 */
    private AccessibilityNodeInfo findAddRewardBtn() {
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String t = NodeUtil.txt(n).trim();
            if (t.length() == 0 || t.length() > 16) continue;
            if (!(t.contains("再领") || t.contains("点我") || (t.contains("领取") && t.contains("金币")))) continue;
            if (isDanger(t)) continue;
            return n;
        }
        return null;
    }

    /** v11.46：关掉加组件成功弹窗/残留浮层（× 控件 → 截图实测右上 × 位），最多两轮 */
    private void closeAddWidgetPopups() {
        for (int i = 0; i < 2 && running; i++) {
            invalidate();
            String pt = pageTextN();
            if (!pt.contains("添加桌面组件") && !pt.contains("点我再领")
                    && !pt.contains("添加到主屏幕")) return;
            AccessibilityNodeInfo x = findClose();
            if (x != null) {
                Logs.add("[任务] 关加组件弹窗「" + trim(NodeUtil.txt(x)) + "」");
                tapAt(NodeUtil.cx(x), NodeUtil.cy(x));
            } else {
                Logs.add("[任务] 盲点加组件弹窗右上 ×");
                tapAt((int) (W * 0.93f), (int) (H * 0.50f));   // v11.52：真机 dump 实测 × 在 [960,1152][1051,1243]
            }
            if (!nap(1000)) return;
        }
    }

    /** v11.52：任务结束后再弹出的「恭喜成功添加桌面组件 / 点我再领100金币」会盖住金币页底栏，
     *  旧版只有 doAddLingqianShortcut 自己处理，别处没人管 → 整轮进不了金币页空转。 */
    private boolean dismissAddWidgetPopup() {
        invalidate();
        String t = pageTextN();
        if (!t.contains("添加桌面组件") && !t.contains("点我再领")) return false;
        Logs.add("[弹窗] 添加组件成功弹窗，点「点我再领100金币」");
        AccessibilityNodeInfo b = findAddRewardBtn();
        if (b != null) tapAt(NodeUtil.cx(b), NodeUtil.cy(b));
        else tapAt((int) (W * 0.5f), (int) (H * 0.93f));
        if (!nap(1800)) return true;
        closeAddWidgetPopups();
        return true;
    }

    /**
     * v11.37：回桌面找「领钱助手」快捷方式图标，点开后自动领金币（找领取/收下按钮点）。
     * 返回 true = 点到了图标并处理了领取。
     */
    private boolean claimFromLingqianIcon() {
        try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (Throwable ignored) { }
        if (!nap(1500)) return false;
        for (int page = 0; page < 5 && running; page++) {
            invalidate();
            AccessibilityNodeInfo icon = null;
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n)) continue;
                String t = NodeUtil.txt(n).trim();
                // v11.46：桌面组件本体上显示的是「点击领取」，名字「领钱助手」只在添加页预览里，
                // 只认「领钱助手」会找不到组件；两种文字都认。
                if (t.length() >= 2 && (t.contains("领钱助手") || t.contains("点击领取") || t.contains("点击领"))) { icon = n; break; }
            }
            if (icon != null) {
                Logs.add("[任务] 桌面找到「领钱助手」组件，点它");
                tapAt(NodeUtil.cx(icon), NodeUtil.cy(icon));
                if (!nap(3000)) return false;
                invalidate();
                // 领金币：不按包过滤（快捷方式可能打开快手页或别的页面）
                for (int k = 0; k < 6 && running; k++) {
                    mark("领钱助手·领金币 " + (k + 1) + "/6");
                    invalidate();
                    AccessibilityNodeInfo ok = null;
                    for (AccessibilityNodeInfo n : nodes()) {
                        if (!NodeUtil.onScreen(n)) continue;
                        String t = NodeUtil.txt(n);
                        if (t.length() == 0 || t.length() > 8) continue;
                        if (t.contains("领取") || t.equals("收下") || t.contains("开心收下")) { ok = n; break; }
                    }
                    if (ok != null && !isDanger(NodeUtil.txt(ok))) {
                        Logs.add("[任务] 点「" + trim(NodeUtil.txt(ok)) + "」领金币");
                        tapAt(NodeUtil.cx(ok), NodeUtil.cy(ok));
                        if (!nap(1500)) return false;
                        break;
                    }
                    if (!nap(1500)) return false;
                }
                return true;
            }
            swipeTo(-1);          // 往左翻一页桌面
            if (!nap(900)) return false;
        }
        Logs.add("[任务] 桌面上没找到「领钱助手」图标");
        return false;
    }

    /**
     * v11.37：删除桌面的「领钱助手」组件。长按图标 → 找「删除/卸载」按钮点；找不到就拖到屏幕顶部删除区。
     * 删不掉不报错（下次任务还会再走一遍，不影响主流程）。
     */
    private void deleteLingqianIcon() {
        try { performGlobalAction(GLOBAL_ACTION_HOME); } catch (Throwable ignored) { }
        if (!nap(1500)) return;
        AccessibilityNodeInfo icon = null;
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String t = NodeUtil.txt(n).trim();
            if (t.length() >= 2 && (t.contains("领钱助手") || t.contains("点击领取") || t.contains("点击领"))) { icon = n; break; }
        }
        if (icon == null) { Logs.add("[任务] 桌面没找到「领钱助手」组件，不用删"); return; }
        int x = NodeUtil.cx(icon), y = NodeUtil.cy(icon);
        Logs.add("[任务] 长按「领钱助手」图标准备删除");
        longPressAt(x, y);
        if (!nap(1800)) return;
        invalidate();
        // ① 找删除/卸载按钮（长按后菜单里的）
        AccessibilityNodeInfo del = null;
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String t = NodeUtil.txt(n).trim();
            if (t.equals("删除") || t.equals("卸载") || t.equals("移除") || t.contains("删除") || t.contains("卸载")) { del = n; break; }
        }
        if (del != null && !isDanger(NodeUtil.txt(del))) {
            Logs.add("[任务] 点「" + trim(NodeUtil.txt(del)) + "」删除组件");
            tapAt(NodeUtil.cx(del), NodeUtil.cy(del));
            if (!nap(1500)) return;
            invalidate();
            Logs.add("[任务] 领钱助手组件已删除");
            return;
        }
        // ② 没有按钮：把图标拖到屏幕顶部删除区（长按已进入编辑态，拖动即删除）
        Logs.add("[任务] 没找到删除按钮，拖图标到顶部删除区");
        swipeLine(x, y, x, (int) (H * 0.05f), 500);
        if (!nap(1500)) return;
        invalidate();
        Logs.add("[任务] 领钱助手组件删除动作已执行");
    }

    /** 长按：同一点按住一段时间后松开（零距离长笔画，系统按长按处理） */
    private void longPressAt(int x, int y) {
        try {
            Path p = new Path();
            p.moveTo(x, y);
            p.lineTo(x + 2, y + 2);
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, 900));
            dispatchGesture(b.build(), null, MAIN);
        } catch (Throwable ignored) { }
    }

    /** 点到直播间 / 分享面板这类「不是任务也不是视频流」的页面时，先退出来（只按一次返回） */
    private boolean escapeNoisePage() {
        String t = pageTextN();
        if (t.length() == 0) return false;
        if (t.contains("分享至") || t.contains("微信朋友") || t.contains("朋友圈")) {
            Logs.add("[导航] 打开的是分享面板，退出来");
            backOnce();
            nap(1200);
            return true;
        }
        if (t.contains("评论区容器") || t.contains("主播节目单") || t.contains("Livestream")
                || t.contains("LiveComment") || t.contains("底部栏评论输入框")) {
            Logs.add("[导航] 进了直播间，退出来");
            backOnce();
            nap(1600);
            return true;
        }
        return false;
    }

    /** 点了任务之后：收奖励 / 看广告 / 在新页面待一会儿 / 回金币页 */
    /** v11.62：站内浏览类任务（浏览内容领金币 / 逛街 / 看短剧 / 同城视频）。
     *  这类任务只要留在页面看够时间就会自动发奖，以前被「非简单任务」筛掉，列表里一半金币做不了。 */
    private void doBrowseTask(Cfg c) {
        int need = lastTaskSec > 0 ? lastTaskSec + 6 : 18;
        if (need < 12) need = 12;
        Logs.add("[任务] 浏览类任务：留在站内看 " + need + " 秒（每 5 秒滑一次）");
        long until = System.currentTimeMillis() + need * 1000L;
        int tick = 0;
        while (running && System.currentTimeMillis() < until) {
            long left = (until - System.currentTimeMillis()) / 1000L;
            mark("浏览任务 还剩 " + left + " 秒");
            invalidate();
            if (++tick % 2 == 0) swipeFeed();
            if (!nap(2500)) return;
        }
        Logs.add("[任务] 浏览任务时间到，试着领奖");
        claimReward();
        if (!nap(700)) return;
        // v11.62e：直接点底栏回金币页，省掉「返回→检测不在金币页→再进」的 8~10 秒
        AccessibilityNodeInfo et = findExactN("去赚钱");
        if (et != null && NodeUtil.onScreen(et) && NodeUtil.rect(et).centerY() > H * 0.88) tapAt(NodeUtil.cx(et), NodeUtil.cy(et));
        else tapAt((int) (W * 0.69f), (int) (H * 0.974f));
        if (!nap(800)) return;
    }

    private void afterTask(Cfg c) {
        handleSystemDialog();   // v11.39：点完任务行可能立刻弹 MIUI「启动应用」确认（快手→目标 App），先处理
        if (handleTaskPopup(c)) return;
        if (escapeNoisePage()) return;
        if (lastBrowse && onTarget()) { doBrowseTask(c); return; }   // v11.62：站内浏览任务，留在站内看够再回去
        // v11.32：任务点进去跳到了购买/收银台页——绝不点，直接按返回退出。
        // v11.39修复：跳转任务（打开京东/淘宝等）会跳到目标 App，其首页天然带「立即购买/加入购物车」，
        // 会被误判购买页立刻弹回，导致 16 秒跳转计时没走完、奖励拿不到。
        // 跳转任务在目标 App 只等待不点击（安全），所以 lastSimple 且已离开目标 App 时跳过这条硬拦。
        boolean jumpOut = lastSimple && !onTarget();
        if (!jumpOut && classify() == P_BUY) {
            Logs.add("[拦截] 任务跳到了购买页，绝不点，直接返回");
            backOnce();
            if (!nap(1500)) return;
            invalidate();
            if (classify() == P_BUY) {
                Logs.add("[拦截] 返回退不出购买页，重开 " + c.appName());
                openApp(c);
            }
            return;
        }
        // 快手「看广告得金币」经常是直播形态的广告：页面里有「再看24秒可得171金币 / 换一个广告 / 继续观看」。
        // 这种必须等倒计时走完再领，按返回会直接丢掉金币。
        String pt = pageTextN();
        if (isAdPage() || adPillText().length() > 0
                || (pt.contains("金币") && NodeUtil.containsAny(pt, new String[]{"再看", "继续观看", "换一个广告", "秒可得"}))) {
            Logs.add("[任务] 是广告（含直播广告），等它播完再结算");
            waitAd(c, false, true);
            return;
        }
        // v11.1：任务途中最常卡住的是「领夜宵补贴啦 / 再看X秒可得N金币」这类奖励浮层：
        // 它不是广告页，但也点不动任务按钮，以前在这里干等。现在先领（真给金币），再关掉。
        if (classify() == P_AD) {
            if (isAdPage()) { Logs.add("[任务] 是广告，看一会儿（任务要求，必看完）"); waitAd(c, false, true); return; }
            // v11.1：这类「领夜宵补贴啦 / 再看X秒可得N金币」页，用户视频 2.mp4 里卡了 30 秒以上。
            // 现在最多磨 3 轮（约 15 秒）：能领就先领，领不到直接返回跳过，绝不死磕。
            Logs.add("[任务] 这一屏是奖励/补贴弹窗，先领一下再关掉");
            for (int k = 0; k < 3 && running; k++) {
                mark("处理奖励弹窗 " + (k + 1) + "/3");
                if (claimReward() && !nap(1400)) return;
                dismissOverlay(c, true);
                if (!nap(700)) return;
                if (classify() != P_AD) return;
            }
            Logs.add("[任务] 这个奖励页关不掉，按一次返回跳过");
            backOnce();
            if (!nap(1200)) return;
            return;
        }
        if (isAdPage()) { Logs.add("[任务] 是广告，看一会儿（任务要求，必看完）"); waitAd(c, false, true); return; }
        // v11.32：简单任务（看喜番一分钟 / 搜索浏览十五秒等）要点完视频才发奖——
        // 轮询等「领取奖励/开心收下」出现（最多约 100 秒），期间有弹窗就关掉继续等，
        // 看完自动领取。等不到再走普通流程（回金币页）。
        if (lastSimple) {
            if (lastSearch) {
                // v11.36：搜索任务——「去搜索」打开搜索页，点一个热搜词填进搜索框、点「搜索」提交，
                // 搜一次任务进度 +1（真机实测 0/100 → 1/100）。搜完清栈回主页，下一轮进任务页。
                Logs.add("[任务] 搜索任务，在搜索页执行一次搜索");
                if (doSearchOnce(c)) {
                    // v11.68：搜索提交成功≠金币到账。实测任务要求「搜索并浏览 15 秒」/广告型搜索，
                    // 旧版提交完立刻清栈，奖励根本没发（用户报「搜索时间不到就退出、没领到金币」）。
                    // 现在在结果页停 15 秒，期间领奖按钮、广告都处理，满了再回。
                    Logs.add("[任务] 搜索已提交，结果页停留 15 秒等奖励结算");
                    int dwell = 0;
                    for (int k = 0; k < 18 && running; k++) {
                        mark("搜索任务·结果页 " + Math.min(k + 1, 15) + "/15");
                        invalidate();
                        if (isAdPage() || adPillText().length() > 0) { waitAd(c, false, true); break; }
                        // v11.73：有的「搜索看广告」要在结果页自己点「看广告」才给金币
                        AccessibilityNodeInfo adBtn = findInTarget(new String[]{"看广告", "去观看"});
                        if (adBtn != null && !isDanger(NodeUtil.txt(adBtn))) {
                            Logs.add("[任务] 搜索结果页点「" + trim(NodeUtil.txt(adBtn)) + "」看广告");
                            tapNode(adBtn);
                            if (!nap(2000)) return;
                            waitAd(c, false, true);
                            break;
                        }
                        // 只认真正的领奖按钮：键盘上的「确定」会误命中，旧版被它提前结束停留
                        AccessibilityNodeInfo ok2 = findInTarget(new String[]{"领取奖励", "立即领取", "开心收下", "知道了"});
                        if (ok2 != null && dwell >= 10 && !isDanger(NodeUtil.txt(ok2))) {
                            Logs.add("[任务] 搜索奖励弹窗，点「" + trim(NodeUtil.txt(ok2)) + "」");
                            tapNode(ok2);
                            if (!nap(1500)) return;
                            break;
                        }
                        dwell++;
                        if (!nap(1000)) return;
                    }
                    Logs.add("[任务] 搜索完成，清栈回主页（搜索页 BACK 不稳，用清栈）");
                    forceHome(c);
                    if (!nap(1800)) return;
                    return;
                }
                Logs.add("[任务] 搜索页没找到热搜词/提交按钮，按一次返回退出");
                backOnce();
                if (!nap(1500)) return;
            } else if (lastXifan) {
                // v11.37：喜番看剧——「去看剧」可能打开快手内的话题页，也可能打开**喜番剧场 App**
                //（com.kwai.theater，独立包名）。
                // v11.57：必须按任务写的时长看满（「看剧1分钟」= 60 秒）+ 缓冲 30 秒。
                // 旧版固定 8×10 秒 = 80 秒，剧集加载/跳转一吃时间就提前拉回，任务没算完成
                //（用户实测：「喜番没看完就返回去了，没有完成任务」）。
                int need = lastTaskSec > 0 ? lastTaskSec + 30 : 120;
                if (need < 90) need = 90;
                Logs.add("[任务] 喜番看剧，至少看满 " + need + " 秒（任务写 "
                        + (lastTaskSec > 0 ? lastTaskSec + " 秒" : "没写时长，按 120 秒") + "），绝不提前返回");
                long until = System.currentTimeMillis() + need * 1000L;
                boolean rewarded = false;
                while (running && System.currentTimeMillis() < until) {
                    long left = (until - System.currentTimeMillis()) / 1000L;
                    mark("喜番·看剧 还剩 " + left + " 秒");
                    invalidate();
                    closeXifanPopups();          // 喜番 App 里的弹窗，找关闭按钮点掉，防卡住
                    // 领奖按钮不按包过滤——喜番 App 里的节点包名是 com.kwai.theater，tapNode 的守卫会拒
                    AccessibilityNodeInfo ok = null;
                    for (AccessibilityNodeInfo n : nodes()) {
                        if (!NodeUtil.onScreen(n)) continue;
                        String t = NodeUtil.txt(n);
                        if (t.length() == 0 || t.length() > 8) continue;
                        if (t.contains("领取奖励") || t.contains("立即领取") || t.contains("开心收下")) { ok = n; break; }
                    }
                    if (ok != null && !isDanger(NodeUtil.txt(ok))) {
                        Logs.add("[任务] 喜番看完，点「" + trim(NodeUtil.txt(ok)) + "」领取");
                        tapAt(NodeUtil.cx(ok), NodeUtil.cy(ok));
                        rewarded = true;
                        if (!nap(1500)) return;
                        break;
                    }
                    if (!onTarget()) {
                        // 在喜番 App 里：只等，绝不拉回快手（拉回会打断看剧计时）
                        if (!nap(5000)) return;
                        continue;
                    }
                    closePopups();
                    if (!nap(5000)) return;
                }
                Logs.add("[任务] 喜番" + (rewarded ? "已领奖" : "看满 " + need + " 秒") + "，回快手任务页");
                // v11.57：话题页/搜索页停在快手同一个包里，openApp 看到 onTarget 就不导航，
                // 结果一直卡在话题页（用户说的「弹窗卡页面」也有这部分）——这里必须清栈回主页。
                if (onTarget()) forceHome(c);
                else openApp(c);
                if (!nap(2000)) return;
                return;
            } else if (lastFeedTask) {
                // v11.37：打开刷视频任务——「去打开」打开视频流，留在里面看一段时间（偶尔上滑保持观看），
                // 直到任务完成（出现领奖按钮就领），最多约 3 分钟，然后回任务页。
                Logs.add("[任务] 打开刷视频任务，留在视频流观看（最多约 3 分钟，出现领奖就领）");
                for (int k = 0; k < 18 && running; k++) {
                    mark("刷视频任务·观看 " + (k + 1) + "/18");
                    invalidate();
                    AccessibilityNodeInfo ok = null;
                    for (AccessibilityNodeInfo n : nodes()) {
                        if (!NodeUtil.onScreen(n)) continue;
                        String t = NodeUtil.txt(n);
                        if (t.length() == 0 || t.length() > 8) continue;
                        if (t.contains("领取奖励") || t.contains("立即领取") || t.contains("开心收下")) { ok = n; break; }
                    }
                    if (ok != null && !isDanger(NodeUtil.txt(ok))) {
                        Logs.add("[任务] 刷视频任务看完，点「" + trim(NodeUtil.txt(ok)) + "」领取");
                        tapAt(NodeUtil.cx(ok), NodeUtil.cy(ok));
                        if (!nap(1500)) return;
                        break;
                    }
                    if (k % 3 == 2) swipeFeed();     // 每 3 轮上滑一次，保持「刷视频」
                    if (!nap(10000)) return;
                }
                Logs.add("[任务] 刷视频任务观看结束，回任务页");
                if (!onTarget()) openApp(c);
                if (!nap(1500)) return;
                return;
            } else if (lastLingqian) {
                // v11.37：领钱助手任务——「去添加」→ 加桌面快捷方式 → 回桌面点快捷方式领金币 → 删组件。
                Logs.add("[任务] 领钱助手任务：先在添加页点「添加到桌面」");
                boolean added = doAddLingqianShortcut(c);
                if (!added) {
                    // v11.46：没走完添加流程也别立刻返回——可能上一次组件已经加过、桌面图标还在；
                    // 回桌面找一找，找到就领金币+删除，找不到再回任务页。
                    Logs.add("[任务] 没走完添加流程，回桌面找「领钱助手」再试一次");
                } else {
                    Logs.add("[任务] 快捷方式已加，回桌面点「领钱助手」领金币");
                }
                if (claimFromLingqianIcon()) {
                    Logs.add("[任务] 领钱助手金币已领，删除桌面组件");
                    deleteLingqianIcon();
                } else {
                    Logs.add("[任务] 桌面没点到「领钱助手」，跳过删除");
                }
                if (!onTarget()) openApp(c);
                if (!nap(1500)) return;
                return;
            } else {
                // v11.61：按任务写的秒数停留（「打开千问8秒必得金币」就等 8+3 秒），不再固定 4×4 秒。
                // 旧版不管任务写几秒一律等 16 秒，6 项任务里凭空多花 40 秒以上（用户报的「效率太低」）。
                int need = lastTaskSec > 0 ? lastTaskSec + 3 : 10;
                Logs.add("[任务] 跳转任务，在目标 App 停留 " + need + " 秒（任务写 "
                        + (lastTaskSec > 0 ? lastTaskSec + " 秒" : "没写时长，按 10 秒") + "）");
                long jUntil = System.currentTimeMillis() + need * 1000L;
                boolean leftTarget = false;
                int seenBack = 0;
                while (running && System.currentTimeMillis() < jUntil) {
                    // v11.61：前台事件会抖（广告 SDK、通知栏、系统弹窗），单次 onTarget() 不能当真，
                    // 连续两次看到快手才算「站内任务」；否则一律当跳转任务，等满时长就拉回。
                    if (onTarget()) {
                        // v11.62e：原来这里两次 onTarget 就 break，站内任务 1.4 秒就「时间已满」，
                        // 奖励根本不可能到账；改成必须等满任务时长。
                        seenBack++;
                    } else {
                        seenBack = 0;
                        leftTarget = true;
                    }
                    if (!nap(700)) return;
                }
                if (leftTarget && !onTarget()) {
                    Logs.add("[任务] 跳转计时结束，拉回快手");
                    openApp(c);
                    if (!nap(700)) return;
                    return;
                }
                // v11.62c：按钮点开的是站内页（同城视频/浏览/看剧）——时间已经等满，页面还在快手，
                    // 说明奖励是停留即发，不再进「等视频看完 33 轮」空等一分钟（这是最大的时间浪费之一）。
                    if (onTarget()) {
                        Logs.add("[任务] 站内任务停留时间已满，直接回去看奖励");
                        closePopups();
                        if (!nap(800)) return;
                    } else for (int k = 0; k < 33 && running; k++) {
                    mark("简单任务·等视频看完 " + (k + 1) + "/33");
                    if (!onTarget()) {
                        // v11.61：还留在外面（广告/落地页/系统弹窗）就别干等，先拉回快手等奖励
                        Logs.add("[任务] 已经在目标 App 外面，先拉回快手再等奖励到账");
                        openApp(c);
                        if (!nap(700)) return;
                        return;
                    }
                    invalidate();
                    handleSystemDialog();   // v11.39：弹窗可能延迟出现，每轮都查一次，避免在系统弹窗上空等 100 秒
                    AccessibilityNodeInfo ok = findInTarget(new String[]{"领取奖励", "立即领取", "开心收下", "知道了", "确定", "收下"});
                    if (ok != null && !isDanger(NodeUtil.txt(ok))) {
                        Logs.add("[任务] 视频看完，点「" + trim(NodeUtil.txt(ok)) + "」领取");
                        tapNode(ok);
                        if (!nap(1200)) return;
                        break;
                    }
                    // 有广告信号就走广告结算（看完 × 领取）；有确认的弹窗就关掉；其余情况只等，绝不按返回
                    if (isAdPage() || adPillText().length() > 0) { waitAd(c, false, true); continue; }
                    closePopups();
                    if (!nap(1500)) return;
                }
            }
            lastSimple = false;
            lastXifan = false;
            lastSearch = false;
            lastFeedTask = false;
            lastLingqian = false;
        }
        for (int i = 0; i < 3 && running; i++) {
            invalidate();
            AccessibilityNodeInfo n = findInTarget(new String[]{"立即领取", "开心收下", "知道了", "确定", "好的"});
            if (n == null || isDanger(NodeUtil.txt(n))) break;
            Logs.add("[任务] 点「" + trim(NodeUtil.txt(n)) + "」收下");
            tapNode(n);
            if (!nap(1400)) return;
        }
        invalidate();
        if (!earnStrict()) {
            int waitSec = c.adWatchSec < 30 ? c.adWatchSec : 30;
            if (pageTextN().length() < 200) {
                // v11.1：原来这里等满 30 秒。快手那个「领夜宵补贴啦」是全屏 WebView、文字很少，
                // 于是每次都被当成「广告页」干等 30 秒（用户 2.mp4 里 00:24 那 30 秒）。
                // 现在只等 6 秒给页面加载，然后就走「领/关/退回任务页」的流程。
                waitSec = 6;
                Logs.add("[任务] 进了视频/广告页，等 " + waitSec + " 秒");
                if (!nap(waitSec * 1000L)) return;
            } else {
                Logs.add("[任务] 到新页面了，待 8 秒再回去");
                if (!nap(8000)) return;
            }
            // v11.68：页面带倒计时（「15s后可领取」「跳过广告」）就是广告，固定 6/8 秒会提前退出、金币作废。
            // 识别到就交给 waitAd 按倒计时结算，看完再回。
            String ptNow = pageTextN();
            if (NodeUtil.containsAny(ptNow, new String[]{"后可领取", "秒后可", "跳过广告", "广告结束", "倒计时", "再看"})) {
                Logs.add("[任务] 这一页有广告倒计时，改走「看完再结算」");
                waitAd(c, false, true);
                return;
            }
            // v11.34：同一个关闭按钮点一次没变化就不再点（华为上「关闭补贴」被连点 3 次没效果），
            // 避免在无效按钮上空转。
            String lastClose = "";
            for (int i = 0; i < 3 && running; i++) {
                invalidate();
                AccessibilityNodeInfo x = findClose();
                if (x == null) break;
                String tx = NodeUtil.txt(x);
                if (tx.equals(lastClose)) break;
                lastClose = tx;
                Logs.add("[任务] 关掉「" + trim(tx) + "」");
                tapCloseNode(x);
                if (!nap(1300)) return;
            }
        }
        // v11.1：原来这 10 轮「先点底栏首页、再按返回」在快手/抖音上是错的：
        // 它们的底栏首页不是任务页，盲点还会点到「精选好物」和视频流里去（用户 2.mp4 里那 70 秒打转）。
        // 现在固定路线：按一次返回 → 用「去赚钱 / 去任务」入口重进任务页，最多 3 轮。
        for (int i = 0; i < 3 && running; i++) {
            invalidate();
            if (earnStrict()) return;
            if (!safeBack(c)) return;
            if (!nap(1200)) return;
            invalidate();
            if (earnStrict()) return;
            if (enterEarn(c)) {
                if (!nap(2000)) return;
                invalidate();
                if (earnStrict()) return;
            }
        }
        Logs.add("[任务] 还没回到金币页，下一轮再试");
    }

    /**
     * 任务子页没有底栏时必须真的返回；每次只按一次，随后验屏，绝不连按。
     * 若已经离开目标 App 就只拉起，不再按第二次。
     */
    private boolean safeBack(Cfg c) {
        if (!running) return false;
        if (!onTarget()) { openApp(c); return running; }
        Logs.add("[导航] 任务子页按一次返回，随后验屏");
        backOnce();
        if (!nap(1200)) return false;
        if (!onTarget()) openApp(c);
        return running;
    }

    /** 点底栏的「首页 / 精选 / 推荐」回到刷视频页 */
    private boolean tapHomeTab() {
        AccessibilityNodeInfo best = null;
        for (AccessibilityNodeInfo x : findAllN(TAB_HOME)) {
            if (!NodeUtil.inPkg(x, target)) continue;
            String s = NodeUtil.txt(x);
            if (s.length() == 0 || s.length() > 4) continue;
            Rect r = NodeUtil.rect(x);
            if (r.centerY() < H * 0.82) continue;      // 只要底栏
            best = x;
            break;
        }
        if (best == null) return false;
        Logs.add("[导航] 点底栏「" + trim(NodeUtil.txt(best)) + "」");
        tapNode(best);
        return true;
    }
    /** 快手的「金币页」：带 我的金币 / 瓜分百亿 / 看广告得金币 / 一键领取，才是真正能赚金币的那一页 */
    private boolean onCoinPage(String t) {
        if (t == null || t.length() == 0) return false;
        return t.contains("我的金币") || t.contains("瓜分百亿") || t.contains("看广告得金币")
                || t.contains("一键领取") || t.contains("单日最高赚");
    }

    /** 视频流左上角那个红包：新版快手是 content-desc = tk_uge_red_packet，
     *  华为老版本（14.10.x）是 content-desc「领44元红包」这类文字。两种都认，限定左半屏防误配。 */
    private AccessibilityNodeInfo findRedPacket() {
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
            String d = NodeUtil.txt(n);
            String id = NodeUtil.id(n);
            if (d.contains("red_packet") || id.contains("red_packet")) return n;
            // v11.34：华为老版快手红包是「领N元红包」文字节点（实测 bounds 在左中），
            // 旧代码只认 red_packet 找不到 → 宝箱和广告双双进不去金币页。
            if (d.contains("红包") && (d.contains("元") || d.contains("领"))) {
                Rect r = NodeUtil.rect(n);
                if (r.centerX() < W * 0.55f) return n;
            }
        }
        return null;
    }

    /**
     * 进「看广告得金币」那一页。快手的金币入口是视频流左上角红包，
     * 不是底栏「去赚钱」页（那一页只有打卡/邀请/第三方 App 任务，没有广告入口）。
     */
    private boolean enterCoinPage(Cfg c) {
        boolean reopened = false, extra = false;
        int rpFail = 0;   // v11.34：红包点了页面没变化的次数——这版快手红包不开金币页（华为实测），别连点
        dismissAddWidgetPopup();   // v11.52：残留的添加组件成功弹窗会挡住底栏识别
        for (int i = 0; i < 10 && running; i++) {
            if (!guard(c)) return false;
            invalidate();
            String t = pageTextN();
            if (onCoinPage(t)) return true;
            // 广告页（含广告播完后的落地页，仍带 video_countdown 胶囊）：先结算，绝不盲点
            if (adPillText().length() > 0 || isAdPage()) {
                Logs.add("[金币页] 先把广告结算掉");
                waitAd(c);
                continue;
            }
            // 「再看1个 最高领3000金币 + 领取奖励」浮层：点它就进下一条广告（真给金币）
            if (!extra && NodeUtil.containsAny(t, new String[]{"再看", "领取奖励", "继续观看"})
                    && !NodeUtil.containsAny(t, NEVER)) {
                AccessibilityNodeInfo next = findNextAdButton();
                if (next != null) {
                    extra = true;
                    Logs.add("[金币页] 点浮层「" + trim(NodeUtil.txt(next)) + "」看广告换金币");
                    tapNode(next);
                    if (!nap(2600)) return false;
                    continue;
                }
            }
            closePopups();
            // v11.36：新版快手金币页 = 底栏「去赚钱」（红包路线是旧版）。先点底栏，
            // 省掉「回视频流找红包」连点空转（这版红包时有时无，旧路径会白转 10 轮）。
            AccessibilityNodeInfo earnTab = findExactN("去赚钱");
            if (earnTab != null && NodeUtil.onScreen(earnTab)
                    && NodeUtil.rect(earnTab).centerY() > H * 0.88f) {
                Logs.add("[金币页] 点底栏「去赚钱」");
                tapNode(earnTab);
                // v11.36：金币页渲染要 4 秒以上，单等 2.6 秒会误判「没进去」然后按返回把金币页退出去。
                // 轮询 earnStrict 最多 8 秒。
                for (int k = 0; k < 5 && running; k++) {
                    if (!nap(1500)) return false;
                    invalidate();
                    if (earnStrict()) return true;
                }
                continue;
            }
            AccessibilityNodeInfo rp = findRedPacket();
            if (rp != null && rpFail < 2) {
                Logs.add("[金币页] 点视频流左上角红包");
                tapNode(rp);
                if (!nap(2600)) return false;
                invalidate();
                // 红包点了没开金币页 = 这版快手没有金币页入口（华为 14.10.x 实测：点红包什么都不开），
                // 最多试两次就放弃这条路线，交给任务中心兜底。
                if (!onCoinPage(pageTextN())) {
                    rpFail++;
                    Logs.add("[金币页] 红包点了没开金币页（第 " + rpFail + " 次），这版可能没有金币页入口");
                }
                continue;
            }
            if (rpFail >= 2 && hits(t, Cfg.FEED_POS) >= 2) {
                Logs.add("[金币页] 这版快手红包不开金币页，放弃金币页路线");
                return false;
            }
            if (hits(t, Cfg.FEED_POS) >= 2 || lastReadStale) {
                Logs.add("[金币页] 回视频流首页找红包");
                if (!tapHomeTab()) tapHomeTabBlind();
                if (!nap(1600)) return false;
                continue;
            }
            // 不认识的页面（详情页/任务中心）：先重开一次 App 回视频流，再不行才返回上一级
            if (!reopened) {
                reopened = true;
                Logs.add("[金币页] 重新打开快手回视频流");
                forceHome(c);
                if (!nap(1800)) return false;
                continue;
            }
            Logs.add("[金币页] 退出当前页");
            backOnce();
            if (!nap(1400)) return false;
        }
        // v11.63b：侧边栏开着的时候底栏会被盖住 —— 先按一次返回把抽屉收掉，再走底栏
        String draw = pageTextN();
        if (draw.contains("常用功能") && draw.contains("创作者中心")) {
            Logs.add("[金币页] 侧边栏开着，先收起来");
            backOnce();
            if (!nap(1200)) return false;
            invalidate();
        }
        // v11.63a：短剧页/侧边栏这类页面里「红包」入口被盖住，但底栏「去赚钱」节点还在 ——
        // 最后兜一次：直接点这个节点（不再用坐标猜），点完立刻验金币页。
        AccessibilityNodeInfo lastTab = findLowestExactN("去赚钱");
        if (lastTab != null && NodeUtil.onScreen(lastTab)) {
            Logs.add("[金币页] 兜底：点底栏「去赚钱」");
            tapNode(lastTab);
            if (!nap(2600)) return false;
            invalidate();
            if (earnStrict()) return true;
        }
        // v11.34：进不去时把当前页文字打出来（前 500 字），方便跨版本排查金币页入口文案差异
        String pt = pageTextN();
        if (!onCoinPage(pt)) {
            Logs.add("[金币页] 进不去，当前页文字：" + (pt.length() > 500 ? pt.substring(0, 500) : pt));
        }
        return onCoinPage(pt);
    }

    /** v11.62q：快手 App 内部的「奖励视频」页（看广告领金币的落地页）。 */
    /** v11.62r：广告落地页（飞猪/微视这类「立即下载」页），底部没有快手的「去赚钱」，盲点只会原地打转。 */
    /** v11.62u：浏览任务的落地网格页（「浏览领金币 / 浏览内容最高赚…已完成」），不是金币任务页。 */
    private boolean isBrowseTaskPage() {
        String t = pageTextN();
        // v11.62w：视频流页底部常驻「浏览内容最高赚…」任务挂件，只看文字会把首页也判成浏览页 →
        // 引擎在首页上反复按返回（实测）。首页优先按 FEED_POS 词排除。
        if (hits(t, Cfg.FEED_POS) >= 2) return false;
        return t.contains("浏览内容最高赚") || (t.contains("已完成") && t.contains("最高赚"));
    }

    private boolean isAdLandingPage() {
        String t = pageTextN();
        if (t.contains("立即下载") && (t.contains("热评") || t.contains("高性价比") || t.contains("权限") || t.contains("版本"))) return true;
        return t.contains("可领取") && t.contains("金币") && t.contains("立即下载");
    }

    private boolean isAwardAdPage() {
        if (CUR_CLASS != null && CUR_CLASS.toLowerCase().contains("awardvideo")) return true;
        String t = pageTextN();
        if (t.contains("后可领取") && (t.contains("立即下载") || t.contains("免流量") || t.contains("广告"))) return true;
        return t.contains("后可领取") && t.contains("隐私");
    }

    private boolean enterEarn(Cfg c) {
        int backs = 0, claims = 0;
        int restarts = 0;   // v11.57：清栈也回不去时，划卡片重启 App 的兜底次数
        for (int i = 0; i < 10 && running; i++) {
            if (!guard(c)) return false;
            invalidate();
            closePopups();
            if (earnStrict()) return true;
            if (lastReadStale) { if (!nap(800)) return false; invalidate(); continue; }
            if (handleTaskPopup(c)) continue;
            // v11.62q：快手「奖励视频」页（com.yxcorp.gifshow.ad.neo.video.award.AwardVideoPlayActivity）是
            // App 内部广告页，底部没有「去赚钱」；点它的 × 只是关掉当前这条、马上又顶上一条。
            // 真机实测：旧代码就这样「点关闭→点去赚钱→没进去」无限打转，整轮卡死。
            // 没勾广告时直接按返回退出去（最多两次），退不出去就让本轮结束，别死循环。
            if (!(c != null && c.ads) && isAwardAdPage()) {
                Logs.add("[广告] 在奖励视频页，没勾广告 → 按返回退出");
                backOnce();
                if (!nap(1300)) return false;
                invalidate();
                if (isAwardAdPage()) {
                    backOnce();
                    if (!nap(1300)) return false;
                    invalidate();
                }
                if (!isAwardAdPage()) Logs.add("[广告] 已退出奖励视频页");
                else { Logs.add("[广告] 奖励视频页退不出去，本轮先跳过"); return false; }
                continue;
            }
            if (isAdPage() || adPillText().length() > 0) { Logs.add("[任务] 先把广告处理掉"); waitAd(c, false, true); continue; }
            if (claims < 2) {
                AccessibilityNodeInfo claim = findInTarget(new String[]{"领取奖励", "开心收下", "立即领取", "收下奖励"});
                if (claim != null) {
                    claims++;
                    Logs.add("[任务] 先收下「" + trim(NodeUtil.txt(claim)) + "」");
                    tapNode(claim);
                    if (!nap(1400)) return false;
                    continue;
                }
            }
            // 快手的「今日打卡」是独立弹窗，背后的任务中心此时不会出现在节点树里。
            // 必须先完成打卡，等弹窗关闭后再验屏；不能盲点底栏把弹窗一直留在原地。
            AccessibilityNodeInfo checkin = findInTargetExact(new String[]{"立即打卡", "立即签到"});
            if (checkin != null) {
                Logs.add("[打卡] 点弹窗「" + trim(NodeUtil.txt(checkin)) + "」");
                tapNode(checkin);
                if (!nap(2400)) return false;
                continue;
            }
            // 回到底栏「首页」，再从底栏进金币页
            // v11.62u：浏览任务的网格页（AdKwaiRnActivity）没有底栏，还按「去赚钱」盲点只会点进广告。先退出来。
            if (isBrowseTaskPage()) {
                Logs.add("[任务] 停在浏览任务页，按返回退出去");
                backOnce();
                if (!nap(1300)) return false;
                invalidate();
                continue;
            }
            if (isAdLandingPage()) {
                Logs.add("[广告] 还停在广告落地页，按返回退出去");
                backOnce();
                if (!nap(1300)) return false;
                invalidate();
                continue;
            }
            if (true) {   // v11.57：旧版要「先按过一次返回」才肯找底栏，回家页上空转一次空返回；底栏随时可试
                // 底栏「去赚钱」：先按精确文字找（跨分辨率），找不到再用固定相对位置兜底。
                // 以前用「金币」这类模糊词匹配，会点到左上角金币余额/金币商城，越点越乱。
                AccessibilityNodeInfo earnTab = findExactN("去赚钱");
                if (earnTab != null && NodeUtil.onScreen(earnTab)
                        && NodeUtil.rect(earnTab).centerY() > H * 0.75) {
                    Logs.add("[任务] 点底栏「去赚钱」");
                    tapNode(earnTab);
                    // v11.36：金币页渲染要 4 秒以上，单等 3 秒会误判「没进去」然后连按返回把金币页退出去。
                    // 轮询 earnStrict 最多 8 秒。
                    for (int k = 0; k < 5 && running; k++) {
                        if (!nap(1500)) return false;
                        invalidate();
                        if (earnStrict()) return true;
                    }
                    continue;
                }
                if ("kuaishou".equals(curKey) && hits(pageTextN(), Cfg.FEED_POS) >= 2) {
                    // v11.62v：真机（vivo 1260x2800）实测底栏「去赚钱」是自定义控件、节点树里读不到文字，
                    // 盲点 (0.69W,0.974H) 落在视频热区/广告上，点一次就弹下载弹窗，整轮再也进不去金币页。
                    // 改成走视频流左上角红包入口（finderRedPacket 有节点 + 坐标两条路，实测必进任务中心）。
                    Logs.add("[任务] 底栏读不到「去赚钱」，改走视频流红包入口");
                    if (enterCoinPage(c)) return true;
                    if (!nap(1200)) return false;
                    continue;
                }
            }
            Logs.add("[任务] 退出当前页面（第 " + (backs + 1) + " 次）");
            backs++;
            // 子页面（详情/商城/活动页）底部没有「首页」，盲点底栏没用，先按返回退一层
            if (backs <= 2) {
                backOnce();
            } else if (backs <= 4) {
                if (!tapHomeTab()) tapHomeTabBlind();
            } else {
                if (restarts < 1) {
                    Logs.add("[任务] 回不去，重新打开快手");
                    forceHome(c);
                    restarts++;
                    backs = 0;
                } else {
                    Logs.add("[任务] 清栈也回不去主页，划掉卡片重启");
                    restartTarget(c);
                    restarts = 0;
                    backs = 0;
                }
            }
            if (!nap(1400)) return false;
        }
        return earnStrict();
    }
    /** 严格判定：真的在金币任务页（搜索页、别的活动页一律不算） */
    private boolean earnStrict() {
        String t = pageTextN();
        if (t.length() == 0) { return false; }
        if (lastReadStale) { return false; }
        if ((findExactN("去看视频") != null && t.contains("可任选")) || t.contains("今日视频任务")
                || findExactN("去看看广告") != null || findExactN("去看广告") != null
                || t.contains("今日广告任务") || t.contains("广告完成任务")) { return false; }
        if (NodeUtil.containsAny(t, SEARCH_MARK)) { return false; }
        // v11.62t：浏览任务的落地页（AdKwaiRnActivity 网格卡片，页头「浏览领金币 / 浏览内容最高赚240万金币 / 已完成 1/1500」）
        // 和金币任务页长得像，被上面新增的词误判成金币页 → 引擎在它上面找任务，0 项白转一轮。
        // v11.66：老条件 (已完成 && 最高赚) 在**任务中心本身**也成立（页里就写着「已完成 0/1500」和
        // 「单日最高赚 240 万金币」），结果真金币页被判成浏览落地页 → 引擎在金币页上反复点「去赚钱」进不去。
        // 补一条：页面里有「任务中心」就不算浏览落地页。
        if (t.contains("浏览内容最高赚")
                || (t.contains("已完成") && t.contains("最高赚") && t.indexOf("任务中心") < 0)) return false;
        // v11.36：睡前页（KwaiYodaWebViewActivity）也带「领福利 / 赚金币」字样，会被下面的宽松词误判成
        // 任务页，于是睡前页不退回、主循环在它上面空转（实测 0 项）。用只有睡前页才有的特征词排除。
        if (t.contains("早睡早起") || t.contains("看广告领睡觉补贴") || t.contains("睡前听小说")
                || t.contains("无法播放媒体")) return false;
        // 金币商城/兑换详情不是任务页（有「我的金币」字样，会被下面的强词误判）
        if (t.contains("兑换记录") || t.contains("兑换须知") || t.contains("权益介绍") || t.contains("立即兑换")) return false;
        if (t.indexOf("任务中心") >= 0) return true;
        // 部分机型（如 vivo）任务中心保留底栏「首页/朋友」，会被误判成视频流；先认强任务词。
        if (t.contains("日常任务") || t.contains("我的金币") || t.contains("一键领取")
                || t.contains("领福利") || t.contains("赚金币") || t.contains("任务中心")
                // v11.62s：任务列表往下滑过之后页头「任务中心/日常任务」已经滚出屏幕，
                // 真机上就剩「浏览领金币 / 已完成 1/1500 / 最高240万金币」这些行 —— 旧词表全落空，
                // earnStrict 一直 false，引擎在金币页上反复盲点底栏、被广告页吞掉（实测整轮 0 项）。
                || t.contains("浏览领金币") || t.contains("搜索看广告")
                || (t.contains("已完成") && t.contains("金币") && (t.contains("最高") || t.contains("领福利")))
                || (t.contains("去逛街") && t.contains("金币"))) return true;
        if (hits(t, Cfg.FEED_POS) >= 2) return false;
        if (!NodeUtil.containsAny(t, EARN_A) || !NodeUtil.containsAny(t, EARN_B)) return false;
        int cnt = 0;
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n) || !isDoButton(NodeUtil.txt(n))) continue;
            Rect r = NodeUtil.rect(n);
            if (r.centerX() < W * 0.60 || r.centerY() > H * 0.90) continue;
            cnt++;
            if (cnt >= 2) return true;
        }
        if (t.contains("日常任务") || t.contains("福利中心") || t.contains("金币余额")) return true;
        return false;
    }

    /** 去重用的键：去掉数字和标点，只留前面几个字 */
    private static String norm(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') continue;
            if (ch == ' ' || ch == '·' || ch == '|' || ch == '-' || ch == ',') continue;
            sb.append(ch);
            if (sb.length() >= 10) break;
        }
        return sb.toString();
    }

    /** v11.46：翻页签名——去掉数字（金币数/倒计时会变）和分隔符，用来检测「翻回看过的页面」 */
    private static String scrollSig(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') continue;
            if (ch == ' ' || ch == '·' || ch == '|' || ch == '-' || ch == ',') continue;
            sb.append(ch);
        }
        return sb.toString();
    }

    // ================= 看视频打卡（v11.38） =================

    /**
     * v11.38：看视频打卡——打卡页（365天打卡）的「观看精彩视频（N/6）」任务：
     * ① 任务中心找「连续打卡」行 → 点「去领取」进打卡页；
     * ② 循环点「去观看」看视频，进度 N/6 每次 +1，看完 6 个视频打卡自动完成；
     * ③ 打卡页旁边的「快速通」是付费按钮，只认精确的「去观看」，绝不碰。
     */
    private void doVideoCheckin(Cfg c) {
        if (!guard(c)) return;
        Logs.add("[视频打卡] 找打卡页");
        // ① 进打卡页
        for (int i = 0; i < 6 && running; i++) {
            invalidate();
            closePopups();
            if (onCheckinPage()) break;
            if (!earnStrict()) {
                if (!enterEarn(c)) { Logs.add("[视频打卡] 进不了任务中心，本轮跳过"); return; }
                if (!nap(1500)) return;
                continue;
            }
            // 在任务中心等打卡行渲染出来（任务列表是异步加载的，earnStrict 通过时行可能还没上屏）
            AccessibilityNodeInfo go = null;
            for (int k = 0; k < 4 && running; k++) {
                invalidate();
                go = findCheckinEntry();
                if (go != null) break;
                if (!nap(1500)) return;
            }
            if (go == null) { Logs.add("[视频打卡] 任务中心没找到打卡行，本轮跳过"); return; }
            Logs.add("[视频打卡] 点「" + trim(NodeUtil.txt(go)) + "」进打卡页");
            tapAt(NodeUtil.cx(go), NodeUtil.cy(go));
            if (!nap(3500)) return;
            invalidate();
        }
        if (!onCheckinPage()) { Logs.add("[视频打卡] 没进到打卡页，本轮跳过"); return; }
        Logs.add("[视频打卡] 到打卡页，开始看视频");

        // ② 循环点「去观看」，看完 6 个视频打卡自动完成
        int done = 0;
        for (int i = 0; i < 10 && running; i++) {
            mark("视频打卡·观看 " + (i + 1) + "/10");
            invalidate();
            AccessibilityNodeInfo go = findInTargetExact(new String[]{"去观看"});
            if (go == null) {
                Logs.add("[视频打卡] 打卡页没有「去观看」了（任务已完成），打卡结束");
                break;
            }
            int before = videoCheckinProgress();
            Logs.add("[视频打卡] 点「去观看」看视频（当前 " + (before < 0 ? "?" : before) + "/6）");
            tapAt(NodeUtil.cx(go), NodeUtil.cy(go));
            if (!nap(7000)) return;
            invalidate();
            int after = videoCheckinProgress();
            if (after > 0) done = after;
            if (after >= 6) { Logs.add("[视频打卡] 6 个视频看完，打卡完成"); break; }
            // 进度没涨（视频没计上）连续 3 次就收工，防死循环
            if (after == before && i >= 2) { Logs.add("[视频打卡] 连续几次进度没涨，本轮收工"); break; }
        }
        Logs.add("[视频打卡] 本轮进度到 " + done + "/6，回任务页");

        // ③ 回任务页（打卡页在快手 WebView 里，BACK 退到任务中心）
        if (!onTarget()) openApp(c);
        if (!nap(1500)) return;
    }

    /** 是不是「365天打卡」页：含 观看精彩视频 / 今日打卡任务 / 365天打卡 */
    private boolean onCheckinPage() {
        String t = pageTextN();
        return t.contains("观看精彩视频") || t.contains("今日打卡任务") || t.contains("365天打卡");
    }

    /** 打卡页「观看精彩视频（N/6）」的 N；读不到返回 -1 */
    private int videoCheckinProgress() {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("观看精彩视频[（(]\\s*(\\d+)\\s*/\\s*(\\d+)").matcher(pageTextN());
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Throwable ignored) { }
        }
        return -1;
    }

    /** 任务中心里「连续打卡」行的右侧按钮（去领取/去观看/去完成） */
    private AccessibilityNodeInfo findCheckinEntry() {
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
            String t = NodeUtil.txt(n);
            if (t.length() == 0 || t.length() > 8) continue;
            if (!(t.equals("去领取") || t.equals("去观看") || t.equals("去完成"))) continue;
            Rect r = NodeUtil.rect(n);
            if (r.centerX() < W * 0.60 || r.centerY() > H * 0.90) continue;
            if (isDanger(t)) continue;
            String row = rowText(r.centerY(), r.centerX());
            if (row.contains("打卡")) return n;
        }
        return null;
    }

    // ================= 开宝箱 =================

    /** 这屏文字是不是宝箱结果弹窗（二选一 / 到账 / 冷却 / 开了视频） */
    private static boolean chestResultSignal(String t) {
        return t != null && (t.contains("直接领") || t.contains("看视频领更多") || t.contains("请选择宝箱奖励")
                || t.contains("开宝箱奖励已到账") || t.contains("宝箱奖励")
                || t.contains("冷却") || t.contains("还未开启")
                || t.contains("后可领取") || t.contains("秒可得"));
    }

    private void doChest(Cfg c) {
        if (!guard(c)) return;
        lastSimple = false;
        lastXifan = false;
        lastSearch = false;
        lastFeedTask = false;
        lastLingqian = false;
        Logs.add("[宝箱] 找浮动宝箱");
        if ("kuaishou".equals(curKey)) {
            // v11.36：快手版本差异巨大，宝箱有两条入口，都走，**金币页优先**：
            //  ① 金币页 = 底栏「去赚钱」，宝箱徽章在金币页右下角（拆成「点击/领/N」三个文字节点）——实测可点、可到账；
            //  ② 视频流左上角红包（tk_uge_red_packet）——这版点它直接开宝箱二选一弹窗，但**程序手势点这个位置不生效**
            //     （手动 input tap 同坐标能开，属输入投递怪癖），只作兜底。
            // 先确认是不是已经在金币页；不在就依次：点「去赚钱」→ 点红包 → 全屏子页按返回/清栈。
            boolean onCoin = false;
            int backs = 0;   // v11.36：全屏子页（照片/视频详情）没有底栏，先按返回，退不出清栈
            int restarts = 0;   // v11.57：清栈也回不去时，划卡片重启 App（否则会一整晚卡在活动页空转）
            for (int i = 0; i < 6 && running; i++) {
                invalidate();
                closePopups();
                if (earnStrict()) { onCoin = true; break; }
                if (handleTaskPopup(c)) continue;
                // ① 底栏「去赚钱」就是金币页（新版，首选路线）
                AccessibilityNodeInfo earnTab = findExactN("去赚钱");
                if (earnTab != null && NodeUtil.onScreen(earnTab)
                        && NodeUtil.rect(earnTab).centerY() > H * 0.88f) {
                    Logs.add("[宝箱] 点底栏「去赚钱」进金币页");
                    tapNode(earnTab);
                    // v11.36：金币页渲染要 4 秒以上，单等 3 秒会误判「没进去」然后按返回把金币页退出去。
                    // 轮询 earnStrict 最多 8 秒，确认进去了再走徽章路线。
                    for (int k = 0; k < 5 && running; k++) {
                        if (!nap(1500)) return;
                        invalidate();
                        if (earnStrict() || onCoinPage(pageTextN())) { onCoin = true; break; }
                    }
                    if (onCoin) break;
                    // v11.66：进没进去都留一条现场（金币页文字只打印前 70 字），下次再「进不去」能直接定位
                    Logs.add("[宝箱] 点完还没认出金币页，当前页：" + trim(pageTextN()));
                    continue;
                }
                // ② 视频流左上角红包（兜底：这版点它直接开宝箱二选一弹窗，不开金币页）
                AccessibilityNodeInfo rp = findRedPacket();
                if (rp != null) {
                    Logs.add("[宝箱] 点视频流左上角红包（节点定位）");
                    tapNode(rp);
                    if (!nap(2000)) return;
                    String ptR = "";
                    for (int k = 0; k < 5 && running; k++) {
                        if (!nap(1500)) return;
                        invalidate();
                        ptR = pageTextN();
                        if (chestResultSignal(ptR)) break;
                    }
                    if (chestResultSignal(ptR)) {
                        Logs.add("[宝箱] 红包直接开了宝箱弹窗，处理结果");
                        handleChestResult(c);
                        return;
                    }
                    continue;
                }
                // ③ 当前是全屏子页（照片/视频详情，没有底栏）：先按一次返回，退不出就清栈回主页
                if (backs < 2) {
                    backs++;
                    Logs.add("[宝箱] 这页没有底栏入口，按一次返回（第 " + backs + " 次）");
                    if (!safeBack(c)) return;
                } else {
                    if (restarts < 1) {
                        Logs.add("[宝箱] 退不回有底栏的页面，清栈回主页");
                        forceHome(c);
                        restarts++;
                        backs = 0;
                        if (!nap(1800)) return;
                    } else {
                        Logs.add("[宝箱] 清栈也回不到主页，划掉卡片重启 App");
                        restartTarget(c);
                        restarts = 0;
                        backs = 0;
                        if (!nap(2500)) return;
                    }
                }
            }
            if (!onCoin) { Logs.add("[宝箱] 没到金币页，本轮不盲点宝箱"); return; }
            if (!guard(c)) return;

            // ① 找宝箱徽章：金币页右下角（页面刚拉回时徽章可能还没渲染出来，轮询几次等它出现，
            // v11.36 实测：从别的 App 拉回金币页后立刻扫，徽章节点还没上屏 → 误判「没有宝箱入口」）
            boolean stillCoin = earnStrict();
            boolean tapped = false;
            AccessibilityNodeInfo chest = null;
            // v11.40：徽章的「点击/领/N」拆字节点是异步渲染的，从别页拉回金币页后 4 次（约 6 秒）常等不到，
            // 就退到盲点——而盲点坐标会和「去投币/去领取」任务按钮重叠点错。轮询加到 8 次（约 12 秒）等节点上屏，
            // 优先用文字节点的精准坐标点（不会点到旁边任务按钮）。
            for (int k = 0; k < 8 && running; k++) {
                invalidate();
                chest = findChestBadge();
                if (chest == null) chest = pickChest();
                if (chest != null) break;
                stillCoin = earnStrict();
                if (!nap(1500)) return;
            }
            if (chest != null) {
                Logs.add("[宝箱] 点右下宝箱「" + trim(NodeUtil.txt(chest)) + "」");
                tapChestNode(chest);
                tapped = true;
            } else {
                AccessibilityNodeInfo n = findInTarget(new String[]{"开宝箱得金币", "开宝箱", "领取宝箱"});
                if (n != null) {
                    Logs.add("[宝箱] 点「" + trim(NodeUtil.txt(n)) + "」");
                    tapNode(n);
                    tapped = true;
                }
            }
            if (!tapped) {
                // v11.32：图片宝箱（纯图片无文字）的判定放宽——只要是金币页（含 任务中心/我的金币/看广告得金币），
                // 且没有视频流底栏特征（首页/朋友），就按已验证的右下图片位盲点。
                // 旧版要求「任务中心 + 签到7天」同时命中，很多账号没有这一行，宝箱永远开不了。
                // v11.36：盲点位从 (0.88W,0.94H) 改到 (0.88W,0.92H)——实测徽章容器在 0.86~1.0W / 0.85~0.93H，
                // 旧位置落在徽章外，点了个空。
                String pt = pageTextN();
                // v11.39：earnStrict（stillCoin）已确认在金币页，不再用「不含首页/朋友」排除——
                // 金币页底部导航栏本来就带「首页/朋友」标签，旧条件把图片宝箱（无文字节点）的盲点兜底永远挡掉了。
                // v11.40：原盲点 (0.88W,0.92H) 与「去投币/去领取」任务按钮（y≈0.92~0.94H）重叠，会点错打开广告页。
                // 实测徽章文字节点中心在 (0.87W, 0.918H)，盲点上移到 0.91H 避开任务按钮行（仅作文字节点找不到时的兜底）。
                if (!lastReadStale && stillCoin
                        && (pt.contains("任务中心") || pt.contains("我的金币") || pt.contains("看广告得金币"))) {
                    Logs.add("[宝箱] 点右下图片宝箱（金币页已确认布局）");
                    tapAt((int) (W * 0.87f), (int) (H * 0.91f));
                    tapped = true;
                } else {
                    Logs.add("[宝箱] 这一屏没有可点的宝箱入口");
                    return;
                }
            }
            // ② 轮询等宝箱结果（v11.36 实测：这版快手的二选一弹窗要 4~5 秒才渲染出来，
            // 旧版固定等 3 秒就判「没信号」，把刚出现的弹窗当残窗关掉、奖励全丢。最多等约 8 秒）
            String pt2 = "";
            // v11.47：以前只等 8 秒（5×1600）就判「没信号」，而二选一弹窗真机要 4~5 秒才渲染完，
            // 慢机型上经常刚出现就被当残窗处理掉。放宽到约 14 秒（8×1800）。
            for (int k = 0; k < 16 && running; k++) {
                if (!nap(900)) return;
                invalidate();
                pt2 = pageTextN();
                if (chestResultSignal(pt2) || isAdPage() || adPillText().length() > 0) break;
                // v11.59：宝箱面板（倒计时未结束）本身就是要处理的结果，不用傻等满 14 秒。
                // 实测旧版点完徽章要 14 秒才轮到面板处理器，白等 10 秒以上。
                if (pt2.contains("个宝箱可开启") || pt2.contains("才能开宝箱")) break;
            }
            // ③ 没等到宝箱信号 → 可能是遮罩弹窗（邀好友/优惠券）挡着，先清一次再重新判断
            if (!pt2.contains("直接领") && !pt2.contains("宝箱") && !pt2.contains("后可领取")
                    && !pt2.contains("秒可得") && !isAdPage() && adPillText().length() == 0) {
                closePopups();
                if (!nap(1200)) return;
                invalidate();
                pt2 = pageTextN();
            }

            // ④ 看宝箱结果（二选一/到账/冷却/开视频），抽成 handleChestResult 与红包直开弹窗路线共用
            handleChestResult(c);
            return;
        }
        if (!earnStrict()) {
            if (!enterEarn(c)) { Logs.add("[宝箱] 没到金币页，跳过"); return; }
            if (!nap(1200)) return;
        }
        for (int i = 0; i < 4 && running; i++) {
            invalidate();
            AccessibilityNodeInfo n = pickChest();
            if (n == null) { Logs.add("[宝箱] 这屏没看到宝箱"); break; }
            Logs.add("[宝箱] 点「" + trim(NodeUtil.txt(n)) + "」");
            tapNode(n);
            if (!nap(2600)) return;
            invalidate();
            closePopups();
            AccessibilityNodeInfo ok = findInTarget(new String[]{"开心收下", "立即领取", "知道了", "确定"});
            if (ok != null) { tapNode(ok); if (!nap(1300)) return; }
        }
    }

    /**
     * v11.46（用户要求「开宝箱看完视频应该返回任务点宝箱打开」）：
     * 宝箱「看视频领更多」的视频看完后，旧版只在金币页干等 18 秒到账弹窗，等不到就整轮结束；
     * 真机实测到账弹窗会延迟出现（2 分钟后抓屏仍有「看视频奖励已到账 66 金币」）。
     * 这里改为：回金币任务页 → 重新点一次右下宝箱徽章 → 等到账/领取并关弹窗。
     */
    private void reopenChestAfterVideo(Cfg c) {
        if (!running) return;
        mark("宝箱·回任务页点宝箱");
        Logs.add("[宝箱视频] 看完视频，返回任务页再点宝箱领取");
        for (int k = 0; k < 3 && running; k++) {
            if (earnStrict()) break;
            if (!enterEarn(c)) { Logs.add("[宝箱视频] 回不到金币页"); return; }
            if (!nap(1500)) return;
            invalidate();
        }
        if (!earnStrict()) { Logs.add("[宝箱视频] 不在金币页，放弃领取"); return; }

        // 等徽章渲染出来（这版徽章多半是图片无文字节点，等 4 轮 ~5 秒就够，别干等 28 秒）
        AccessibilityNodeInfo chest = null;
        for (int k = 0; k < 4 && running; k++) {
            mark("宝箱·找宝箱徽章 " + (k + 1) + "/4");
            invalidate();
            chest = findChestBadge();
            if (chest == null) chest = pickChest();
            if (chest != null) break;
            if (!earnStrict()) break;
            if (!nap(1200)) return;
        }
        if (chest != null) {
            Logs.add("[宝箱视频] 点宝箱「" + trim(NodeUtil.txt(chest)) + "」领到账");
            tapAt(NodeUtil.cx(chest), NodeUtil.cy(chest));
        } else {
            Logs.add("[宝箱视频] 没读到徽章，按金币页右下宝箱位置点一次");
            tapAt((int) (W * 0.87f), (int) (H * 0.91f));
        }

        // 等到账/领取信号，最多约 15 秒
        for (int k = 0; k < 10 && running; k++) {
            mark("宝箱·等到账 " + (k + 1) + "/10");
            if (!nap(1500)) return;
            invalidate();
            String t = pageTextN();
            if (t.contains("奖励已到账") || t.contains("已到账") || t.contains("宝箱奖励")
                    || t.contains("恭喜获得")) {
                Logs.add("[宝箱视频] 到账弹窗出现，关闭弹窗");
                closeChestPopup(c);
                return;
            }
            AccessibilityNodeInfo claim = findInTarget(new String[]{"开心收下", "立即领取", "领取奖励", "收下", "知道了"});
            if (claim != null && !isDanger(NodeUtil.txt(claim))) {
                Logs.add("[宝箱视频] 点「" + trim(NodeUtil.txt(claim)) + "」领取");
                tapAt(NodeUtil.cx(claim), NodeUtil.cy(claim));
                if (!nap(1500)) return;
                return;
            }
            // 又弹二选一：这次只点「直接领」，绝不再开一条视频
            if (t.contains("直接领") || t.contains("看视频领更多")) {
                AccessibilityNodeInfo direct = findInTargetExact(new String[]{"直接领"});
                if (direct != null) {
                    Logs.add("[宝箱视频] 又弹二选一，点「直接领」");
                    tapAt(NodeUtil.cx(direct), NodeUtil.cy(direct));
                    if (!nap(1500)) return;
                    return;
                }
            }
        }
        Logs.add("[宝箱视频] 重新点宝箱后没等到到账信号，收尾");
    }

    /**
     * v11.36：宝箱点开后的结果处理（视频流红包直开弹窗、金币页徽章两条路线共用）。
     *  二选一 → closePopups（「看视频领更多」点不开视频时会自动改点「直接领」）；
     *  到账/冷却 → 关弹窗；开了视频 → waitAd 结算；有收下按钮就点。
     */
    private void handleChestResult(Cfg c) {
        invalidate();
        String pt2 = pageTextN();
        if (pt2.contains("直接领") || pt2.contains("看视频领更多") || pt2.contains("请选择宝箱奖励")) {
            Logs.add("[宝箱] 宝箱二选一弹窗，交给弹窗处理器");
            closePopups();
            return;
        }
        if (pt2.contains("开宝箱奖励已到账") || pt2.contains("宝箱奖励")) {
            Logs.add("[宝箱] 奖励已到账，关闭弹窗，不点追加广告");
            closeChestPopup(c);
            return;
        }
        if (pt2.contains("冷却") || pt2.contains("还未开启")) {
            Logs.add("[宝箱] 宝箱冷却中，关闭弹窗跳过");
            closeChestPopup(c);
            return;
        }
        if (isAdPage() || adPillText().length() > 0 || pt2.contains("后可领取") || pt2.contains("秒可得")) {
            Logs.add("[宝箱] 宝箱开了视频，等看完结算");
            // v11.46：统一走宝箱视频分支（00:XX 倒计时识别 + 视频流上滑），看完回任务页重新点宝箱
            int got = waitAd(c, true);
            if (got == 0) reopenChestAfterVideo(c);
            return;
        }
        // v11.49（用户报「开宝箱点开弹窗看了一会就关闭」）：这是宝箱面板——
        // 「倒计时结束，才能开宝箱哦 / 今天共有20个宝箱可开启 / 去看广告得最高3000金币」。
        // 旧版既不认识这屏、也不会点那个广告按钮，等 12 秒就按返回关掉，用户看到的就是「看一眼就关了」。
        // 现在直接点广告按钮，把 3000 金币拿到手；拿不到再按普通宝箱流程重开。
        if (pt2.contains("才能开宝箱") || pt2.contains("个宝箱可开启") || pt2.contains("去看广告得")) {
            // v11.64：面板里如果还有「开宝箱/立即开启」这种节点，先点它 —— 有的账号倒计时已经过了，
            // 面板本身就是能直接开的那一下；点完等 2.5 秒交给下一轮去认二选一。真的只有广告按钮才关掉。
            AccessibilityNodeInfo openBtn = findInTarget(new String[]{"立即开启", "开宝箱", "开启宝箱", "点击开启"});
            if (openBtn != null && !isDanger(NodeUtil.txt(openBtn))) {
                Logs.add("[宝箱] 宝箱面板 → 点「" + trim(NodeUtil.txt(openBtn)) + "」直接开");
                tapChestNode(openBtn);
                if (!nap(2500)) return;
                if (chestResultSignal(pageTextN())) { handleChestResult(c); return; }
            }
            if (!c.ads) {
                // 没勾「看广告」就不进广告链：这个面板唯一的动作就是看广告，直接关掉继续下一项
                Logs.add("[宝箱] 没勾「看广告」，宝箱面板直接关掉");
                closeChestPopup(c);
                return;
            }
            AccessibilityNodeInfo adBtn = findInTarget(new String[]{"去看广告", "看广告得", "去观看广告"});
            if (adBtn != null && !isDanger(NodeUtil.txt(adBtn))) {
                Logs.add("[宝箱] 宝箱面板 → 点「" + trim(NodeUtil.txt(adBtn)) + "」看广告赚金币");
                tapAt(NodeUtil.cx(adBtn), NodeUtil.cy(adBtn));
                if (!nap(2600)) return;
                int adGot = waitAd(c, true);
                if (adGot == 0) reopenChestAfterVideo(c);
                return;
            }
            Logs.add("[宝箱] 宝箱面板没找到广告按钮，按冷却弹窗关掉");
            closeChestPopup(c);
            return;
        }
        AccessibilityNodeInfo ok = findInTarget(new String[]{"开心收下", "立即领取", "知道了", "确定", "收下"});
        if (ok != null) {
            Logs.add("[宝箱] 点「" + trim(NodeUtil.txt(ok)) + "」收下");
            tapNode(ok);
            if (!nap(1300)) return;
            return;
        }
        // v11.47（用户报「点开宝箱的弹窗看了一会就关闭了」）：宝箱弹窗是异步渲染的，
        // 旧版读一次没有到账信号就 closeChestPopup 盲关，弹窗刚出现就被关掉。
        // 现在最多再等约 12 秒：期间出现到账/二选一/冷却/领取按钮都按对应流程处理；
        // 什么都没等到、但页面上确实有宝箱/奖励字样时，**不关弹窗**，留给下一轮处理。
        Logs.add("[宝箱] 没读到结果信号，先给弹窗 12 秒渲染时间，不急着关");
        for (int k = 0; k < 6 && running; k++) {
            mark("宝箱·等弹窗 " + (k + 1) + "/6");
            if (!nap(2000)) return;
            invalidate();
            String pt3 = pageTextN();
            if (pt3.contains("开宝箱奖励已到账") || pt3.contains("宝箱奖励") || pt3.contains("奖励已到账")) {
                Logs.add("[宝箱] 到账弹窗出现了，关闭弹窗");
                closeChestPopup(c);
                return;
            }
            if (pt3.contains("请选择宝箱奖励") || pt3.contains("直接领") || pt3.contains("看视频领更多")) {
                Logs.add("[宝箱] 二选一弹窗出现了，交给弹窗处理器（勾了看广告才开视频）");
                closePopups();
                return;
            }
            if (pt3.contains("冷却") || pt3.contains("还未开启")) {
                Logs.add("[宝箱] 宝箱冷却中，关闭弹窗跳过");
                closeChestPopup(c);
                return;
            }
            AccessibilityNodeInfo b = findInTarget(new String[]{"开心收下", "立即领取", "知道了", "确定", "收下"});
            if (b != null && !isDanger(NodeUtil.txt(b))) {
                Logs.add("[宝箱] 弹窗里有「" + trim(NodeUtil.txt(b)) + "」，点它收下");
                tapNode(b);
                if (!nap(1300)) return;
                return;
            }
            if (!earnStrict() && !isAdPage() && adPillText().length() == 0) {
                // 已经离开金币页/弹窗场景，别在这里空等
                Logs.add("[宝箱] 已不在宝箱页面，收尾");
                return;
            }
        }
        String left = pageTextN();
        if (left.contains("宝箱") || left.contains("奖励") || left.contains("金币")) {
            Logs.add("[宝箱] 弹窗还在但没有可读按钮，这一轮先不关（避免奖励弹窗一闪就被关掉）");
        } else {
            Logs.add("[宝箱] 这屏没有宝箱弹窗了，收尾");
        }
    }

    /**
     * v11.32：关闭宝箱弹窗（到账/冷却弹窗）。找关闭控件 → 盲点弹窗右上的 × → 最后按一次返回。
     * 宝箱弹窗按返回安全：奖励已到账的不会丢，冷却弹窗按返回只是关掉。
     */
    private void closeChestPopup(Cfg c) {
        // v11.52：旧版固定 3 轮「读屏→找 ×→盲点→再读屏」，宝箱面板一次收尾要 15~20 秒。
        // 真机截图确认宝箱面板的 × 在 (0.91W, 0.29H)，先点它；一次不成再走通用兜底 + 返回。
        invalidate();
        AccessibilityNodeInfo x = findClose();
        if (x != null) {
            Logs.add("[宝箱] 关闭弹窗「" + trim(NodeUtil.txt(x)) + "」");
            tapCloseNode(x);
            if (!nap(1200)) return;
        } else {
            Logs.add("[宝箱] 点弹窗右上 × 关闭");
            tapAt((int) (W * 0.91f), (int) (H * 0.29f));
            if (!nap(1100)) return;
        }
        invalidate();
        String t = pageTextN();
        if (t.contains("个宝箱可开启") || t.contains("才能开宝箱") || t.contains("奖励已到账")
                || t.contains("直接领") || t.contains("看视频领更多")) {
            Logs.add("[宝箱] 弹窗还没关，按一次返回");
            backOnce();
            if (!nap(1200)) return;
            invalidate();
        }
    }

    /**
     * v11.36：金币页右下角的宝箱徽章。这版快手的徽章是拆成「点击 / 领 / N」三个文字节点的，
     * 「点击领N」整词一个节点都不存在，旧 pickChest 认不到 → 宝箱永远点不到（用户报的「宝箱开不了」）。
     * 这里认单独的「点击 / 点击领 / 点击开」词，限定右下角 + 目标包 + 危险词排除，防误配。
     * 徽章外层是可点的 ViewGroup，点文字节点中心即可命中。
     */
    private AccessibilityNodeInfo findChestBadge() {
        String[] no = {"登录", "支付宝", "蚂蚁", "森林", "淘宝", "美团", "微信", "邀请", "好友", "下载"};
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
            String t = NodeUtil.txt(n);
            if (t.length() == 0 || t.length() > 8) continue;
            boolean hit = t.contains("点击领") || t.contains("点击开") || t.equals("点击")
                    || t.contains("开宝箱") || t.contains("拆红包") || t.contains("领红包") || t.contains("宝箱");
            if (!hit) continue;
            if (NodeUtil.containsAny(t, no)) continue;
            if (isDanger(t)) continue;
            Rect r = NodeUtil.rect(n);
            if (r.centerY() < H * 0.70f) continue;      // 右下角
            if (r.centerX() < W * 0.55f) continue;
            return n;
        }
        return null;
    }

    /** 浮动宝箱只可能在右下角，且不能是推广别家 App 的按钮 */
    private AccessibilityNodeInfo pickChest() {
        String[] kws = {"点击领", "点击开", "开宝箱", "拆红包", "领红包", "宝箱"};
        String[] no = {"登录", "支付宝", "蚂蚁", "森林", "淘宝", "美团", "微信", "邀请", "好友", "下载"};
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String t = NodeUtil.txt(n);
            if (t.length() == 0 || t.length() > 10) continue;
            if (!NodeUtil.inPkg(n, target)) continue;
            if (NodeUtil.indexOfAny(t, kws) < 0) continue;
            if (NodeUtil.containsAny(t, no)) continue;
            if (isDanger(t)) continue;
            Rect r = NodeUtil.rect(n);
            if (r.centerY() < H * 0.78) continue;      // 右下角
            if (r.centerX() < W * 0.58) continue;
            return n;
        }
        return null;
    }

    // ================= 广告打卡 =================

    private void doAds(Cfg c) {
        if (!guard(c)) return;
        Logs.add("[广告] 开始，最多 " + c.adsMax + " 个，每个至少看 " + c.adWatchSec + " 秒");
        int ok = 0;
        int fails = 0;
        boolean triedCoinPage = false;      // v11.34：金币页路线试过一次没成功就不再重复
        boolean triedTaskCenter = false;    // v11.34：任务中心路线试过一次就不再重复
        for (int i = 1; i <= c.adsMax && running; ) {
            mark("看广告·准备第 " + (ok + 1) + " 个");
            if (!guard(c)) return;
            if (escapeNoisePage()) continue;
            closePopups();
            // v11.34：入口查找顺序 ① 当前页直接找——华为版快手任务中心自带「连续刷广告得金币 → 领金币」，
            // 根本不需要金币页（旧版强制先进金币页，华为全失败）；
            // ② 金币页（新版快手的红包入口，只试一次）；③ 任务中心（各版本任务中心直接有广告任务行）。
            AccessibilityNodeInfo n = pickAdEntry();
            boolean found = (n != null);
            if (!found && !triedCoinPage && !onCoinPage(pageTextN())) {
                triedCoinPage = true;
                Logs.add("[广告] 当前页没入口，进金币页找");
                if (enterCoinPage(c)) {
                    nap(1500);
                    n = pickAdEntry();
                    found = (n != null);
                }
            }
            if (!found && !triedTaskCenter) {
                triedTaskCenter = true;
                Logs.add("[广告] 回任务中心找广告任务行");
                if (enterEarn(c)) {
                    nap(1500);
                    n = pickAdEntry();
                    found = (n != null);
                }
            }
            // 365 打卡页路线（金币页路线适用）：进「连续打卡」页再找「观看广告」行
            if (found && ksCheckinEntryNeeded()) {
                // 「连续打卡」入口只点一次：以前滚动 5 次找它，会把「看广告得金币」那一行滚出屏幕。
                AccessibilityNodeInfo checkin = pickCheckinEntry();
                if (checkin != null) {
                    Logs.add("[广告] 进「连续打卡」页");
                    tapNode(checkin);
                    if (!nap(5000)) return;
                    invalidate();
                    n = pickAdEntry();
                    found = (n != null);
                }
            }
            // 本屏没入口就下滑再找（最多 3 屏）
            for (int scan = 0; scan < 3 && running && !found; scan++) {
                if (!onTarget()) guard(c);
                n = pickAdEntry();
                if (n != null) { found = true; break; }
                if (scan < 2) {
                    Logs.add("[广告] 本屏没看到广告入口，下滑找");
                    scrollDown();
                    if (!nap(1500)) return;
                    invalidate();
                }
            }
            if (!found) {
                Logs.add("[广告] 当前页/金币页/任务中心都没有广告入口，结束");
                break;
            }
            String label = NodeUtil.txt(n);
            if (isDanger(label)) { continue; }
            Logs.add("[广告] 第 " + (ok + 1) + "/" + c.adsMax + " 个 →「" + trim(label) + "」");
            tapNode(n);
            if (!nap(2800)) return;
            invalidate();
            AccessibilityNodeInfo popupGo = findInTargetExact(new String[]{"去看看广告", "去看广告"});
            String popup = pageTextN();
            if (popupGo != null || NodeUtil.containsAny(popup, new String[]{"今日广告任务", "任选一种方式", "广告完成任务"})) {
                AccessibilityNodeInfo go = popupGo != null ? popupGo : findInTargetExact(new String[]{"立即观看"});
                if (go == null) { Logs.add("[广告] 没找到免费「去看看广告」，不点快速通"); break; }
                Logs.add("[广告] 点弹窗「" + trim(NodeUtil.txt(go)) + "」");
                tapNode(go);
                if (!nap(2800)) return;
            }
            int got = waitAd(c);
            ok += got;
            if (got == 0) {
                fails++;
                Logs.add("[广告] 这一条没拿到奖励（第 " + fails + " 次失败）");
                // v11.33：用户要「全部看完」——连续失败容忍从 2 放宽到 4（有的广告形态结算文案读不到），
                // 靠 mark() 修复的看门狗不会再中途掐死整轮，直到看完 adsMax 或当天没有广告入口。
                if (fails >= 4) { Logs.add("[广告] 连续 4 条没结算成功，先结束"); break; }
            } else {
                fails = 0;
                i++;
            }
        }
        if (running) Logs.add("[广告] 结束，本次完成 " + ok + " 个");
        closePopups();
        // v11.32：收尾兜底——如果上一条广告结算后停在落地页（endcard）没退回来，按一次返回回金币页，
        // 避免「广告看完了但卡在页面上」直接进入下一轮。
        for (int k = 0; k < 2 && running; k++) {
            invalidate();
            String pt = pageTextN();
            if (adPillText().length() == 0 && !isAdPage() && !pt.contains("已成功领取") && !pt.contains("立即打开")) break;
            backOnce();   // v11.39：原 if/else 两分支完全相同，直接调一次
            if (!nap(1500)) return;
        }
    }

    private boolean ksCheckinEntryNeeded() {
        if (!"kuaishou".equals(curKey)) return false;
        String t = pageTextN();
        return !(t.contains("今日打卡任务") || (t.contains("每日签到") && t.contains("观看广告")));
    }

    /** 任务中心里「连续打卡 / 白拿好礼」那一行的右侧按钮。 */
    private AccessibilityNodeInfo pickCheckinEntry() {
        if (lastReadStale) return null;
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
            String t = NodeUtil.txt(n);
            if (!t.equals("去领取") && !t.equals("领福利") && !t.equals("去观看") && !t.equals("立即去")) continue;
            Rect r = NodeUtil.rect(n);
            if (r.centerX() < W * 0.60 || r.centerY() > H * 0.90) continue;
            String row = rowText(r.centerY(), r.centerX());
            if (!NodeUtil.containsAny(row, new String[]{"连续打卡", "白拿好礼", "白拿新款手机", "365天"})) continue;
            if (NodeUtil.containsAny(row, NEVER) || isDanger(row)) continue;
            return n;
        }
        return null;
    }

    /** 只选同一行标题明确含「广告」的按钮，避免点到上方 40 分钟视频任务。 */
    private AccessibilityNodeInfo pickAdEntry() {
        if (lastReadStale) return null;
        // v11.36：两遍扫描。第一遍只认「行文字含广告」的入口——这版金币页上「6金币待领取，继续看视频得金币
        // →领金币」这种看视频任务排在「看广告得金币 →领福利」前面，旧版按节点顺序先点到它，开的是普通
        // 奖励视频（没有广告特征），waitAd 等不到就判「没广告」整条丢掉。第二遍才放宽到「只要不是危险词」
        //（有的机型行标题读不全，旧注释里说的兼容保留）。
        for (boolean strict : new boolean[]{true, false}) {
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n) || !NodeUtil.inPkg(n, target)) continue;
                String t = NodeUtil.txt(n);
                if (t.length() == 0 || t.length() > 8) continue;
                boolean hit = t.contains("去观看") || t.contains("立即观看") || t.contains("去领取")
                        || t.equals("领福利") || t.equals("领金币") || t.equals("立即领取");
                if (!hit) continue;
                Rect r = NodeUtil.rect(n);
                if (r.centerX() < W * 0.60 || r.centerY() > H * 0.90) continue;
                String row = rowText(r.centerY(), r.centerX());
                boolean adBtn = t.equals("领福利") || t.equals("领金币") || t.equals("立即领取");
                if (adBtn) {
                    if (NodeUtil.containsAny(row, NEVER) || isDanger(row)) continue;
                    if (strict && !row.contains("广告")) continue;
                    return n;
                }
                if (!row.contains("广告") || NodeUtil.containsAny(row, NEVER) || isDanger(row)) continue;
                return n;
            }
        }
        return null;
    }

    /** v11.40：宝箱「看视频领更多」激励视频页特征——「免流量观看中」或「00:29」这类 mm:ss 倒计时。
     *  通用广告识别（video_countdown 胶囊 / 后可领取 / 跳过广告）认不出它，单独判定。 */
    private static boolean chestVideoPage(String t) {
        if (t == null) return false;
        if (t.contains("免流量观看中")) return true;
        // 宝箱激励视频倒计时是 00:29 → 00:00（分钟恒为 00）；
        // 不能用 \d{1,2}:\d{2}，否则会误匹配侧边栏「12:34」这类时间文字，导致 sawAd 一直为 true 空转到超时。
        return java.util.regex.Pattern.compile("\\b00:\\d{2}\\b").matcher(t).find();
    }

    /** 等到广告看完并结算；返回本次真正领到奖励的广告个数 */
    private int waitAd(Cfg c) { return waitAd(c, false, false); }

    /** v11.40：chestVideo=true 表示这是宝箱「看视频领更多」的激励视频——加载+播放要 15~30 秒，
     *  不能用广告库存探测的 7.5 秒暖机就判负，必须等够时长让视频播完结算。 */
    private int waitAd(Cfg c, boolean chestVideo) { return waitAd(c, chestVideo, false); }

    /** v11.68：forceWatch=true = 这个广告是**任务本身**（搜索看广告/看广告得金币）要求的，
     *  哪怕没勾「看广告」也得看完结算，否则任务永远完不成、金币永远不到账。 */
    private int waitAd(Cfg c, boolean chestVideo, boolean forceWatch) {
        // v11.58：配置里没勾「看广告」就别顺着广告链往下看——真机跑测发现启动广告会被整支看完（13 秒 + 3 条连播）。
        // 这里只做关广告：找到 × 就点，找不到按一次返回；返回 0 表示这次没有靠广告赚到金币。
        if (!forceWatch && c != null && !c.ads) {
            Logs.add("[广告] 没勾「看广告」，这层广告直接关掉，不往下看");
            AccessibilityNodeInfo x = findClose();
            if (x != null) {
                Logs.add("[广告] 点关闭「" + trim(NodeUtil.txt(x)) + "」");
                tapCloseNode(x);
            } else {
                backOnce();
            }
            nap(800);
            return 0;
        }
        // v11.17：真机抓到的快手激励广告结构（vivo 1260×2800）：
        //  · id=video_countdown，文字「7s后可领取222金币」→「已成功领取222金币」；
        //  · id=video_countdown_end_icon（倒计时胶囊右端，即用户说的「左上角 ×」），结算必须点它，不能按返回；
        //  · 结算后弹「再看1个 最高领3000金币」，× 关闭即可回金币页继续接下一条。
        // v11.32：结算后如果跳到广告落地页（endcard，例：小红书/京东推广页，「立即打开/立即查看」），
        // 旧版每轮循环都会再 done++（虚增到 7 个），且退出手段只有 ×，点不到就永远停在落地页 ——
        // 用户看到的「看完 7 个广告停在页面不动」就是这个。现在：结算只计一次，
        // 然后按「胶囊 × → 浮层关闭 → 返回一次（结算后按返回安全）」的顺序退出。
        int cap = c.adWatchSec + 25 < 90 ? 90 : c.adWatchSec + 25;
        Logs.add("[广告] 识别式看广告（每个最多 " + cap + " 秒）");
        long deadline = System.currentTimeMillis() + cap * 1000L;
        int done = 0;
        boolean sawAd = false;
        boolean extraStarted = false;
        boolean counted = false;          // v11.32：这一条广告的「已成功领取」只计一次
        int noAdReads = 0;               // v11.32：连续「还没看到任何广告信号」的读屏次数（暖机）
        int chestGone = 0;               // v11.40：宝箱视频页特征已消失的连续次数（视频播完收尾用）
        int chestSwipe = 0;              // v11.42：宝箱视频流循环计数（控制上滑频率 + 暖机）
        boolean wentEarn = false;        // v11.45：倒计时结束后是否已回过金币页（避免反复 enterEarn 空转）
        int chestWait = 0;               // v11.45：回金币页后等到账弹窗的次数（弹窗有延迟）
        while (System.currentTimeMillis() < deadline && running) {
            // v11.33：每个循环刷新心跳——旧版等一个广告要 45~90 秒不 mark()，
            // 看门狗 75 秒就误判「卡住」重开 App，把「看广告打卡」整轮掐死（用户报「看了几个就停」）。
            mark("看广告·等待结算/倒计时");
            String pill = adPillText();
            String t = pageTextN();
            if (pill.length() > 0 || isAdPage() || t.contains("后可领取")
                    || (chestVideo && chestVideoPage(t))) sawAd = true;
            if (!onTarget()) {
                Logs.add("[广告] 被拉到「" + shortPkg() + "」，先把快手拉回前台");
                if (!dismissOverlay(c, true)) { if (!guard(c)) return done; }
                if (!nap(900)) return done;
                continue;
            }
            // ① 广告看完了：先点左上角那个 × 结算；退不出去再按返回（结算后按返回不再丢金币）
            if (pill.contains("已成功领取") || pill.contains("已领取") || pill.contains("领取成功")
                    || pill.contains("金币已到账")) {
                if (!counted) {
                    counted = true;
                    done++;
                    Logs.add("[广告] 第 " + done + " 个完成（" + pill + "），点左上角 × 结算");
                }
                if (!tapAdExitIcon()) {
                    if (!closePopupSmart()) {
                        // v11.32：落地页（endcard）没有可点的关闭控件——结算已完成，按一次返回退出
                        Logs.add("[广告] 结算已完成但页面退不出去，按一次返回离开落地页");
                        backOnce();
                        if (!nap(1400)) return done;
                        invalidate();
                        continue;
                    }
                }
                if (!nap(1500)) return done;
                invalidate();
                if (adPillText().length() == 0 && !isAdPage()) break;   // 已离开广告页
                continue;
            }
            // v11.42 宝箱「看视频领更多」：跳到视频流，右侧宝箱有 00:XX 倒计时，
            //   · 光停着不计时，必须上滑刷视频倒计时才走；
            //   · 倒计时到 00:00 后回金币页，会自动弹「看视频奖励已到账」。
            // 另一种是独立激励视频（页文字含「免流量观看中」），倒计时自己走，播完出领取按钮。
            if (chestVideo) {
                chestSwipe++;
                // ① 到账弹窗：刷视频完成回金币页后自动弹出 → 成功
                if (t.contains("奖励已到账") || t.contains("已到账")) {
                    if (!counted) { counted = true; done++; Logs.add("[宝箱视频] 看视频奖励已到账 ✓（第 " + done + " 个）"); }
                    closeChestPopup(c);
                    if (!nap(1500)) return done;
                    break;
                }
                // ② 独立激励视频的结算按钮
                AccessibilityNodeInfo claim = findInTarget(new String[]{"领取奖励", "开心收下", "立即领取"});
                if (claim != null) {
                    if (!counted) { counted = true; done++; Logs.add("[宝箱视频] 点「" + trim(NodeUtil.txt(claim)) + "」结算（第 " + done + " 个）"); }
                    tapNode(claim);
                    if (!nap(1800)) return done;
                    invalidate();
                    break;
                }
                boolean inVideo = chestVideoPage(t);
                if (inVideo) {
                    sawAd = true;
                    chestGone = 0;
                    if (t.contains("免流量观看中")) {
                        // 独立激励视频：倒计时自己走，只等不点
                        if (!nap(1200)) return done;
                        continue;
                    }
                    // 视频流刷视频任务：每 4 次循环（约 6 秒）上滑一次，让宝箱倒计时走
                    if (chestSwipe % 4 == 0) {
                        Logs.add("[宝箱视频] 视频流上滑刷视频（第 " + (chestSwipe / 4) + " 次），让宝箱倒计时走");
                        swipeUp();
                    }
                    if (!nap(1500)) return done;
                    continue;
                }
                // ③ 无视频特征：前 6 次（约 9 秒）是暖机，等视频流加载；之后连续消失 → 倒计时结束，回金币页领到账
                if (chestSwipe < 6) {
                    if (!nap(1500)) return done;
                    continue;
                }
                chestGone++;
                if (chestGone >= 2) {
                    if (!wentEarn) {
                        // 倒计时结束：只回一次金币页（到账弹窗有延迟，回来后原地等，不反复 enterEarn 空转）
                        Logs.add("[宝箱视频] 宝箱倒计时已结束，回金币页领到账");
                        enterEarn(c);
                        wentEarn = true;
                        chestGone = 0;
                        // 给到账弹窗 3 秒弹出时间
                        if (!nap(3000)) return done;
                        invalidate();
                    } else {
                        // 已在金币页，原地等到账弹窗，最多 ~36 秒；到了下一轮 ① 会处理
                        chestWait++;
                        if (chestWait >= 12) {
                            // v11.46：不再干等 18 秒；交给调用方回任务页重新点宝箱，触发到账领取
                            Logs.add("[宝箱视频] 回金币页没等到账弹窗，改回宝箱位置点一次");
                            break;
                        }
                    }
                }
                if (!nap(1500)) return done;
                continue;
            }
            // ② 倒计时中：只等，不点任何东西（宝箱视频的 00:XX 倒计时也只等不点）
            if (pill.contains("后可领取") || pill.contains("秒后可") || t.contains("后可关闭") || t.contains("广告还剩")
                    || (chestVideo && chestVideoPage(t))) {
                if (!nap(700)) return done;
                continue;
            }
            // ③ 浮层：广告还没看完（还有倒计时）就点「继续观看」回到广告；已经看完/没倒计时就关掉
            if (t.contains("继续观看") || t.contains("再看") || t.contains("别走") || t.contains("上滑1个")) {
                // 「再看24秒可得171金币」是直播广告的倒计时，只等不点（点了就丢金币）
                if (t.contains("秒可得") || t.contains("秒后可领")) {
                    if (!nap(800)) return done;
                    continue;
                }
                // 「再看1个 最高领3000金币 + 领取奖励」：点它就开始下一条广告（金币到手才走）
                if (!extraStarted) {
                    AccessibilityNodeInfo next = findNextAdButton();
                    if (next != null) {
                        extraStarted = true;
                        counted = false;      // 新的一条广告开始了，结算计数复位
                        Logs.add("[广告] 浮层「" + trim(NodeUtil.txt(next)) + "」→ 接着看下一条");
                        tapNode(next);
                        deadline = Math.max(deadline, System.currentTimeMillis() + cap * 1000L);
                        if (!nap(1600)) return done;
                        continue;
                    }
                }
                Logs.add("[广告] 关掉结算浮层");
                closePopupSmart();
                if (!nap(1000)) return done;
                continue;
            }
            // ④ 胶囊没了也不是广告页——先别急着判失败。点了入口按钮后广告页要几秒才加载出来，
            //    v11.32 实测：第一次读屏还停在金币页时直接 break，会判成「没拿到奖励」白丢一条广告。
            //    v11.34：小米（Android 16）实测广告页加载更慢，暖机从 3 轮放宽到 5 轮、间隔 1.5 秒（约 15 秒），
            //    连续 5 次读屏都没有任何广告信号，才认定这条没有广告，本轮结束。
            if (pill.length() == 0 && !isAdPage() && t.indexOf("后可领取") < 0 && t.indexOf("秒可得") < 0) {
                if (!sawAd) {
                    noAdReads++;
                    // v11.40：宝箱「看视频领更多」是激励视频，加载+播完要 15~30 秒，
                    // 广告探测的 5 次（~7.5 秒）就判负会把视频中途掐掉、金币白丢。
                    // 宝箱场景放宽到 20 次（~30 秒）暖机，让视频播完出现「已成功领取」结算。
                    int warmLimit = chestVideo ? 20 : 5;
                    if (noAdReads < warmLimit) {
                        if (chestVideo) {
                            // 宝箱视频页特征未知，把当前页文字打到日志，事后分析它到底有没有倒计时/结算按钮
                            Logs.add("[宝箱视频] 等结算（第 " + noAdReads + " 次）| 页文字：" + t.substring(0, Math.min(t.length(), 180)));
                        } else {
                            Logs.add("[广告] 广告页还没加载出来，等它（第 " + noAdReads + " 次）");
                        }
                        if (!nap(1500)) return done;
                        continue;
                    }
                    Logs.add(chestVideo
                            ? "[宝箱视频] 等了 30 秒仍无结算信号，放弃这条"
                            : "[广告] 等了几秒还没有任何广告信号，这条没有广告，本轮结束");
                }
                // 已经回到金币页/视频流，本轮结束
                break;
            }
            if (!nap(700)) return done;
        }
        // 兜底：确认奖励已领却没离开广告页，点节点 ×（不按返回）
        for (int k = 0; k < 3 && running; k++) {
            if (!onTarget()) break;
            if (adPillText().length() == 0) break;
            if (!tapAdExitIcon()) break;
            if (!nap(1200)) break;
        }
        return done;
    }

    /** 读广告页左上角倒计时胶囊的文字（节点 id: video_countdown），读不到返回空串 */
    private String adPillText() {
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String id = NodeUtil.id(n);
            if (id.length() == 0) continue;
            if (!id.endsWith(":id/video_countdown") && !id.contains("video_countdown")) continue;
            if (id.contains("container") || id.contains("end_icon")) continue;
            String t = NodeUtil.txt(n);
            if (t.length() > 0) return t;
        }
        return "";
    }

    /** 广告浮层上「继续看 / 领取奖励」这类按钮（点了就进入下一条广告，属于赚金币动作） */
    private AccessibilityNodeInfo findNextAdButton() {
        String[] ok = {"领取奖励", "立即领取", "继续观看", "继续播放", "再看看", "看下一个", "换一个广告", "立即观看",
                // v11.32：「确认要离开吗」弹窗里的「去看广告」是真给金币（错2 视频里这页值 1600 金币），
                // 金币导向就是点它进广告流程，而不是点「离开」把金币放弃。
                "去看广告", "看广告得金币", "看广告领金币"};
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            String t = NodeUtil.txt(n);
            if (t.length() == 0 || t.length() > 7) continue;
            if (!NodeUtil.containsAny(t, ok)) continue;
            if (isDanger(t)) continue;
            return n;
        }
        return null;
    }

    /** 点广告左上角「领取/退出」那个 ×（节点 id 含 video_countdown_end_icon），用节点 bounds，跨分辨率不偏。 */
    private boolean tapAdExitIcon() {
        try {
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n)) continue;
                String id = NodeUtil.id(n);
                if (id.length() > 0 && id.contains("video_countdown_end_icon")) {
                    Rect r = NodeUtil.rect(n);
                    Logs.add("[广告] 点左上角 × 结算（" + r.centerX() + "," + r.centerY() + "）");
                    tapAt(r.centerX(), r.centerY());
                    invalidate();
                    return true;
                }
            }
            // 没拿到 id：点倒计时胶囊容器的右端（节点相对，跨分辨率）
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n)) continue;
                String id = NodeUtil.id(n);
                if (id.length() > 0 && id.contains("countdown_info_container")) {
                    Rect r = NodeUtil.rect(n);
                    tapAt(r.right - Math.max(24, r.height() / 2), r.centerY());
                    invalidate();
                    return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** 关掉「再看1个 / 继续观看」这类浮层：优先点 close_view / 结束图标 / 关闭节点（节点定位，不用固定坐标）。 */
    private boolean closePopupSmart() {
        try {
            for (AccessibilityNodeInfo n : nodes()) {
                if (!NodeUtil.onScreen(n)) continue;
                String id = NodeUtil.id(n);
                if (id.length() > 0 && (id.contains("close_view") || id.contains("video_countdown_end_icon") || id.endsWith(":id/close") || id.contains(":id/dialog_close"))) {
                    // 弹窗可能挂在广告 SDK 自己的窗口里（包名不是快手），这里直接用节点中心点，
                    // 仍然是「跟节点走」，跨分辨率不会偏，也不会被包名守卫拦掉。
                    Rect r = NodeUtil.rect(n);
                    Logs.add("[广告] 点浮层关闭「" + id + "」");
                    tapAt(r.centerX(), r.centerY());
                    invalidate();
                    nap(900);
                    return true;
                }
            }
            AccessibilityNodeInfo x = findClose();
            if (x != null) { tapCloseNode(x); nap(900); return true; }
        } catch (Throwable ignored) { }
        return false;
    }

    // ================= 刷视频 =================

    private void doFeed(Cfg c) {
        if (c.swipes <= 0) { Logs.add("[视频] 条数设成 0，跳过"); return; }
        if (!guard(c)) return;
        // 先退出搜索页 / 金币页，回到 feed
        for (int i = 0; i < 3 && running; i++) {
            String t = pageTextN();
            boolean search = NodeUtil.containsAny(t, SEARCH_MARK);
            if (search || earnStrict()) {
                Logs.add(search ? "[视频] 先退出搜索页" : "[视频] 先退出金币页");
                // v8.3：点底栏「首页」回 feed，绝不按返回（按返回会退出快手，vivo 后台起不来就死在这里）
                if (!tapHomeTab()) {
                    Logs.add("[视频] 没找到底栏首页，直接用首页 Activity");
                    openApp(c);
                }
                if (!nap(1600)) return;
            } else break;
        }
        if (!guard(c)) return;
        // v10.1：美团这类「打开是首页」的 App，得先点底栏「视频」进视频流，否则刷的是首页
        if (!enterFeed(c)) return;
        if (!guard(c)) return;
        Logs.add("[视频] 开始刷 " + c.swipes + " 条，每条停留 " + c.watchMin + "~" + c.watchMax + " 秒（随机）");
        int done = 0;            // 真正刷过的条数
        int sameFix = 0;         // 连续「这一屏不是视频流」的次数
        int still = 0;           // 连续「滑了但画面没变」的次数
        int soft = 0;            // v11.3：连续「读不到/认不出」的次数——不再交人工，按视频流继续刷
        int overlayTry = 0;      // v11.3：浮层（广告/系统/领奖）连关计数
        int searchBack = 0;      // v11.3：从搜索页退回计数
        int buyBack = 0;         // v11.32：从购买页返回的计数
        int liveEsc = 0;         // v11.34：从直播间退出的计数
        int watchMs = c.watchMin * 1000;
        Logs.add("[视频] 停留时长：每条在 " + c.watchMin + "~" + c.watchMax + " 秒之间随机");
        while (running && done < c.swipes) {
            mark("刷视频 " + (done + 1) + "/" + c.swipes);
            if (!guard(c)) return;

            // ---------- ① 先看这一屏是什么（读屏本身就要 2~3 秒，所以计时从这里开始） ----------
            long t0 = SystemClock.elapsedRealtime();
            int st = classify();
            if (st != P_FEED) {
                // v11.3：用户要的是「像例子.mp4 那样一路顺畅」——弹窗就关，搜索/金币/活动页就退回去，
                // 快手自绘视频流读不到字就当视频流继续刷。v11.2 的「连发 3 次交人工并停止」会让快手
                // 停在大量页面上不动，与用户目标冲突，这里整体改成「恢复 + 继续」。
                // 仍然绝不点 DANGER（支付 / 下载 / 借款 / 授权）类按钮。
                if (!onTarget()) {
                    Logs.add("[识别] 已经不在目标 App，先拉回来继续");
                    if (!guard(c)) return;
                    if (!nap(800)) return;
                    invalidate();
                    continue;
                }
                if (isSearchPage()) {
                    searchBack++;
                    Logs.add("[识别] 搜索页，点底栏「首页」退出去（第 " + searchBack + " 次）");
                    if (!tapHomeTab()) {
                        Logs.add("[识别] 底栏首页没点到，按一次返回");
                        backOnce();
                    }
                    if (!nap(1400)) return;
                    invalidate();
                    if (searchBack >= 5) {
                        Logs.add("[识别] 一直卡在搜索页，重新打开 " + c.appName());
                        openApp(c);
                        searchBack = 0;
                    }
                    continue;
                }
                if (st == P_BLANK || st == P_LOADING || st == P_UNKNOWN) {
                    soft++;
                    if (st == P_LOADING || lastReadStale) {
                        Logs.add("[识别] 读屏过期/加载中（第 " + soft + " 次），等待新画面，不盲滑");
                        if (soft >= 3) {
                            Logs.add("[识别] 连续读不到新画面，点首页或按一次返回恢复");
                            if (!tapHomeTab()) backOnce();
                            soft = 0;
                            if (!nap(1400)) return;
                        } else if (!nap(1200)) return;
                        invalidate();
                        continue;
                    }
                    Logs.add("[识别] " + pageName(st) + "（第 " + soft + " 次，按视频流继续刷，不停）");
                    if (soft == 3) closePopups();
                    if (soft >= 6) {
                        Logs.add("[识别] 连续 6 次认不出页面，点首页或按一次返回恢复");
                        if (!tapHomeTab()) backOnce();
                        soft = 0;
                        if (!nap(1600)) return;
                        invalidate();
                        continue;
                    }
                    long lft = watchMs - (SystemClock.elapsedRealtime() - t0);
                    if (lft > 300 && !dwell(lft)) return;
                    if (guard(c)) {
                        swipeFeed();
                        if (!nap(800)) return;
                        invalidate();
                    }
                    done++;
                    mark("刷视频 " + done + "/" + c.swipes);
                    Logs.add("[视频] " + done + "/" + c.swipes + "（这一屏读不到，按视频流算）");
                    continue;
                }
                if (st == P_BUY) {
                    // v11.32：购买/收银台页——用户的硬性要求：绝不点、绝不滑，立刻返回退出。
                    buyBack++;
                    Logs.add("[拦截] 购买/商品页，绝不点任何按钮，按返回退出（第 " + buyBack + " 次）");
                    backOnce();
                    if (!nap(1500)) return;
                    invalidate();
                    if (buyBack >= 3) {
                        Logs.add("[拦截] 返回退不出购买页，直接重开 " + c.appName());
                        openApp(c);
                        buyBack = 0;
                    }
                    continue;
                }
                if (st == P_AD || st == P_SYSTEM || st == P_REWARD) {
                    overlayTry++;
                    Logs.add("[识别] " + pageName(st) + "，关掉继续（第 " + overlayTry + " 次）");
                    dismissOverlay(c, true);
                    if (!nap(1000)) return;
                    invalidate();
                    if (overlayTry >= 5) {
                        Logs.add("[识别] 这个浮层关不掉，先点底栏「首页」绕开");
                        if (!tapHomeTab()) forceSwipe();
                        overlayTry = 0;
                    }
                    continue;
                }
                sameFix++;
                Logs.add("[识别] " + pageName(st) + "（连着第 " + sameFix + " 次）");
                // v11.1：判成「首页」但底栏根本读不到「视频」入口时，多半是视频流的字幕里
                // 带了「美食/团购」这类词（用户 1.mp4 就是这样），别再重开 App 打转，
                // 直接按视频流刷 —— 刷不动后面还有 forceSwipe 兜着。
                if (st == P_HOME && sameFix >= 3) {
                    Logs.add("[识别] 一直判成首页但找不到「视频」入口，不再纠结，直接按视频流刷");
                    sameFix = 0;
                } else if (sameFix == 6) {
                    Logs.add("[识别] 连着 6 次都不是视频流，直接重新打开 " + c.appName());
                    openApp(c);
                } else if (sameFix >= 10) {
                    Logs.add("[识别] 一直没回到视频流，重开 App 后继续刷（不再静默停止）");
                    openApp(c);
                    sameFix = 0;
                } else {
                    fixPage(st, c);
                }
                if (!nap(700)) return;
                continue;
            }
            sameFix = 0;
            soft = 0;
            overlayTry = 0;
            searchBack = 0;
            buyBack = 0;
            liveEsc = 0;

            // ---------- v11.33/v11.34：直播不进不停留（华为抖音实测：划屏老点进直播间）----------
            // 深直播页（已在直播间里）：按一次返回退出，3 次退不出重开 App；
            // 直播预览卡（还没进）：不停留直接划走。
            String liveT = pageTextN();
            boolean deepLive = hits(liveT, LIVE_MARK) >= 2 || liveT.contains("直播间")
                    || liveT.contains("说点什么");
            if (deepLive) {
                liveEsc++;
                Logs.add("[视频] 在直播间，按一次返回退出（第 " + liveEsc + " 次）");
                backOnce();
                if (!nap(1200)) return;
                invalidate();
                if (liveEsc >= 3) {
                    Logs.add("[视频] 直播退不出，重开 " + c.appName());
                    openApp(c);
                    liveEsc = 0;
                }
                continue;
            }
            if (hits(liveT, LIVE_MARK) >= 1 || liveT.contains("点击进入直播间")) {
                Logs.add("[视频] 是直播，不停留直接划走");
                swipeFeed();
                if (!nap(800)) return;
                invalidate();
                done++;
                mark("刷视频 " + done + "/" + c.swipes);
                continue;
            }

            // ---------- ② 停留：这一条在 [watchMin, watchMax] 秒里随机 ----------
            // 读屏那几秒也算在里面，所以设置的范围就是真实的停留范围。
            watchMs = (c.watchMin + RND.nextInt(Math.max(1, c.watchMax - c.watchMin + 1))) * 1000;
            String sig = pageSig();
            long left = watchMs - (SystemClock.elapsedRealtime() - t0);
            if (left > 300 && !dwell(left)) return;

            // ---------- ③ 滑 ----------
            if (!guard(c)) return;
            swipeFeed();
            if (!nap(800)) return;
            invalidate();

            // ---------- ④ 判断「真划动了吗」：直接比较本次滑动前后 ----------
            // 缓存已在滑动后失效；只有本次两份新鲜签名都非空且相同，才判定没划动。
            String afterSig = pageSig();
            boolean sameAfter = !lastReadStale && sig.length() > 0 && afterSig.length() > 0 && sig.equals(afterSig);
            if (sameAfter) {
                still++;
                Logs.add("[视频] 本次滑动前后画面没变化（第 " + still + " 次）");
                if (still >= 2) {
                    Logs.add("[视频] 连着滑不动，换一记更长的滑动重试");
                    forceSwipe();
                    still = 0;
                    if (!nap(900)) return;
                    invalidate();
                }
            } else still = 0;

            done++;
            mark("刷视频 " + done + "/" + c.swipes);
            long cost = SystemClock.elapsedRealtime() - t0;
            Logs.add("[视频] " + done + "/" + c.swipes + (cost > watchMs + 1500 ? "（本条用了 " + (cost / 1000) + " 秒）" : ""));
        }        if (running) Logs.add("[视频] 完成 " + done + " 条");
    }

    // ================= v11.0 页面状态识别 =================

    /** 当前这一屏是什么 */
    static final int P_FEED = 0;      // 竖向视频流：正常刷
    static final int P_HOME = 1;      // App 首页（美团外卖首页那种）
    static final int P_AD = 2;        // 广告 / 领奖浮层（盖在视频上或整屏）
    static final int P_DETAIL = 3;    // 商品详情 / 店铺 / 短剧 / 直播间
    static final int P_TASK = 4;      // 金币任务页
    static final int P_BLANK = 5;     // 读不到内容（确认空白）
    // v11.2 审计修复：识别失败要有「中性出口」，绝不能默认成视频流继续刷/操作。
    static final int P_UNKNOWN = 6;   // 认不出是什么页（兜底，证据不足，需人工）
    static final int P_LOADING = 7;   // 加载中 / 读屏超时拿到的可能是过期画面
    static final int P_SYSTEM = 8;    // 系统级弹窗（权限/更新/无网等）
    static final int P_REWARD = 9;    // 签到/领奖/补贴/活动浮层（按规则须交人工，不自动领）
    static final int P_BUY = 10;      // v11.32 购买/收银台页：绝不点任何按钮，一律返回退出

    private static String pageName(int st) {
        switch (st) {
            case P_FEED: return "视频流";
            case P_HOME: return "首页";
            case P_AD: return "广告页";
            case P_DETAIL: return "详情页";
            case P_TASK: return "金币任务页";
            case P_UNKNOWN: return "未识别页";
            case P_LOADING: return "加载中/读屏超时";
            case P_SYSTEM: return "系统弹窗";
            case P_REWARD: return "签到/领奖/活动页";
            case P_BUY: return "购买页";
            default: return "空白/读不到";
        }
    }

    /** 这一屏是否「证据不足、须交人工」——加载/未识别/系统弹窗/领奖活动都算。
     *  注意：纯广告 P_AD 沿用原有「关浮层回视频流」逻辑，不在此列；
     *  签到/领奖/补贴归入 P_REWARD，按规则交人工。 */
    private static boolean needsUser(int st) {
        return st == P_UNKNOWN || st == P_LOADING || st == P_SYSTEM || st == P_REWARD;
    }

    /**
     * 判断当前页面状态。顺序很关键：
     * 任务页要先判（它上面满是「广告/领取」，否则会一直被当成广告页来回点）；
     * 广告浮层排在首页/详情前面（它是盖在最上层的）。
     */
    private int classify() {
        String t = pageTextN();
        boolean stale = lastReadStale;
        if (t.length() == 0) {
            // 读不到内容：可能是自绘视频流切换中，也可能是读屏超时只拿回旧/空数据。
            // v11.2 审计修复：绝不因为「读不到」就回退成视频流继续刷/点 —— 那是误操作和卡死的源头。
            // 数据过期(超时) → P_LOADING；确认空屏 → P_BLANK；两者在 doFeed 都走「等待重看」中性出口。
            int st = stale ? P_LOADING : P_BLANK;
            if (st != lastSt) {
                Logs.add("[识别] 判定=" + pageName(st) + (stale ? "（读屏超时，画面已过期）" : "（空屏）"));
                lastSt = st; lastWhy = "";
            }
            return st;
        }
        int st;
        String why = "";
        // v11.2：系统弹窗 / 签到领奖活动页先判——它们盖在上层且绝不能误当视频流去点。
        String sysw = NodeUtil.firstHit(t, Cfg.SYSTEM_MARK);
        String rw = NodeUtil.firstHit(t, Cfg.REWARD_MARK);
        if (Cfg.hasTask(curKey) && earnStrict()) { st = P_TASK; why = "金币任务页"; }
        else if (sysw != null) { st = P_SYSTEM; why = "系统词「" + sysw + "」"; }
        else if (rw != null) { st = P_REWARD; why = "签到/领奖/活动词「" + rw + "」"; }
        else {
            String a = NodeUtil.firstHit(t, Cfg.AD_STRONG);
            if (a != null) { st = P_AD; why = "「" + a + "」"; }
            // v11.32：购买/收银台页排在详情页之前——用户明确要求「有购买界面的绝对不能点」，
            // 整页判定后唯一动作就是按返回，不尝试任何按钮（连关闭词都不点，防止误触旁边的购买按钮）。
            else if (NodeUtil.firstHit(t, Cfg.BUY_MARK) != null) { st = P_BUY; why = "购买词「" + NodeUtil.firstHit(t, Cfg.BUY_MARK) + "」"; }
            else if (Cfg.feedEntryOf(curKey) != null && homeScore(t) >= 2) {
                // 只有「打开是首页、要自己点视频」的 App（美团）才用首页词表判断；
                // 抖音/快手首页本身就是视频流，它顶栏也有「团购/商城/兰州」这些字，判了就会一直以为在首页
                st = P_HOME; why = "首页词×" + homeScore(t);
            }
            else if (hits(t, Cfg.FEED_POS) >= 2) {
                // 正向判定：这一屏同时有「首页/朋友/推荐/关注」这套 tab，那它就是视频流，
                // 不要因为某个词（抖音视频右上角的「全屏观看」、带小黄车的「已选」）就当成详情页
                st = P_FEED; why = "";
            }
            else {
                String ds = NodeUtil.firstHit(t, Cfg.DETAIL_STRONG);
                int dw = hits(t, Cfg.DETAIL_MARK);
                if (ds != null) { st = P_DETAIL; why = "「" + ds + "」"; }
                else if (dw >= 2) { st = P_DETAIL; why = "详情弱词×" + dw; }
                else { st = P_UNKNOWN; why = "无视频流/详情/广告正向特征"; }
            }
        }
        // v11.2：stale 传播——拿的是超时/旧缓存画面时，「看起来像视频流」不算数，
        // 降级为 P_LOADING（等待重看，不据此点击），避免基于过期画面误操作。
        if (stale && (st == P_FEED || st == P_REWARD)) { st = P_LOADING; why = "读屏超时/旧缓存，暂不信这一屏"; }
        // 只在判定变了的时候记一行，方便以后排查误判（不会刷屏）
        if (st != lastSt || (why.length() > 0 && !why.equals(lastWhy))) {
            if (st != P_FEED) Logs.add("[识别] 判定=" + pageName(st) + (why.length() > 0 ? "（命中 " + why + "）" : ""));
            lastSt = st; lastWhy = why;
        }
        return st;
    }

    private int lastSt = -1;
    private String lastWhy = "";

    /** 命中几个「首页专属词」——命中 2 个以上才敢当真 */
    private int homeScore(String t) { return hits(t, Cfg.HOME_MARK); }

    /** 一段页面文字里命中了词表里的几个词 */
    private int hits(String t, String[] words) {
        if (t == null || t.length() == 0) return 0;
        int n = 0;
        for (String w : words) if (w != null && w.length() > 0 && t.indexOf(w) >= 0) n++;
        return n;
    }

    /** 页面指纹：去掉数字和空白，用来判断「这一滑到底动没动」 */
    private String pageSig() {
        String t = pageTextN();
        if (t.length() == 0) return "";
        StringBuilder b = new StringBuilder();
        int n = 0;
        for (int i = 0; i < t.length() && n < 120; i++) {
            char ch = t.charAt(i);
            if (ch >= '0' && ch <= '9') continue;
            if (Character.isWhitespace(ch)) continue;
            b.append(ch);
            n++;
        }
        return b.toString();
    }

    /** 按墙上时间停留：中途暂停（你打开控制界面）的那段不算，保证「每条看 N 秒」是你在看的那 N 秒 */
    private boolean dwell(long ms) {
        long left = ms;
        while (left > 0) {
            if (!running) return false;
            long step = Math.min(left, 200);
            long t0 = SystemClock.elapsedRealtime();
            if (!nap(step)) return false;
            long used = SystemClock.elapsedRealtime() - t0;
            // nap 在被暂停时会原地转圈，这种情况下 used 远大于 step，不计入停留
            if (used <= step + 400) left -= used;
        }
        return running;
    }

    /** 刷视频用的滑动：跟手一点、距离够大，换台手机也不会「划不动」 */
    private void swipeFeed() {
        try {
            int x = W / 2 + RND.nextInt(80) - 40;
            int y1 = (int) (H * 0.42f);
            int y2 = (int) (H * 0.08f);
            swipeLine(x, y1, y2, 260);
        } catch (Throwable ignored) { }
    }

    /** 连滑两次都没动时的「重一点的滑」：更长、更慢，保证能翻页 */
    private void forceSwipe() {
        try {
            int x = W / 2;
            int y1 = (int) (H * 0.46f);
            int y2 = (int) (H * 0.06f);
            swipeLine(x, y1, y2, 420);
        } catch (Throwable ignored) { }
    }

    private void swipeLine(int x, int y1, int y2, long dur) {
        try {
            Path p = new Path();
            p.moveTo(x, y1);
            p.lineTo(x, y2);
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, dur));
            dispatchGesture(b.build(), null, MAIN);
        } catch (Throwable ignored) { }
    }

    /** 任意方向的滑动（翻页、抽屉用） */
    private void swipeLine(int x1, int y1, int x2, int y2, long dur) {
        try {
            Path p = new Path();
            p.moveTo(x1, y1);
            p.lineTo(x2, y2);
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, dur));
            dispatchGesture(b.build(), null, MAIN);
        } catch (Throwable ignored) { }
    }
    /** 把「不是视频流」的那一屏处理掉；返回 true = 处理过了 */
    private boolean fixPage(int st, Cfg c) {
        switch (st) {
            case P_AD:
                return dismissOverlay(c, true);
            case P_HOME:
                if (Cfg.feedEntryOf(c.appKey) == null) {
                    // 抖音/快手这类首页本身就是 feed，点底栏「首页」就够了
                    Logs.add("[识别] 在首页，点底栏「首页」回视频流");
                    tapHomeTab();
                    if (!nap(1400)) return true;
                    invalidate();
                    if (classify() == P_HOME) openApp(c);
                    return true;
                }
                Logs.add("[识别] 现在在首页，点底栏进视频区");
                return enterFeed(c);
            case P_TASK:
                Logs.add("[识别] 现在在金币页，回到视频流");
                if (tapHomeTab()) {
                    if (!nap(1400)) return true;
                    invalidate();
                    if (classify() == P_FEED) return true;
                }
                // 红包/任务中心这类是全屏页，底部没有「首页」tab，只能按一次返回
                Logs.add("[识别] 金币页没有底栏，按一次返回回视频流");
                backOnce();
                if (!nap(1400)) return true;
                invalidate();
                if (classify() != P_FEED) enterFeed(c);
                return true;
            case P_DETAIL:
                return backFromDetail(c);
            case P_BUY:
                // v11.32：购买页只按返回，绝不点任何按钮（连关闭词都不碰，防止误触购买按钮）
                Logs.add("[识别] 购买页，按一次返回退出");
                backOnce();
                if (!nap(1400)) return true;
                invalidate();
                if (classify() == P_BUY) {
                    Logs.add("[识别] 还在购买页，直接重开 " + c.appName());
                    openApp(c);
                }
                return true;
            case P_BLANK:
                if (!nap(1200)) return true;
                invalidate();
                return true;
            default:
                return false;
        }
    }

    /** 详情页 / 短剧页：按返回退回去 */
    private boolean backFromDetail(Cfg c) {
        if (!onTarget()) return false;
        Logs.add("[识别] 详情页，按返回");
        backOnce();
        if (!nap(1100)) return true;
        invalidate();
        int st = classify();
        if (st == P_DETAIL) {
            Logs.add("[识别] 还在详情页，再按一次返回");
            backOnce();
            if (!nap(1100)) return true;
            invalidate();
            st = classify();
        }
        if (st == P_HOME) return enterFeed(c);
        if (st != P_FEED) {
            Logs.add("[识别] 退不出来，直接重开 " + c.appName());
            return openApp(c);
        }
        return true;
    }

    /**
     * 关掉广告 / 领奖浮层。
     * 顺序：明确的关闭词 → × 控件 → 屏幕四角盲点（只在确认是广告页时）→ 返回键。
     * 绝不点「立即下载 / 支付 / 领取权益」这类 DANGER 词。
     */
    private boolean dismissOverlay(Cfg c, boolean allowBlind) {
        if (!onTarget()) return false;
        invalidate();
        String t = pageTextN();
        if (t.length() == 0) { if (!nap(800)) return true; invalidate(); return false; }

        // 同一个弹窗反复关不掉就别死磕了，直接返回
        String sig = pageSig();
        if (sig.equals(overlaySig)) {
            overlayN++;
        } else { overlaySig = sig; overlayN = 0; }

        // 1) 明确的关闭类词
        for (String w : Cfg.AD_CLOSE_WORDS) {
            AccessibilityNodeInfo n = findExactN(w);
            if (n == null) continue;
            if (!NodeUtil.inPkg(n, target)) continue;
            String s = NodeUtil.txt(n);
            if (isDanger(s)) continue;
            if (s.indexOf("取消") >= 0 || s.indexOf("放弃") >= 0) continue;
            Logs.add("[广告] 点「" + trim(s) + "」");
            tapNode(n);
            if (!nap(1300)) return true;
            invalidate();
            return true;
        }

        // 2) 只有一个 × 的关闭控件
        AccessibilityNodeInfo x = findClose();
        if (x != null && NodeUtil.inPkg(x, target)) {
            Logs.add("[广告] 点右上角的 ×");
            tapCloseNode(x);
            if (!nap(1200)) return true;
            invalidate();
            return true;
        }

        // 3) 屏幕角上的 ×（很多广告的关闭是张图片，无障碍读不到文字）
        if (allowBlind && overlayN <= 4 && blindClose()) return true;

        // 4) 还是不行就按返回（v11.1：8 秒内只按一次，免得连按把 App 按退出）
        long nowB = System.currentTimeMillis();
        if (nowB - backAt < 8000L) return false;
        backAt = nowB;
        Logs.add("[广告] 找不到关闭按钮，按返回");
        backOnce();
        if (!nap(1000)) return true;
        invalidate();
        return true;
    }

    private String overlaySig = "";
    private int overlayN = 0;

    /** 盲点屏幕四角的关闭位（这是最后手段，只在确认是广告页时调用） */
    private long blindAt = 0L;
    private long backAt = 0L;

    private boolean blindClose() {
        int[][] pts = {
                {(int) (W * 0.94f), (int) (H * 0.045f)},
                {(int) (W * 0.055f), (int) (H * 0.045f)},
                {(int) (W * 0.94f), (int) (H * 0.085f)},
                {(int) (W * 0.055f), (int) (H * 0.085f)},
                // v11.0：奖励弹窗（「再看X秒可得N金币」）的 × 常在弹窗内容区右上角 / 广告页右上角，不在屏幕四角
                {(int) (W * 0.81f), (int) (H * 0.38f)},
                {(int) (W * 0.96f), (int) (H * 0.18f)},
                {(int) (W * 0.93f), (int) (H * 0.12f)},
        };
        long nowMs = System.currentTimeMillis();
        if (nowMs - blindAt < 12000L) return false;   // v11.1：5 秒内不重复盲点，避免连环乱点
        blindAt = nowMs;
        Logs.add("[广告] 试试点屏幕角上的 ×");
        for (int[] p : pts) {
            if (!running) return true;
            tapAt(p[0], p[1]);
            if (!nap(900)) return true;
            invalidate();
            if (!NodeUtil.containsAny(pageTextN(), Cfg.AD_STRONG)) return true;
        }
        invalidate();
        // v11.1：以前这里无条件 return true，调用方以为关掉了，于是每 2 秒再盲点一遍（日志刷屏）。
        return !NodeUtil.containsAny(pageTextN(), Cfg.AD_STRONG);
    }

    // ================= 基础动作 =================

    private AccessibilityNodeInfo root() {
        try { return getRootInActiveWindow(); } catch (Throwable t) { return null; }
    }

    // ===== v7.2 读屏快照缓存 =====
    // 无障碍每遍历一次都要跟目标 App 走 binder，页面重（直播间 / 长列表）时一次遍历能卡十几秒。
    // 这里把一次读屏的结果缓存 1.2 秒，同一轮判断全部复用，遍历次数降到原来的 1/5 左右。
    private long snapAt = 0L;
    private AccessibilityNodeInfo snapRoot = null;
    private java.util.List<AccessibilityNodeInfo> snapList = null;
    /** 快照可复用时长 / 视为「新鲜可点」的时长：按上一次读屏耗时自适应（重页面读得慢，就少读几次） */
    private long snapTtl = 4000L;
    private long snapFresh = 2500L;
    /** 上一次读屏耗时（毫秒），用于自适应 */
    private long lastReadMs = 0L;
    /** 读屏专用线程池：超时能放弃等待，不会再拖死引擎 */
    private final java.util.concurrent.ExecutorService POOL =
            java.util.concurrent.Executors.newCachedThreadPool();
    private volatile long stuckCount = 0L;
    private volatile long lastStuckAt = 0L;
    private java.util.List<AccessibilityNodeInfo> lastGood = null;
    // v11.2 审计修复：标记上一次 nodes() 返回的是不是「缓存/超时复用的旧画面」，
    // 供 classify() 判断数据是否可信（stale 时绝不能据此判成视频流去点）。
    private boolean lastReadStale = false;
    /** 引擎当前在哪一步（心跳用它判断有没有卡住），不碰任何无障碍接口 */
    private volatile String STEP = "待机";
    private volatile long STEP_AT = System.currentTimeMillis();
    /** 当前前台包名（由无障碍窗口事件维护，不读屏） */
    private volatile String CUR = "";
    /** v11.62u：当前窗口的 Activity 类名（快手广告页/浏览页靠它精准识别，比文字猜可靠） */
    private volatile String CUR_CLASS = "";
    /** v11.32：刚点的那行任务是不是「简单任务」（看喜番一分钟等需要看完视频才发奖的） */
    private volatile boolean lastSimple = false;
    /** v11.36：本次点的是喜番看剧任务（话题页要留在页面看视频，任务看完自动完成，没有领奖按钮） */
    private volatile boolean lastXifan = false;
    /** v11.36：本次点的是搜索任务（搜索页要点热搜词+提交，搜一次进度 +1） */
    private volatile boolean lastSearch = false;
    /** v11.37：本次点的是刷视频任务（打开刷视频，留在视频流看一段时间） */
    private volatile boolean lastFeedTask = false;
    /** v11.37：本次点的是领钱助手任务（去添加→桌面点快捷方式领金币→删组件） */
    private volatile boolean lastLingqian = false;
    /** v11.62：本次点的是站内浏览类任务（浏览内容/逛街/看短剧/同城视频）——
     *  这类任务以前被「非简单任务」全筛掉，列表里一半以上的金币都是它，等于白扫屏。 */
    private volatile boolean lastBrowse = false;
    /** v11.47：做完一个任务就要关掉的第三方 App（跳转任务的落地 App，不在后台常驻占资源）。
     *  用户原话：「做完跳转软件不会关闭软件导致做了很多任务软件一直在后台占用资源」。 */
    private final java.util.LinkedHashSet<String> foreignPkgs = new java.util.LinkedHashSet<String>();
    /** v11.48：只有「刚点了一个跳转任务」这段时间里出现的第三方 App 才记进 foreignPkgs，
     *  免得用户自己中途开的 App 也被当成任务落地 App 关掉。 */
    private volatile boolean expectJump = false;
    /** v11.57：刚点的这条任务要求看多久（从行文字「看1分钟/看30秒」解析，0=没写）。
     *  旧版喜番固定等 80 秒，任务写 1 分钟就是 60 秒 + 跳转/加载开销，经常没看满就拉回，任务不算完成。 */
    private volatile int lastTaskSec = 0;
    /** v11.57：本次任务循环里已经写过的「跳过」行——同一行每轮都刷一遍，日志全是重复噪音（用户看到的「多余操作」）。 */
    private final java.util.HashSet<String> skipLogged = new java.util.HashSet<String>();
    /** v11.57 诊断：本次运行里记过「前台切到」的包，每种只记一次 */
    private final java.util.HashSet<String> diagLogged = new java.util.HashSet<String>();
    /** v11.51：上一次全量扫「签到/睡前」的时间。每日任务扫一次就够，别每轮都翻 3~4 屏。 */
    private volatile long dailyStageAt = 0;
    /** v11.61：上次为「关弹窗」试过的页面文字，同一段只试一次（防在弹窗页上死循环） */
    private String popupWatchSig = "";
    /** v11.33：本轮运行的配置（closePopups 的金币导向分支要用它判断勾没勾广告） */
    private volatile Cfg runCfg = null;

    private void mark(String s) { STEP = s; STEP_AT = System.currentTimeMillis(); }

    private java.util.List<AccessibilityNodeInfo> nodes() {
        long now = System.currentTimeMillis();
        if (snapList != null && now - snapAt < snapTtl) {
            // 缓存命中：超过「新鲜期」就当作可能过期，让 classify 降低信任。
            lastReadStale = (now - snapAt > snapFresh);
            return snapList;
        }
        // 刚卡过一次就别马上再读：目标 App 主线程还在忙，连读只会连环超时
        if (lastStuckAt > 0 && now - lastStuckAt < 2500L) {
            lastReadStale = true;            // 返回的是旧画面/空，数据不可信
            if (lastGood != null) return lastGood;
            return new java.util.ArrayList<AccessibilityNodeInfo>();
        }

        // v9.0 关键修复：读屏放到独立线程里做，最多等 6 秒。
        // 目标 App 卡住时 binder 调用会一直不返回，以前整条引擎线程就冻在那里（「跑几下就不动」的根因）。
        final java.util.List<AccessibilityNodeInfo>[] box = new java.util.List[1];
        final int[] stat = new int[2];      // [0]=窗口数 [1]=节点数
        long t0 = System.currentTimeMillis();
        java.util.concurrent.Future<?> f = POOL.submit(new Runnable() {
            @Override public void run() {
                try {
                    java.util.List<AccessibilityNodeInfo> acc = new java.util.ArrayList<AccessibilityNodeInfo>();
                    int winN = 0;
                    AccessibilityNodeInfo act = null;
                    try { act = getRootInActiveWindow(); } catch (Throwable ignored) { }
                    if (act != null) {
                        java.util.List<AccessibilityNodeInfo> one = NodeUtil.collect(act);
                        if (one != null) acc.addAll(one);
                        winN++;
                    }
                    // v11.1：奖励弹窗（「再看X秒可得N金币 / 继续观看 / 换一个广告」）和广告页
                    // 常常是独立窗口，getRootInActiveWindow 只给最上面那一个窗口，
                    // 弹窗里的 × (close_view) 根本进不了视野 → 以前永远找不到关闭按钮。
                    // 这里把所有窗口的根节点都扫一遍（输入法窗口跳过，扫它纯浪费时间）。
                    try {
                        java.util.List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
                        if (ws != null) for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                            if (w == null) continue;
                            int wt = 0;
                            try { wt = w.getType(); } catch (Throwable ignored) { }
                            if (wt == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD) continue;
                            AccessibilityNodeInfo wr = null;
                            try { wr = w.getRoot(); } catch (Throwable ignored) { }
                            if (wr == null) continue;
                            if (act != null && wr.equals(act)) continue;
                            java.util.List<AccessibilityNodeInfo> more = NodeUtil.collect(wr);
                            if (more != null) acc.addAll(more);
                            winN++;
                        }
                    } catch (Throwable ignored) { }
                    box[0] = acc;
                    stat[0] = winN;
                    stat[1] = acc.size();
                } catch (Throwable ignored) { }
            }
        });
        try {
            f.get(12000L, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            f.cancel(true);
            stuckCount++;
            lastStuckAt = System.currentTimeMillis();
            Logs.add("[!] 读屏 12 秒没回来（第 " + stuckCount + " 次），这次先跳过，用上一次的画面继续");
            lastReadStale = true;            // 超时拿到的是旧画面，不可据此判定/点击
            snapTtl = 2000L; snapFresh = 0L;
            if (lastGood != null) return lastGood;
            return new java.util.ArrayList<AccessibilityNodeInfo>();
        }
        long dt = System.currentTimeMillis() - t0;
        lastReadMs = dt;
        if (dt > 1500L) Logs.add("[慢] 读一次屏用了 " + dt + " 毫秒（" + stat[0] + " 个窗口 / " + stat[1] + " 个节点）");
        java.util.List<AccessibilityNodeInfo> r = box[0];
        if (r == null) r = new java.util.ArrayList<AccessibilityNodeInfo>();
        snapList = r;
        snapAt = System.currentTimeMillis();
        lastGood = r;
        lastReadStale = false;               // 本次是新鲜读到的画面
        // 自适应：读得慢的页面（重任务中心）把缓存和新鲜期拉长，避免「读 9 秒、能用 2 秒」的抖动
        if (dt > 1500L) {
            snapTtl = Math.min(15000L, dt * 3);
            snapFresh = Math.min(10000L, Math.max(4000L, dt * 2));
        } else {
            snapTtl = 4000L;
            snapFresh = 2500L;
        }
        return r;
    }

    /** 让下一次判断重新读屏 */
    private void invalidate() { snapList = null; snapAt = 0L; snapRoot = null; }

    private java.util.List<AccessibilityNodeInfo> findAllN(String[] kws) {
        java.util.List<AccessibilityNodeInfo> out = new java.util.ArrayList<AccessibilityNodeInfo>();
        for (AccessibilityNodeInfo n : nodes()) {
            String t = NodeUtil.txt(n);
            if (t.length() == 0) continue;
            if (!NodeUtil.onScreen(n)) continue;
            if (NodeUtil.containsAny(t, kws)) out.add(n);
        }
        return out;
    }

    private String pageTextN() {
        StringBuilder sb = new StringBuilder();
        for (AccessibilityNodeInfo n : nodes()) {
            // 任务中心退回视频流后，后台窗口的节点可能仍留在 getWindows() 里。
            // 判页只能使用当前可见节点，否则“任务中心”旧文本会盖住真实视频流。
            if (!NodeUtil.onScreen(n)) continue;
            String t = NodeUtil.txt(n);
            if (t.length() > 0) sb.append(t).append('|');
            if (sb.length() > 4000) break;
        }
        return sb.toString();
    }

    private AccessibilityNodeInfo findExactN(String w) {
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            if (w.equals(NodeUtil.txt(n))) return n;
        }
        return null;
    }

    // v11.63b：同名的节点可能有多个 —— 侧边栏里也有「去赚钱」，取 Y 最大（最靠底）= 底栏那个真入口
    private AccessibilityNodeInfo findLowestExactN(String w) {
        AccessibilityNodeInfo best = null;
        float bestY = -1;
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            if (!w.equals(NodeUtil.txt(n))) continue;
            float y = NodeUtil.rect(n).centerY();
            if (y > bestY) {
                bestY = y;
                best = n;
            }
        }
        return best;
    }

    private String curPkg() {
        // v9.0：优先用窗口事件记下来的包名（不读屏，绝不会卡）；没有历史时再退回读屏
        String c = CUR;
        if (c != null && c.length() > 0) return c;
        AccessibilityNodeInfo r = root();
        if (r == null) return "";
        CharSequence p = r.getPackageName();
        return p == null ? "" : p.toString();
    }

    private boolean isDanger(String t) {
        return NodeUtil.containsAny(t, Cfg.DANGER) || NodeUtil.containsAny(t, NEVER);
    }

    /** 只有真正的关闭控件才算（避免把 base64 里的大写 X 当关闭按钮） */
    private static boolean isCloseText(String t) {
        if (t == null) return false;
        t = t.trim();
        if (t.length() == 0) return false;
        if (t.length() <= 3) {
            if (t.equals("×") || t.equals("✕") || t.equals("X") || t.equals("x") || t.equals("╳")) return true;
        }
        if (t.length() > 12) return false;
        String low = t.toLowerCase();
        if (low.contains("close") || low.contains("dismiss") || low.contains("exit")) return true;   // close_view / close_btn
        if (t.contains("关闭")) return true;
        if (t.equals("跳过") || t.equals("跳过广告") || t.equals("跳过此广告")) return true;
        if (t.contains("知道了")) return true;
        return false;
    }

    private AccessibilityNodeInfo findClose() {
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.onScreen(n)) continue;
            CharSequence np = n.getPackageName();
            if (np != null && np.toString().equals(getPackageName())) continue;   // 广告弹窗常挂在别的包/单独窗口里，不能只看目标包
            String t = NodeUtil.txt(n);
            boolean byId = false;
            if (!isCloseText(t)) {
                // v11.61：很多弹窗的关闭键只有 id（close_view / iv_close / dialog_dismiss），文字是空的，
                // 旧逻辑直接跳过 → 弹窗卡在屏幕上没人关（用户报的「弹窗经常卡住不会识别」）。
                String id = NodeUtil.id(n);
                if (id.length() == 0) continue;
                String low = id.toLowerCase();
                if (!(low.contains("close") || low.contains("dismiss"))) continue;
                if (low.contains("shop") || low.contains("dialog_container")) continue;
                byId = true;
            }
            if (!byId && isDanger(t)) continue;
            if (!byId && NodeUtil.containsAny(t, new String[]{"详情", "下载", "安装", "立即"})) continue;
            Rect r = NodeUtil.rect(n);
            if (r.width() <= 0 || r.height() <= 0) continue;
            return n;
        }
        return null;
    }

    /**
     * v11.1：奖励/补贴弹窗上「领取X金币」这种按钮是真给金币的，先点它再关弹窗。
     * 只认同时含「领取」和「金币」的短文字，绝不含「取消 / 放弃」。
     */
    private boolean claimReward() {
        for (AccessibilityNodeInfo n : nodes()) {
            if (!NodeUtil.inPkg(n, target)) continue;
            String s = NodeUtil.txt(n);
            if (s.length() == 0 || s.length() > 16) continue;
            if (s.indexOf("领取") < 0 || s.indexOf("金币") < 0) continue;
            if (s.indexOf("取消") >= 0 || s.indexOf("放弃") >= 0) continue;
            if (isDanger(s)) continue;
            if (!NodeUtil.onScreen(n)) continue;
            Logs.add("[弹窗] 领奖励：" + trim(s));
            tapNode(n);
            return true;
        }
        return false;
    }

    private boolean isAdPage() {
        String t = pageTextN();
        if (t.length() == 0) return false;
        if (earnStrict()) return false;                 // 金币任务页上出现「领取奖励」不算广告
        // v11.1：这里只认「真广告」的硬信号。原来带了「再看」，结果快手金币任务页上
        // 「再看视频再赚」这类文案把任务页判成广告，于是插播等待 + 盲点乱按（用户 2.mp4 里那 30 秒）。
        if (NodeUtil.containsAny(t, new String[]{"跳过广告", "关闭广告", "秒后可关闭",
                "继续观看", "换一个广告", "后可领取", "了解详情", "点击了解更多"})) return true;
        // 快手激励广告播完后的下载落地页：没有“跳过广告”，只有重播和下载信息。
        if (t.contains("点击重播") && NodeUtil.containsAny(t,
                new String[]{"立即下载", "点击下载", "版本", "权限"})) return true;
        return false;
    }

    /** 只在目标 App 里找按钮 */
    private AccessibilityNodeInfo findInTarget(String[] kws) {
        List<AccessibilityNodeInfo> list = findAllN(kws);
        for (AccessibilityNodeInfo n : list) {
            if (NodeUtil.inPkg(n, target)) return n;
        }
        return null;
    }

    private AccessibilityNodeInfo findInTargetExact(String[] kws) {
        for (String w : kws) {
            AccessibilityNodeInfo n = findExactN(w);
            if (n != null && NodeUtil.inPkg(n, target)) return n;
        }
        return null;
    }

    /** v11.61：关弹窗专用点击——弹窗常挂在广告 SDK／系统窗口里（包名不是快手），
     *  tapNode 的「只点目标 App」守卫会把这些 × 全拒掉，弹窗就永远关不掉（用户报的「弹窗卡住」）。
     *  这里只放行「关闭控件」这一类节点，危险词仍然拦。 */
    private void tapCloseNode(AccessibilityNodeInfo n) {
        if (n == null) return;
        if (!NodeUtil.onScreen(n)) return;
        if (isDanger(NodeUtil.txt(n))) { Logs.add("[弹窗] 危险文本，不点"); return; }
        int x = NodeUtil.cx(n), y = NodeUtil.cy(n);
        if (x <= 0 || y <= 0) return;
        tapAt(x, y);
        invalidate();
    }

    /** v11.64：宝箱徽章是拆开的文字节点（「点击」「领」「N」），点它自己的中心可能落在字的缝里。
     *  往上找一层可点的父容器，点容器中心；找不到就退回点节点中心。 */
    private void tapChestNode(AccessibilityNodeInfo n) {
        if (n == null) return;
        try {
            AccessibilityNodeInfo cur = n;
            for (int i = 0; i < 4 && cur != null; i++) {
                if (cur.isClickable()) {
                    Rect r = NodeUtil.rect(cur);
                    if (r.width() > 0 && r.height() > 0
                            && r.centerX() > 0 && r.centerY() > 0
                            && r.centerX() < W && r.centerY() < H) {
                        tapAt(r.centerX(), r.centerY());
                        invalidate();
                        return;
                    }
                }
                AccessibilityNodeInfo p = cur.getParent();
                if (p == null) break;
                cur = p;
            }
        } catch (Throwable ignored) { }
        tapAt(NodeUtil.cx(n), NodeUtil.cy(n));
        invalidate();
    }

    private void tapNode(AccessibilityNodeInfo n) {
        if (n == null) return;
        if (lastReadStale) { Logs.add("[守卫] 画面已过期，不点旧节点"); invalidate(); return; }
        if (!NodeUtil.onScreen(n)) { Logs.add("[守卫] 按钮不在当前屏幕内，不点"); return; }
        if (!NodeUtil.inPkg(n, target)) { Logs.add("[守卫] 不是目标 App 的按钮，不点"); return; }
        if (!onTarget()) { Logs.add("[守卫] 前台已变，先不点"); return; }
        if (isDanger(NodeUtil.txt(n))) { Logs.add("[守卫] 危险按钮，不点"); return; }
        // v7.2：不再用 performAction(ACTION_CLICK) —— 它是同步调用，目标 App 卡住时会把引擎一起挂死；
        // 改成按坐标发手势，异步返回，卡不住。
        int x = NodeUtil.cx(n), y = NodeUtil.cy(n);
        if (x <= 0 || y <= 0) return;
        tapAt(x, y);
        invalidate();   // 点完页面会变，下一次判定必须重新读屏，不能拿旧快照
    }

    /** v11.54：搜索框回车提交（keyevent 66），不依赖 WebView 暴露「搜索」按钮 */
    private void pressEnter() {
        try { Runtime.getRuntime().exec(new String[]{"sh", "-c", "input keyevent 66"}); } catch (Throwable ignored) { }
    }

    private void tapAt(int x, int y) {
        try {
            Path p = new Path();
            p.moveTo(x, y);
            p.lineTo(x + 1, y + 1);
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, 60));
            dispatchGesture(b.build(), null, MAIN);
        } catch (Throwable ignored) { }
    }

    private void swipeUp() {
        if (!onTarget()) return;
        try {
            int x = W / 2 + RND.nextInt(60) - 30;
            Path p = new Path();
            p.moveTo(x, H * 0.78f);
            p.lineTo(x, H * 0.28f);
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, 260));
            dispatchGesture(b.build(), null, MAIN);
        } catch (Throwable ignored) { }
    }

    private void scrollDown() {
        if (!onTarget()) return;
        try {
            int x = W / 2;
            Path p = new Path();
            p.moveTo(x, H * 0.70f);
            p.lineTo(x, H * 0.34f);
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, 320));
            dispatchGesture(b.build(), null, MAIN);
        } catch (Throwable ignored) { }
    }

    private void scrollUp() {
        if (!onTarget()) return;
        try {
            int x = W / 2;
            Path p = new Path();
            p.moveTo(x, H * 0.34f);
            p.lineTo(x, H * 0.66f);
            GestureDescription.Builder b = new GestureDescription.Builder();
            b.addStroke(new GestureDescription.StrokeDescription(p, 0, 320));
            dispatchGesture(b.build(), null, MAIN);
        } catch (Throwable ignored) { }
    }

    /** 读屏读不出来时用：盲点左下角「首页」tab（位置固定，点了不会退出 App） */
    private boolean tapHomeTabBlind() {
        if (!onTarget()) return false;
        tapAt((int)(W * 0.055), (int)(H * 0.963));
        Logs.add("[导航] 盲点底部「首页」（读屏读不出来时用）");
        return true;
    }

    // ===== v10.1：进「视频区」 =====

    /** 有些 App 打开是首页（美团：外卖/团购），得先点底栏「视频」才进视频流 */
    private boolean enterFeed(Cfg c) {
        String[] words = Cfg.feedEntryOf(c.appKey);
        if (words == null || words.length == 0) return true;
        for (int i = 0; i < 3 && running; i++) {
            if (!onTarget()) return false;
            invalidate();
            AccessibilityNodeInfo n = findBottomTab(words);
            if (n == null) {
                // 底栏读不到：要么已经在视频区（美团会记住上次的频道，底栏整个消失），
                // 要么是首页但这一下没读到（冷启动还在加载）。用首页特征词判断，别乱点。
                if (onHomePageStrict()) {
                    Logs.add("[视频] 还在首页（首页词×" + homeScore(pageTextN()) + "），按已知位置点一次「视频」");
                    tapFeedBlind(c);
                    if (!nap(2800)) return false;
                    invalidate();
                    if (!onHomePage(c)) { Logs.add("[视频] 已进入视频区"); return true; }
                    continue;
                }
                Logs.add("[视频] 已经在视频区，不用再点");
                return true;
            }
            Logs.add("[视频] 点底栏「" + trim(NodeUtil.txt(n)) + "」进视频区");
            tapNode(n);
            if (!nap(2600)) return false;
            invalidate();
            if (!onHomePage(c)) { Logs.add("[视频] 已进入视频区"); return true; }
        }
        return true;
    }

    /** 首页判定：命中 2 个以上「首页专属词」才算。
     *  （v11.0 从「命中 1 个就算」改成打分制：一个美食类视频的字幕里也可能出现「美食」，单命中会误判） */
    private boolean onHomePage(Cfg c) {
        String t = pageTextN();
        if (t.length() == 0) return true;      // 读不到页面就当还在首页，宁可多点一次
        return homeScore(t) >= 2;
    }

    /**
     * v11.1：要「盲点」的时候判据必须更严。
     * 用户视频 1.mp4 里美团视频流的一条团购卡片字幕命中了「美食 + 团购」两个首页词，
     * 被判成首页 → 盲点 (0.30W, 0.968H)，正好落在这张卡片的「¥9.5 / 月售…」上，
     * 于是打开了团购详情页，之后 40 秒一直在那页滑。
     * 现在要求：首页词 ≥3 个，且这一屏不像详情页/广告页。
     */
    private boolean onHomePageStrict() {
        String t = pageTextN();
        if (t.length() == 0) return false;
        if (homeScore(t) < 3) return false;
        if (NodeUtil.firstHit(t, Cfg.DETAIL_STRONG) != null) return false;
        if (NodeUtil.firstHit(t, Cfg.AD_STRONG) != null) return false;
        return true;
    }

    /** 只在屏幕最下面那条底栏里找入口词（美团底栏是纯图标，文字在 content-desc 里） */
    private AccessibilityNodeInfo findBottomTab(String[] words) {
        for (AccessibilityNodeInfo x : findAllN(words)) {
            if (!NodeUtil.inPkg(x, target)) continue;
            String s = NodeUtil.txt(x);
            if (s.length() == 0 || s.length() > 5) continue;
            if (isDanger(s)) continue;
            Rect r = NodeUtil.rect(x);
            if (r.width() <= 0 || r.height() <= 0) continue;
            if (r.centerY() < H * 0.86) continue;
            return x;
        }
        return null;
    }

    private void tapFeedBlind(Cfg c) {
        float[] rel = Cfg.feedEntryRelOf(c.appKey);
        if (rel == null) return;
        Logs.add("[视频] 读不到底栏，盲点「" + Cfg.nameOf(c.appKey) + "·视频」位置");
        tapAt((int)(W * rel[0]), (int)(H * rel[1]));
    }

    private void backOnce() {
        try { performGlobalAction(GLOBAL_ACTION_BACK); } catch (Throwable ignored) { }
    }

    /** 关弹窗：只点温和的关闭词，绝不点「取消/放弃」误伤任务 */
    /** v11.3：判断当前是不是「搜索页」（划到搜索框 / 搜索结果页）。
     *  命中搜索框词，或「有『搜索』二字且命中 ≥2 个结果页 tab 词」都算。 */
    private boolean isSearchPage() {
        String t = pageTextN();
        if (t.length() == 0) return false;
        if (NodeUtil.containsAny(t, SEARCH_MARK)) return true;
        if (t.indexOf("搜索") < 0) return false;
        String[] tabs = {"综合", "商品", "视频", "直播", "店铺", "橱窗", "用户", "排行"};
        return hits(t, tabs) >= 2;
    }

    /** v11.33 已确认「弹窗独有」的结构性标志（任务行的文字不会长这样）：
     *  邀好友红包/明日签到/商城体验/宝箱二选一。命中任何一个都先处理弹窗再干活。
     *  注意不能收裸「立得现金」——任务中心有「限时邀好友立得现金」任务行，会误伤整页。 */
    private static final String[] POPUP_CLOSE_MARK = {
            "邀好友得大额红包", "邀请2个新用户", "可提现至微信",
            "明日签到可领", "诚邀体验",
            "请选择宝箱奖励", "看视频领更多", "看视频可领更多"
    };

    /** 优惠券类标志只允许在「短文本」页面生效（弹在视频流上）；任务页长文本里出现就当没看见 */
    private static final String[] POPUP_MARK_SHORT = {"限时优惠券", "优惠礼包"};

    /**
     * v11.33 弹窗统一处理器（用户错4 反馈「卡弹窗有弹窗就不会点了 / 宝箱二选一直接返回」）：
     *  ① 外部 App 拉起确认 → 点取消；
     *  ② 宝箱二选一「请选择宝箱奖励（131直接领 / 499看视频领更多）」→ 点「看视频领更多」走 waitAd
     *     （用户原话：提醒可以领更多就看视频，看完 × 领取——不再直接返回把金币扔掉）；
     *  ③ 邀好友红包 / 明日签到 / 诚邀体验商城 / 限时优惠券等遮罩弹窗 → ×控件 → 盲点弹窗右上 × → 按一次返回，
     *     绝不点「去领取/去邀请」；
     *  ④ 其余带关闭文字（以后再说/我知道了…）的弹窗照旧点关闭词。
     *  同一弹窗连续磨 4 轮关不掉就放弃本轮（防死循环），上层流程稍后会再试。
     */
    /** v11.39：处理系统级弹窗（MIUI「启动应用」确认等）。
     *  这些弹窗属于 com.miui.securitycenter / com.android，onTarget()=false，
     *  closePopups 的 !onTarget 门会直接返回，必须单独处理——否则跳转任务首次拉起目标 App 会卡死。
     *  作用域严格限定：只在「X 想要打开 Y」且有「始终允许/本次允许」时点击（拉起权限，低风险）。
     *  先用 curPkg（事件记的包名，不读屏）做廉价预筛，前台是目标/助手时不浪费读屏。
     *  tapNode 有 inPkg/onTarget 门卫会拒点系统节点，这里直接取坐标 tapAt。 */
    private void handleSystemDialog() {
        String cp = curPkg();
        if (cp.length() == 0 || cp.equals(target) || cp.equals(getPackageName())) return;
        String page = pageTextN();
        if (page == null || page.length() == 0 || !page.contains("想要打开")) return;
        AccessibilityNodeInfo n = findExactN("始终允许");
        if (n == null) n = findExactN("本次允许");
        if (n == null) return;
        int x = NodeUtil.cx(n), y = NodeUtil.cy(n);
        if (x <= 0 || y <= 0) return;
        Logs.add("[系统弹窗] 拉起确认 → " + NodeUtil.txt(n) + "（记住后不再弹）");
        tapAt(x, y);
        nap(900);
        invalidate();
    }

    private void closePopups() {
        handleSystemDialog();   // v11.39：系统弹窗离目标也能关，先于 onTarget 门
        for (int i = 0; i < 3 && running; i++) {
            if (!onTarget()) return;
            String page = pageTextN();
            if (lastReadStale) return;

            // v11.56：误触返回会弹「今日还剩 N 次赚钱机会 / 继续赚金币 / 仍要退出」——点「继续赚金币」留在 App
            if (page.contains("次赚钱机会") && page.contains("继续赚金币")) {
                Logs.add("[弹窗] 退出挽留弹窗，点「继续赚金币」");
                AccessibilityNodeInfo stay = findInTarget(new String[]{"继续赚金币"});
                if (stay != null) tapAt(NodeUtil.cx(stay), NodeUtil.cy(stay));
                else tapAt((int) (W * 0.5f), (int) (H * 0.63f));
                if (!nap(900)) return;
                invalidate();
                continue;
            }

            // v11.52：添加组件成功弹窗（盖在金币页上）先领 +100 再关，否则底栏一直读不到
            if (page.contains("添加桌面组件") || page.contains("点我再领")) {
                Logs.add("[弹窗] 添加组件成功弹窗，点「点我再领100金币」");
                AccessibilityNodeInfo b = findAddRewardBtn();
                if (b != null) tapAt(NodeUtil.cx(b), NodeUtil.cy(b));
                else tapAt((int) (W * 0.5f), (int) (H * 0.93f));
                if (!nap(1800)) return;
                // 领完还要点弹窗自己的 ×（ImageView，无文字，真机 dump 实测 [960,1152][1051,1243]）
                tapAt((int) (W * 0.93f), (int) (H * 0.50f));
                if (!nap(1200)) return;
                invalidate();
                continue;
            }

            // 同弹窗去重：同一画面磨 4 轮还关不掉，别再死磕
            String sig = pageSig();
            if (sig.equals(popupSig)) popupN++; else { popupSig = sig; popupN = 0; popupBlindTried = false; }
            if (popupN >= 4) return;

            // v11.37：弹窗里带签到按钮的，先把签到做了再关（用户要求「弹窗出现签到就做，别直接关」）。
            // 只在短文本页面（弹窗）上做，避免误点任务页长列表里的签到行。
            if (page.length() < 400) {
                AccessibilityNodeInfo sign = findInTargetExact(new String[]{"立即签到", "去签到", "签到领金币"});
                if (sign != null && !isDanger(NodeUtil.txt(sign))) {
                    Logs.add("[弹窗] 弹窗里有签到按钮，先做签到");
                    tapNode(sign);
                    if (!nap(1500)) return;
                    invalidate();
                    continue;
                }
            }

            // ① 外部 App 拉起确认：点取消拒绝，避免跑进中国移动/菜鸟等
            if (page.contains("想要打开") || page.contains("仅打开一次") || page.contains("始终打开")) {
                AccessibilityNodeInfo cancel = findExactN("取消");
                if (cancel != null) {
                    Logs.add("[弹窗] 拒绝打开外部 App，点取消");
                    tapNode(cancel);
                    if (!nap(900)) return;
                    invalidate();
                    continue;
                }
            }

            // ② 宝箱二选一：金币导向先点「看视频领更多」拿大额，但**必须验证视频真的开出来了**——
            // v11.36 真机实测：有些账号/版本这个选项点开后视频加载失败秒关（甚至直接点不动），
            // 旧代码点完就等 15 秒判「没广告」放弃，弹窗还留在屏幕上把整轮卡住（用户报的「开宝箱卡页面」）。
            // v11.47（用户报「点开宝箱的弹窗看了一会就关闭了」）：
            //   ① 先等这层弹窗把文字渲染全（真机 4~5 秒才出来，半张弹窗上做决定必错）；
            //   ② 验证窗口从 6 秒放宽到 14 秒；
            //   ③ 「视频开出来了」的判定修正为「弹窗两个字样同时消失」（旧版写成 || ，读到半张弹窗就误判）。
            if (page.contains("请选择宝箱奖励") || page.contains("看视频领更多")) {
                if (!nap(1500)) return;
                invalidate();
                String pg2 = pageTextN();
                if (!pg2.contains("请选择宝箱奖励") && !pg2.contains("看视频领更多")) {
                    Logs.add("[弹窗] 宝箱弹窗自己消失了，不追点");
                    continue;
                }
                boolean adsOn = runCfg != null && runCfg.ads;
                AccessibilityNodeInfo more = adsOn ? findInTargetExact(new String[]{"看视频领更多"}) : null;
                boolean tryVideo = (more != null) && !isDanger(NodeUtil.txt(more));
                if (!tryVideo && !adsOn) Logs.add("[弹窗] 没勾「看广告」，二选一直接点「直接领」，不开视频");
                if (tryVideo) {
                    Logs.add("[弹窗] 宝箱二选一 → 先点「看视频领更多」拿大额（不返回）");
                    tapNode(more);
                    if (!nap(2600)) return;
                    invalidate();
                    boolean videoOpened = false;
                    for (int k = 0; k < 12 && running; k++) {
                        mark("宝箱二选一·等视频打开 " + (k + 1) + "/12");
                        invalidate();
                        String t = pageTextN();
                        if (!onTarget()) { Logs.add("[弹窗] 已跳到视频/广告 App，算开出来了"); videoOpened = true; break; }
                        if (isAdPage() || adPillText().length() > 0
                                || t.contains("后可领取") || t.contains("秒可得")
                                || t.contains("免流量观看中")) { videoOpened = true; break; }
                        boolean choiceGone = !t.contains("直接领") && !t.contains("看视频领更多");
                        if (choiceGone) {
                            Logs.add("[弹窗] 二选一弹窗已经消失，视频开出来了");
                            videoOpened = true;
                            break;
                        }
                        if (!nap(1200)) return;
                    }
                    if (videoOpened) {
                        Logs.add("[弹窗] 宝箱二选一：视频已打开，等结算");
                        int got = waitAd(runCfg, true);
                        invalidate();
                        // v11.46：看完视频回任务页再点一次宝箱领到账（到账弹窗有延迟，别只在原地等）
                        if (got == 0) reopenChestAfterVideo(runCfg);
                        continue;
                    }
                    Logs.add("[弹窗] 宝箱二选一：「看视频领更多」等了 14 秒还没开出来，改点「直接领」拿金币，不空等");
                }
                // 没勾广告 / 视频没开出来 / 找不到按钮 → 直接领（有就领），没有再按常规关闭
                AccessibilityNodeInfo direct = findInTargetExact(new String[]{"直接领"});
                if (direct != null && !isDanger(NodeUtil.txt(direct))) {
                    Logs.add("[弹窗] 宝箱二选一 → 点「直接领」");
                    tapNode(direct);
                    if (!nap(1200)) return;
                    invalidate();
                    continue;
                }
                if (closeMaskedPopup("宝箱二选一")) continue;
                return;
            }

            // ③ v11.62o：宝箱面板「倒计时结束，才能开宝箱哦 / 今天共有20个宝箱可开启」——
            // 以前既不点广告也不关它，弹窗一直盖在任务页上，引擎在背后盲点，整轮作废（用户报的「弹窗看一会就关/卡住」）。
            if (page.contains("才能开宝箱") || page.contains("个宝箱可开启")) {
                // v11.62x：这层弹窗在两种账号/版本里 × 的位置不同（真机实测 0.54W/0.19H 与 0.917W/0.211H），
                // 只点一个坐标会「点了等于没点」，弹窗原样留在屏幕上。两个都试，第一个点掉就停。
                Logs.add("[弹窗] 宝箱面板挡住任务页，点 × 关掉继续");
                boolean closed = false;
                AccessibilityNodeInfo bx = findClose();
                if (bx != null && NodeUtil.inPkg(bx, target)) {
                    tapCloseNode(bx);
                    if (!nap(900)) return;
                    invalidate();
                    closed = !pageTextN().contains("个宝箱可开启");
                }
                float[][] xs = {{0.917f, 0.211f}, {0.54f, 0.19f}};
                for (int q = 0; q < xs.length && !closed && running; q++) {
                    tapAt((int) (W * xs[q][0]), (int) (H * xs[q][1]));
                    if (!nap(900)) return;
                    invalidate();
                    closed = !pageTextN().contains("个宝箱可开启");
                }
                Logs.add(closed ? "[弹窗] 宝箱面板已关掉" : "[弹窗] 宝箱面板还没关掉，下一轮再试");
                continue;
            }

            // ③ 遮罩类弹窗（无文字关闭按钮或关闭按钮是图片 ×）
            boolean masked = false;
            for (String mk : POPUP_CLOSE_MARK) {
                if (page.contains(mk)) { masked = true; break; }
            }
            if (!masked && page.length() < 250) {
                for (String mk : POPUP_MARK_SHORT) {
                    if (page.contains(mk)) { masked = true; break; }
                }
            }
            if (masked && closeMaskedPopup("遮罩弹窗(" + NodeUtil.firstHit(page, POPUP_CLOSE_MARK) + ")")) continue;

            // ④ 带关闭文字的弹窗（原有逻辑保留）
            List<AccessibilityNodeInfo> cs = findAllN(Cfg.CLOSERS);
            AccessibilityNodeInfo hit = null;
            for (AccessibilityNodeInfo n : cs) {
                String t = NodeUtil.txt(n);
                if (t.length() > 12) continue;
                boolean exact = false;
                for (String w : Cfg.CLOSERS) {
                    if (t.equals(w)) { exact = true; break; }
                }
                // 「该任务已跳过」只是状态提示，含“跳过”但不是关闭按钮。
                if (!exact || t.contains("已跳过")) continue;
                if (t.contains("取消")) continue;
                if (!NodeUtil.inPkg(n, target)) continue;
                if (isDanger(t)) continue;
                hit = n;
                break;
            }
            if (hit == null) return;
            Logs.add("[弹窗] 关：" + trim(NodeUtil.txt(hit)));
            tapNode(hit);
            if (!nap(1200)) return;
            invalidate();
        }
    }

    /** v11.33 关「只有图片 ×」的遮罩弹窗：×控件 → 盲点弹窗右上常见 × 位（一轮） → 按一次返回。
     *  盲点位来自错4 实测：邀好友 (0.90W,0.21H)、明日签到 (0.92W,0.19H)、宝箱二选一 (0.96W,0.28H)。 */
    private boolean closeMaskedPopup(String tag) {
        AccessibilityNodeInfo x = findClose();
        if (x != null) {
            Logs.add("[弹窗] 关" + tag + "：点 × 控件");
            tapCloseNode(x);
            if (!nap(1200)) return true;
            invalidate();
            return true;
        }
        if (!popupBlindTried) {
            popupBlindTried = true;
            Logs.add("[弹窗] 关" + tag + "：盲点弹窗右上 ×（不点邀请/领取）");
            int[][] pts = {
                    {(int) (W * 0.92f), (int) (H * 0.19f)},
                    {(int) (W * 0.90f), (int) (H * 0.21f)},
                    {(int) (W * 0.96f), (int) (H * 0.28f)}
            };
            for (int[] p : pts) {
                if (!running) return true;
                tapAt(p[0], p[1]);
                if (!nap(900)) return true;
                invalidate();
                String t2 = pageTextN();
                boolean still = false;
                for (String mk : POPUP_CLOSE_MARK) {
                    if (t2.contains(mk)) { still = true; break; }
                }
                if (!still) return true;
            }
            return true;
        }
        Logs.add("[弹窗] " + tag + "关不掉，按一次返回");
        backOnce();
        if (!nap(1300)) return true;
        invalidate();
        return true;
    }

    private String popupSig = "";
    private int popupN = 0;
    private boolean popupBlindTried = false;

    /** v11.0：原来的 killOverlay 已并进 dismissOverlay（那个会试四角盲点和返回键，这里不再留重复实现） */

    private String trim(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').trim();
        return s.length() > 14 ? s.substring(0, 14) + "…" : s;
    }

    /** 可被打断的等待；返回 false 表示已被叫停 */
    private boolean nap(long ms) {
        long left = ms;
        long hbAt = System.currentTimeMillis();
        while (left > 0) {
            if (!running) return false;
            // 你打开控制界面 / 去了系统设置页时，自动化原地暂停：这样按钮一定点得到，也不会把你的手点抢走
            if (HOLD || uiFreeze()) {
                if (!pauseLogged) {
                    pauseLogged = true;
                    String w = CUR;
                    Logs.add("[暂停] 你在操作界面" + (w != null && w.length() > 0 ? "（" + w + "）" : "") + "，自动化先冻住；走开后自动继续");
                }
                try { Thread.sleep(150); } catch (InterruptedException e) { return false; }
                continue;
            }
            if (pauseLogged) { pauseLogged = false; Logs.add("[继续] 已离开控制界面，接着跑"); }
            long step = Math.max(30, Math.min(150, left));
            try { Thread.sleep(step); } catch (InterruptedException e) { return false; }
            left -= step;
            // v11.39：长 sleep（如循环休息 gapSec、看广告等待）期间每 5 秒刷一次心跳，
            // 否则看门狗把「故意睡觉」当成卡死，重开 App 累计 4 次停掉整轮（长跑过夜必现）。
            // 只刷新时间戳、不改 STEP 文案，心跳日志仍显示当前步骤名。
            if (System.currentTimeMillis() - hbAt > 5000) { STEP_AT = System.currentTimeMillis(); hbAt = System.currentTimeMillis(); }
        }
        return running;
    }
}








