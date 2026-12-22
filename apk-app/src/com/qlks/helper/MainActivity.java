package com.qlks.helper;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityManager;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** 主界面：全部中文，卡片式，点一下就能跑 */
public class MainActivity extends Activity implements Logs.L {

    /** v11.70：界面至少打开过一次——KeepAlive 用它判断「任务列表被清空 = 用户上滑关掉了」。 */
    public static volatile boolean OPENED = false;

    private TextView tvAccState, btnAcc, tvPkgHint, tvStatus, tvLog, btnStart, btnStop, tvOverlay;
    private TextView[] tiles;
    private View rowTasks, rowChest, rowAds, rowFeed, rowLoop, rowVideoCheckin;
    private TextView boxTasks, boxChest, boxAds, boxFeed, boxLoop, boxVideoCheckin;
    private EditText etSwipes, etWatchMin, etWatchMax, etGap, etAds, etAdWatch;
    private ScrollView svLog;

    private Cfg cfg = new Cfg();
    private long startedAt = 0;
    private final Handler UI = new Handler(Looper.getMainLooper());
    private android.os.HandlerThread BG;
    private Handler bg;
    private volatile boolean accReadyC, accOnC, ovC, probing;
    private volatile long probeAt = 0L;
    private TextView tvAccHint;
    /** 0=已连上 1=没开启 2=开关开着但系统没连上（以前这个状态会把 App 自己杀掉） */
    private int accSt = 1;
    private boolean repairing = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        OPENED = true;
        Logs.installCrash(getApplicationContext());
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        tvAccState = (TextView) findViewById(R.id.tvAccState);
        btnAcc = (TextView) findViewById(R.id.btnAcc);
        tvAccHint = (TextView) findViewById(R.id.tvAccHint);
        tvPkgHint = (TextView) findViewById(R.id.tvPkgHint);
        tvStatus = (TextView) findViewById(R.id.tvStatus);
        tvLog = (TextView) findViewById(R.id.tvLog);
        btnStart = (TextView) findViewById(R.id.btnStart);
        btnStop = (TextView) findViewById(R.id.btnStop);
        svLog = (ScrollView) findViewById(R.id.svLog);
        // v11.64：版本号只写一处 —— 界面直接读 packagemanager 的 versionName，
        // 以后升版本改 Manifest 的 versionCode/versionName 就行，界面不会再停在旧号上。
        try {
            TextView tvVer = (TextView) findViewById(R.id.tvVer);
            String vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            tvVer.setText("免电脑 · 手机自己跑 · v" + vn);
        } catch (Throwable ignored) { }

        tiles = new TextView[]{
                (TextView) findViewById(R.id.tileKuaishou),
                (TextView) findViewById(R.id.tileDouyin),
                (TextView) findViewById(R.id.tileVolcano),
                (TextView) findViewById(R.id.tileMeituan),
                (TextView) findViewById(R.id.tileHema),
                (TextView) findViewById(R.id.tileHongguo)
        };

        rowTasks = findViewById(R.id.rowTasks);
        rowChest = findViewById(R.id.rowChest);
        rowAds = findViewById(R.id.rowAds);
        rowFeed = findViewById(R.id.rowFeed);
        rowLoop = findViewById(R.id.rowLoop);
        rowVideoCheckin = findViewById(R.id.rowVideoCheckin);
        boxTasks = (TextView) findViewById(R.id.boxTasks);
        boxChest = (TextView) findViewById(R.id.boxChest);
        boxAds = (TextView) findViewById(R.id.boxAds);
        boxFeed = (TextView) findViewById(R.id.boxFeed);
        boxLoop = (TextView) findViewById(R.id.boxLoop);
        boxVideoCheckin = (TextView) findViewById(R.id.boxVideoCheckin);

        etSwipes = (EditText) findViewById(R.id.etSwipes);
        etWatchMin = (EditText) findViewById(R.id.etWatchMin);
        etWatchMax = (EditText) findViewById(R.id.etWatchMax);
        etGap = (EditText) findViewById(R.id.etGap);
        etAds = (EditText) findViewById(R.id.etAds);
        etAdWatch = (EditText) findViewById(R.id.etAdWatch);
        // v11.34：参数**改完立即永久保存**（以前只在点「开始运行」时才保存，中途退出/关掉 App 就丢了）
        watchNum(etSwipes, new java.util.function.IntConsumer() {
            @Override public void accept(int v) { cfg.swipes = v; }
        });
        watchNum(etWatchMin, new java.util.function.IntConsumer() {
            @Override public void accept(int v) { cfg.watchMin = v; }
        });
        watchNum(etWatchMax, new java.util.function.IntConsumer() {
            @Override public void accept(int v) { cfg.watchMax = v; }
        });
        watchNum(etGap, new java.util.function.IntConsumer() {
            @Override public void accept(int v) { cfg.gapSec = v; }
        });
        watchNum(etAds, new java.util.function.IntConsumer() {
            @Override public void accept(int v) { cfg.adsMax = v; }
        });
        watchNum(etAdWatch, new java.util.function.IntConsumer() {
            @Override public void accept(int v) { cfg.adWatchSec = v; }
        });

        cfg = Cfg.load(this);
        paintCfg();

        btnAcc.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean rdy;
                try { rdy = AutoService.ready(); } catch (Throwable t) { rdy = false; }
                Logs.add("[点击] 修复按钮 accSt=" + accSt + " ready=" + rdy);
                // 不再按「上一秒看到的 accSt」决定去向：状态会抖动（重装/系统重绑的瞬间），
                // 这里一律走修复，repairAtOnce 自己判断「已经连上就什么都不做」。
                repairAtOnce();                                  // 没开 / 开了没连上 / 已经连上：统一入口
            }
        });
        // 真想自己去系统开关页看/关，长按这个按钮就行（点按永远不会把人带走）
        btnAcc.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                Logs.add("[点击] 长按按钮 → 打开系统开关页");
                openServicePage();
                return true;
            }
        });

        tvOverlay = (TextView) findViewById(R.id.btnOverlay);
        tvOverlay.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { askOverlay(); }
        });

        for (int i = 0; i < tiles.length; i++) {
            final String key = Cfg.KEYS[i];
            tiles[i].setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    cfg.appKey = key;
                    normalizeFeatures();
                    paintCfg();
                }
            });
        }

        rowTasks.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cfg.tasks = !cfg.tasks; paintCfg(); }
        });
        rowChest.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cfg.chest = !cfg.chest; paintCfg(); }
        });
        rowAds.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cfg.ads = !cfg.ads; paintCfg(); }
        });
        rowFeed.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cfg.feed = !cfg.feed; paintCfg(); }
        });
        rowVideoCheckin.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cfg.videoCheckin = !cfg.videoCheckin; paintCfg(); }
        });
        rowLoop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cfg.loop = !cfg.loop; paintCfg(); }
        });

        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doStart(); }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { doStop(); }
        });

        BG = new android.os.HandlerThread("qlks-ui-probe");
        BG.start();
        bg = new Handler(BG.getLooper());

        Logs.watch(this);
        tvLog.setText(Logs.dump());
        String crash = Logs.lastCrash(this);
        if (crash != null) {
            tvLog.append("\n===== 上次闪退记录（可以删掉这段）=====\n");
            tvLog.append(crash.length() > 1200 ? crash.substring(0, 1200) : crash);
            tvLog.append("\n===== 记录结束 =====\n");
        }

        paintAccHint();
        // 界面在的时候把本进程按住：修无障碍要跳到系统设置页，没有前台服务 vivo 会顺手把我们收掉，
        // 回来时就变成「开关开着但没连上」。
        try { KeepAlive.start(this); } catch (Throwable ignored) { }
        // 首次进来也自愈一次（重装后系统会留一个「登记着但没实例」的假状态）
        UI.postDelayed(new Runnable() { @Override public void run() { autoRepair(); } }, 1200);
    }

    private void paintAccHint() {
        if (tvAccHint == null) return;
        String t = SecureFix.available(this)
                ? "修复能力：已获得系统授权，点修复会直接写好无障碍设置，不用你手动拨开关。"
                : "修复能力：未获得系统授权，点修复会跳到系统开关页，把「刷金币助手·自动执行」关一下再打开即可。\n想让它自己修：电脑连上手机执行一次\nadb shell pm grant " + getPackageName() + " android.permission.WRITE_SECURE_SETTINGS";
        if (!t.contentEquals(tvAccHint.getText())) tvAccHint.setText(t);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 回到本界面 = 用户已经离开系统设置页了，解除「冻结自动化」
        try { AutoService.setHold(false); } catch (Throwable ignored) { }
        UI.removeCallbacks(tick);
        UI.post(tick);
        probe();
        paintAccHint();
        // 回到界面时如果服务没连上，自己修（有 WRITE_SECURE_SETTINGS 才动手，否则只提示）
        UI.postDelayed(new Runnable() { @Override public void run() { autoRepair(); } }, 1500);
        try { AutoService.setUiFront(true); } catch (Throwable ignored) { }
        // 注意：以前这里每次回到界面都无条件 requestPermissions，结果每次 onResume 都弹一次
        // 「是否允许发送通知」的系统弹窗盖住界面 —— 表现就是「点了没反应 / 卡一下 / 像闪退」。
        // 现在只在真的没授权时才问一次。
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 9);
                }
            } catch (Throwable ignored) { }
        }
    }

    @Override
    protected void onPause() {
        try { AutoService.setUiFront(false); } catch (Throwable ignored) { }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        Logs.unwatch(this);
        UI.removeCallbacks(tick);
        try { if (BG != null) BG.quitSafely(); } catch (Throwable ignored) { }
        // v11.32：只要无障碍还开着，前台服务就常驻（停了 vivo 会杀进程，服务会被标「故障」）。
        // 只有无障碍整个被关掉时才收前台服务。
        // v11.70：用户**主动**关掉这个界面（最近任务上滑 / 按返回退出）= 真的要停，
        // 任务、前台服务、定时自愈全部撤掉；以前这里不管，划掉了还在后台跑（用户反复反馈）。
        try {
            if (isFinishing()) {
                Logs.add("[停止] 界面被关掉（上滑/返回），任务和自愈全部停止");
                try { getSharedPreferences("qlks", MODE_PRIVATE).edit().putBoolean("runActive", false).commit(); } catch (Throwable ignored) { }
                sendBroadcast(new Intent(Notifier.ACTION_STOP).setPackage(getPackageName()));
                KeepAlive.cancelAlarm(this);
                KeepAlive.stop(this);
                Notifier.hide(this);
            } else if (!accEnabled()) {
                KeepAlive.stop(this);
            }
        } catch (Throwable ignored) { }
        super.onDestroy();
    }

    // ---------------- 界面刷新 ----------------

    private void paintCfg() {
        for (int i = 0; i < tiles.length; i++) {
            boolean on = Cfg.KEYS[i].equals(cfg.appKey);
            tiles[i].setBackgroundResource(on ? R.drawable.bg_tile_on : R.drawable.bg_tile);
            tiles[i].setTextColor(getResources().getColor(on ? R.color.green : R.color.txt));
        }
        // v11.38：App 不支持的功能，行置灰且点不动（用户要求「选其他软件时没有的功能灰色选不了」）
        boolean[] sup = Cfg.SUPPORT[Cfg.idxOf(cfg.appKey)];
        paintFeatureRow(rowTasks, boxTasks, cfg.tasks, sup[0]);
        paintFeatureRow(rowChest, boxChest, cfg.chest, sup[1]);
        paintFeatureRow(rowAds, boxAds, cfg.ads, sup[2]);
        paintFeatureRow(rowFeed, boxFeed, cfg.feed, sup[3]);
        paintFeatureRow(rowVideoCheckin, boxVideoCheckin, cfg.videoCheckin, sup[4]);
        setRow(rowLoop, boxLoop, cfg.loop);   // 循环所有 App 都支持
        // 输入框只补空值，不覆盖用户已经填的内容
        setEdit(etSwipes, cfg.swipes);
        setEdit(etWatchMin, cfg.watchMin);
        setEdit(etWatchMax, cfg.watchMax);
        setEdit(etGap, cfg.gapSec);
        setEdit(etAds, cfg.adsMax);
        setEdit(etAdWatch, cfg.adWatchSec);
        Cfg.save(this, cfg);
    }

    private void setEdit(EditText et, int v) {
        if (et == null) return;
        // v11.34：始终把输入框同步成已保存的值（重进 App / 切 App 后参数不丢、不回退）
        if (!et.getText().toString().trim().equals(String.valueOf(v))) et.setText(String.valueOf(v));
    }

    /** v11.34：输入框改动立即写进 SharedPreferences，永久生效（不用等点开始运行） */
    private void watchNum(EditText et, java.util.function.IntConsumer setter) {
        if (et == null) return;
        et.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                try {
                    String t = s.toString().trim();
                    if (t.length() == 0) return;
                    int v = Integer.parseInt(t);
                    setter.accept(v);
                    Cfg.save(MainActivity.this, cfg);
                } catch (Throwable ignored) { }
            }
        });
    }

    private void setRow(View row, TextView box, boolean on) {
        row.setBackgroundResource(on ? R.drawable.bg_check_on : R.drawable.bg_check);
        box.setBackgroundResource(on ? R.drawable.bg_box_on : R.drawable.bg_box);
        box.setText(on ? "✓" : "");
    }

    /** v11.38：App 不支持的功能——行置灰（半透明）且不可点；支持的按勾选状态显示 */
    private void paintFeatureRow(View row, TextView box, boolean on, boolean supported) {
        row.setEnabled(supported);
        row.setClickable(supported);
        row.setAlpha(supported ? 1f : 0.4f);
        if (supported) {
            setRow(row, box, on);
        } else {
            row.setBackgroundResource(R.drawable.bg_check);
            box.setBackgroundResource(R.drawable.bg_box);
            box.setText("");
        }
    }

    /** 某些 App 不支持某些功能：不支持的直接去掉；**v11.38：支持的不再强制打开**（尊重用户的勾选） */
    private void normalizeFeatures() {
        int i = Cfg.idxOf(cfg.appKey);
        boolean[] s = Cfg.SUPPORT[i];
        if (!s[0]) cfg.tasks = false;
        if (!s[1]) cfg.chest = false;
        if (!s[2]) cfg.ads = false;
        if (!s[3]) cfg.feed = false;
        if (!s[4]) cfg.videoCheckin = false;
    }

    // ---- 状态探测一律走后台线程：主线程卡住就会「点不动、闪退」，这里彻底不让主线程碰系统调用 ----
    private void probe() {
        // 探测线程万一卡死，probing 会一直是 true，界面就永远停在上一秒的状态（会显示过期颜色），
        // 这里加一个超时自愈：超过 5 秒还没回来就允许重开一次探测。
        if (probing && System.currentTimeMillis() - probeAt > 5000) probing = false;
        if (probing) return;
        probing = true;
        probeAt = System.currentTimeMillis();
        bg.post(new Runnable() {
            @Override public void run() {
                boolean ready;
                boolean on;
                boolean ov;
                final String[] names = new String[Cfg.PKGS.length];
                final boolean[] inst = new boolean[Cfg.PKGS.length];
                try { ready = AutoService.ready(); } catch (Throwable t) { ready = false; }
                try { on = accEnabled(); } catch (Throwable t) { on = false; }
                try { ov = overlayOk(); } catch (Throwable t) { ov = false; }
                for (int i = 0; i < Cfg.PKGS.length; i++) {
                    boolean ok;
                    try { ok = installed(Cfg.PKGS[i]); } catch (Throwable t) { ok = false; }
                    inst[i] = ok;
                    names[i] = Cfg.NAMES[i] + "\n" + (ok ? featureText(Cfg.SUPPORT[i]) : "未安装");
                }
                String k = cfg.appKey;
                int ki = Cfg.idxOf(k);
                final String hint = (ki >= 0 && ki < inst.length && inst[ki])
                        ? "已检测到 " + cfg.appName() + "，可以开始。"
                        : "提示：" + cfg.appName() + " 还没装，先装好再运行。";
                final boolean rf = ready, of = on, vf = ov;
                UI.post(new Runnable() {
                    @Override public void run() {
                        try { applyProbe(rf, of, vf, names, inst, hint); } catch (Throwable ignored) { }
                        probing = false;
                    }
                });
            }
        });
    }

    private void applyProbe(boolean ready, boolean on, boolean ov, String[] names, boolean[] inst, String hint) {
        if (tvAccState == null) return;
        if (ready) {
            accSt = 0;
            tvAccState.setText("已开启");
            tvAccState.setTextColor(getResources().getColor(R.color.green));
            btnAcc.setText("已开启 ✓ · 需要去系统开关页就长按这里");
        } else if (on) {
            accSt = 2;
            tvAccState.setText("已开·系统没连上");
            tvAccState.setTextColor(getResources().getColor(R.color.gold));
            btnAcc.setText("点这里修复（把服务重新接上）");
        } else {
            accSt = 1;
            tvAccState.setText("未开启");
            tvAccState.setTextColor(getResources().getColor(R.color.red));
            btnAcc.setText("去开启无障碍服务");
        }
        if (repairing) btnAcc.setText("正在修复…");
        if (tvOverlay != null) {
            tvOverlay.setText(ov ? "悬浮窗已允许 ✓（退到桌面也能自己拉回来）"
                    : "允许悬浮窗 → 防止被退回桌面后拉不回 App（强烈建议开）");
        }
        // 只在内容真的变了才 setText：每秒刷新一次界面会让「点不动」更严重，也会让 uiautomator 永远等不到空闲
        for (int i = 0; i < tiles.length && i < names.length; i++) {
            String t = names[i];
            boolean sel = Cfg.KEYS[i].equals(cfg.appKey);
            int col = getResources().getColor(!inst[i] ? R.color.mut : (sel ? R.color.green : R.color.txt));
            if (!t.contentEquals(tiles[i].getText())) tiles[i].setText(t);
            if (tiles[i].getCurrentTextColor() != col) tiles[i].setTextColor(col);
        }
        if (!hint.contentEquals(tvPkgHint.getText())) tvPkgHint.setText(hint);
    }

    /** 有没有「显示在其他应用上层」权限：有它，服务才能从后台把目标 App 拉起来 */
    private boolean overlayOk() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                return Settings.canDrawOverlays(this);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void askOverlay() {
        if (overlayOk()) {
            Toast.makeText(this, "已经允许了，不用再开", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent it = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:" + getPackageName()));
            startActivity(it);
            Toast.makeText(this,
                    "打开「允许显示在其他应用上层」再回来，就不会再出现「退到桌面拉不回来」",
                    Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            Toast.makeText(this, "打不开这个设置，请到 设置→应用→刷金币助手→显示在其他应用上层 手动允许", Toast.LENGTH_LONG).show();
        }
    }

    private String featureText(boolean[] s) {
        StringBuilder sb = new StringBuilder();
        if (s[0]) sb.append("任务 ");
        if (s[1]) sb.append("宝箱 ");
        if (s[2]) sb.append("广告 ");
        if (s[3]) sb.append("视频");
        if (s.length > 4 && s[4]) sb.append(" 看视频打卡");
        return sb.toString().trim();
    }
    private boolean installed(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** v10.0 修复入口。以前这里是「杀掉自己让系统重拉」，在 Android 14+ 上会把无障碍登记条目一起删掉，
     *  结果彻底打不开。现在：有 WRITE_SECURE_SETTINGS 就直接写好系统设置；没有就跳到开关页让人拨一下。
     *  两种情况都绝不结束进程。 */
    private void repairAtOnce() {
        if (repairing) return;
        repairing = true;
        btnAcc.setText("正在修复…");
        Logs.add("[修复] 开始");
        // 冻结自动化：否则 AutoService 看到前台是「设置」就判成跑错 App，连按返回把设置页顶掉
        try { AutoService.setHold(true); } catch (Throwable ignored) { }

        Toast.makeText(this, "正在检查无障碍连接…", Toast.LENGTH_SHORT).show();
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                // 先看是不是已经连上了：连上了就什么都不做，绝不跳系统设置页、绝不结束进程
                if (waitReady(1500)) {
                    Logs.add("[修复] 已经连上了，不用修");
                    done(true, true);
                    return;
                }
                // 不靠 checkSelfPermission 猜：直接试着写，写不进去再退回「跳开关页」
                boolean perm = SecureFix.available(MainActivity.this);
                boolean wrote = SecureFix.repair(MainActivity.this);
                Logs.add("[修复] 权限自查=" + perm + " 写入系统设置=" + wrote);
                boolean now = false;
                if (wrote) {
                    // 系统重新绑定要几百毫秒到几秒，轮询等，别用固定 sleep 赌
                    now = waitReady(4000);
                    if (!now) {
                        // 服务条目本来就在，写同样的值系统不会重新绑定：摘掉再挂回去，逼它重绑
                        Logs.add("[修复] 服务还没连上，摘掉再挂回去（强制重绑）");
                        try { SecureFix.toggleOffOn(MainActivity.this); } catch (Throwable ignored) { }
                        now = waitReady(6000);
                    }
                    if (!now) {
                        // v11.32：「此服务出现故障」= 系统把服务标成 crashed（进程被杀过），
                        // 普通重绑无效，必须深度重绑：彻底删掉服务条目 → 等系统清理 → 重新挂回。
                        Logs.add("[修复] 还是连不上，深度重绑（清掉系统的 crashed 标记）");
                        try { SecureFix.repairDeep(MainActivity.this); } catch (Throwable ignored) { }
                        now = waitReady(8000);
                    }
                }
                Logs.add("[修复] 结果=" + (now ? "已连上" : "还没连上"));
                done(now, wrote);
            }

            /** 轮询等无障碍连上；只要连上就立刻返回 true */
            private boolean waitReady(int ms) { return awaitReady(ms); }

            private void done(final boolean now, final boolean wrote) {
                UI.post(new Runnable() {
                    @Override public void run() {
                        repairing = false;
                        try { AutoService.setHold(false); } catch (Throwable ignored) { }
                        probe();
                        if (now) {
                            Toast.makeText(MainActivity.this, "无障碍已连上，可以点下面的开始按钮了", Toast.LENGTH_LONG).show();
                            return;
                        }
                        if (wrote) {
                            Toast.makeText(MainActivity.this,
                                    "设置已经写好了，系统还在连；过几秒还显示没连上，就再点一次这个按钮",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        // 只有在「真的写不进系统设置」时才跳开关页（这是最后的兜底，App 不会退出）
                        Toast.makeText(MainActivity.this,
                                "跳到开关页：把「刷金币助手·自动执行」关一下再打开，然后返回本页",
                                Toast.LENGTH_LONG).show();
                        openServicePage();
                    }
                });
            }
        }, "qlks-repair");
        t.setDaemon(true);
        t.start();
    }

    /** 轮询等无障碍连上：每 200ms 查一次，连上就立刻返回，绝不傻等固定时长 */
    private boolean awaitReady(int ms) {
        long end = System.currentTimeMillis() + ms;
        do {
            try { if (AutoService.ready()) return true; } catch (Throwable ignored) { }
            try { Thread.sleep(200); } catch (Throwable ignored) { }
        } while (System.currentTimeMillis() < end);
        try { return AutoService.ready(); } catch (Throwable ignored) { return false; }
    }

    private volatile long autoRepairAt = 0L;

    /** 开机自愈：回界面发现「开关开着但服务没连上」，不等用户点，自己写好系统设置把服务接回来。
     *  没有 WRITE_SECURE_SETTINGS 就什么也不做（不会跳页、不会退出），只让按钮提示用户。 */
    private void autoRepair() {
        if (repairing) return;
        try { if (AutoService.ready()) return; } catch (Throwable ignored) { return; }
        if (!SecureFix.available(this)) return;
        if (System.currentTimeMillis() - autoRepairAt < 8000) return;
        autoRepairAt = System.currentTimeMillis();
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                Logs.add("[自愈] 无障碍没连上，自动修一次");
                try { AutoService.setHold(true); } catch (Throwable ignored) { }
                try { SecureFix.repair(MainActivity.this); } catch (Throwable ignored) { }
                boolean ok = awaitReady(3000);
                if (!ok) {
                    try { SecureFix.toggleOffOn(MainActivity.this); } catch (Throwable ignored) { }
                    ok = awaitReady(5000);
                }
                Logs.add("[自愈] 结果=" + (ok ? "已连上" : "还没连上"));
                final boolean fok = ok;
                UI.post(new Runnable() {
                    @Override public void run() {
                        try { AutoService.setHold(false); } catch (Throwable ignored) { }
                        probe();
                        if (fok) Toast.makeText(MainActivity.this, "无障碍已自动接回来了", Toast.LENGTH_SHORT).show();
                    }
                });
            }
        }, "qlks-autorepair");
        t.setDaemon(true);
        t.start();
    }

    /** 直接跳到本服务的开关页（vivo 上比在长列表里扒快得多） */
    private void openServicePage() {
        // 从这一刻起冻结自动化，直到用户回到本界面（onResume 解除）
        try { AutoService.setHold(true); } catch (Throwable ignored) { }
        try {
            Intent it = new Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS");
            it.putExtra("android.provider.extra.COMPONENT_NAME",
                    new android.content.ComponentName(this, AutoService.class));
            startActivity(it);
            Toast.makeText(this, "把「刷金币助手·自动执行」的开关关一下、再打开，然后返回本页", Toast.LENGTH_LONG).show();
            return;
        } catch (Throwable ignored) { }
        try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); } catch (Throwable ignored) { }
    }

    private boolean accEnabled() {
        if (AutoService.ready()) return true;
        try {
            AccessibilityManager am = (AccessibilityManager) getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return false;
            List<AccessibilityServiceInfo> ls = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            String want = getPackageName() + "/" + AutoService.class.getName();
            for (AccessibilityServiceInfo i : ls) {
                String id = i.getId();
                if (id != null && id.contains(getPackageName()) && id.contains("AutoService")) return true;
                if (want.equals(id)) return true;
            }
        } catch (Throwable ignored) { }
        // 再查一次系统设置：开关曾经打开过（服务被杀、还没重连时，这里仍然是 true）
        try {
            String s = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (s != null) {
                String shortId = getPackageName() + "/.AutoService";
                if (s.contains(shortId) || s.contains(getPackageName() + "/" + AutoService.class.getName())) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    // ---------------- 运行控制 ----------------

    private int num(EditText et, int def) {
        try {
            String s = et.getText().toString().trim();
            if (s.length() == 0) return def;
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private void doStart() {
        cfg = Cfg.load(this); // 保留勾选状态（paintCfg 已存）
        cfg.swipes = num(etSwipes, 12);
        int wmin = num(etWatchMin, 8);
        int wmax = num(etWatchMax, 12);
        if (wmax < wmin) wmax = wmin;
        cfg.watchMin = wmin;
        cfg.watchMax = wmax;
        cfg.gapSec = num(etGap, 20);
        cfg.adsMax = num(etAds, 20);
        cfg.adWatchSec = num(etAdWatch, 45);
        Cfg.save(this, cfg);

        if (!accEnabled()) {
            Toast.makeText(this, "先开启无障碍服务，否则点不了屏幕", Toast.LENGTH_LONG).show();
            repairAtOnce();
            return;
        }
        if (!AutoService.ready()) {
            Toast.makeText(this, "无障碍开关是开的，但系统没把服务连上，先点「修复」", Toast.LENGTH_LONG).show();
            repairAtOnce();
            return;
        }
        if (!installed(cfg.pkg())) {
            Toast.makeText(this, "手机里没装 " + cfg.appName(), Toast.LENGTH_LONG).show();
            return;
        }
        startedAt = System.currentTimeMillis();
        AutoService.I.startRun();
        tvStatus.setText("运行中…");
    }

    private void doStop() {
        if (AutoService.ready()) AutoService.I.stopRun();
        startedAt = 0;
        tvStatus.setText("已停止");
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            boolean run = AutoService.ready() && AutoService.I.isRunning();
            String want;
            if (run && startedAt > 0) {
                long s = (System.currentTimeMillis() - startedAt) / 1000;
                want = "运行中 · 已跑 " + (s / 60) + " 分 " + (s % 60) + " 秒";
            } else if (!run) {
                want = "待机中";
            } else {
                want = "运行中…";
            }
            if (!want.contentEquals(tvStatus.getText())) tvStatus.setText(want);
            probe();
            UI.postDelayed(this, 1000);
        }
    };

    // ---------------- 日志 ----------------

    @Override
    public void onLog(String line) {
        synchronized (pend) { pend.append(line).append('\n'); }
        if (!flushQueued) {
            flushQueued = true;
            UI.postDelayed(flushLog, 600);
        }
    }

    private final StringBuilder pend = new StringBuilder();
    private boolean flushQueued = false;

    /** 日志批量刷新：每 350ms 刷一次，避免每来一行就动一次界面把主线程拖死（「点不动」的根因） */
    private final Runnable flushLog = new Runnable() {
        @Override public void run() {
            flushQueued = false;
            String add;
            synchronized (pend) {
                add = pend.toString();
                pend.setLength(0);
            }
            if (add.length() == 0 || tvLog == null) return;
            try {
                // 只保留最近一段文字：TextView 里塞几万字会把排版和滚动拖垮（「点不动」的另一个原因）
                String all = tvLog.getText().toString() + add;
                if (all.length() > 6000) all = all.substring(all.length() - 6000);
                tvLog.setText(all);
                svLog.post(new Runnable() {
                    @Override public void run() {
                        try { svLog.fullScroll(View.FOCUS_DOWN); } catch (Throwable ignored) { }
                    }
                });
            } catch (Throwable ignored) { }
        }
    };
}
