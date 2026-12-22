package com.qlks.helper;

import android.content.Context;
import android.content.SharedPreferences;

/** 界面设置（存 SharedPreferences），执行线程启动时读一次 */
public class Cfg {
    public String appKey = "kuaishou";
    public boolean tasks = true;
    public boolean chest = true;
    public boolean ads = true;
    public boolean feed = true;
    /** v11.38：看视频打卡——打卡页「观看精彩视频（N/6）」点「去观看」看视频，看完自动完成打卡 */
    public boolean videoCheckin = false;
    public boolean loop = false;
    public int swipes = 12;
    /** 每条视频停留时间：在 [watchMin, watchMax] 秒里随机（用户要求两个范围可自己调） */
    public int watchMin = 8;
    public int watchMax = 12;
    /** 循环模式下每轮之间的休息秒数（App 里可调） */
    public int gapSec = 6;
    public int adsMax = 20;
    public int adWatchSec = 45;

    public static final String[] KEYS = {"kuaishou", "douyin", "volcano", "meituan", "hema", "hongguo"};
    public static final String[] NAMES = {"快手极速版", "抖音极速版", "抖音火山版", "美团", "河马剧场", "红果免费短剧"};
    public static final String[] PKGS = {"com.kuaishou.nebula", "com.ss.android.ugc.aweme.lite", "com.ss.android.ugc.live", "com.sankuai.meituan", "com.dz.hmjc", "com.phoenix.read"};
    /** 每个 App 支持哪些功能：下标同 KEYS，值为 tasks,chest,ads,feed,videoCheckin 支持位 */
    public static final boolean[][] SUPPORT = {
            {true, true, true, true, true},    // 快手：全功能（含看视频打卡）
            {false, true, false, true, false},  // 抖音
            {false, false, false, true, false},  // 抖音火山版：只有刷视频（它的红包在视频流里，没有独立宝箱页）
            {false, false, false, true, false}, // 美团
            {true, false, false, true, false},  // 河马
            {false, false, false, true, false}  // 红果短剧：纯刷
    };

    /** 这个 App 有没有「金币任务页」（美团只有视频，它视频流里的「去看看」按钮会被误当成任务按钮） */
    public static boolean hasTask(String key) {
        int i = idxOf(key);
        if (i < 0 || i >= SUPPORT.length) return true;
        return SUPPORT[i][0];
    }

    /** 打开后还得先点一下底栏才进「视频流」的 App：返回入口词；null/空 = 打开就是视频流 */
    public static String[] feedEntryOf(String key) {
        // 美团：打开是首页（外卖/团购），底栏第二个图标才是「视频」，不点进去刷的都是首页
        if ("meituan".equals(key)) return new String[]{"视频", "小视频", "短视频"};
        return null;
    }

    /** 底栏入口的兜底相对坐标 {x/W, y/H}；null = 该 App 不需要 */
    public static float[] feedEntryRelOf(String key) {
        // 美团底栏：推荐 视频 小团 购物车 我的 ——「视频」实测中心 (378,2716) / 屏幕 1260x2800
        if ("meituan".equals(key)) return new float[]{0.30f, 0.968f};
        return null;
    }

    public static String nameOf(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return NAMES[i];
        return key;
    }

    public static String pkgOf(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return PKGS[i];
        return PKGS[0];
    }

    public static int idxOf(String key) {
        for (int i = 0; i < KEYS.length; i++) if (KEYS[i].equals(key)) return i;
        return 0;
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("qlks", Context.MODE_PRIVATE);
    }

    public static Cfg load(Context c) {
        SharedPreferences p = sp(c);
        Cfg g = new Cfg();
        g.appKey = p.getString("appKey", "kuaishou");
        g.tasks = p.getBoolean("tasks", true);
        g.chest = p.getBoolean("chest", true);
        g.ads = p.getBoolean("ads", true);
        g.feed = p.getBoolean("feed", true);
        g.videoCheckin = p.getBoolean("videoCheckin", false);
        g.loop = p.getBoolean("loop", false);
        g.swipes = p.getInt("swipes", 12);
        g.watchMin = p.getInt("watchMin", 8);
        g.watchMax = p.getInt("watchMax", 12);
        g.gapSec = p.getInt("gapSec", 6);
        g.adsMax = p.getInt("adsMax", 20);
        g.adWatchSec = p.getInt("adWatchSec", 45);
        if (g.swipes < 0) g.swipes = 0;
        if (g.watchMin < 3) g.watchMin = 3;
        if (g.watchMax < g.watchMin) g.watchMax = g.watchMin;
        if (g.gapSec < 0) g.gapSec = 0;
        if (g.adsMax < 1) g.adsMax = 1;
        if (g.adWatchSec < 10) g.adWatchSec = 10;
        // v11.39：加载时按 SUPPORT 矩阵归一化——旧版本残留 / 广播塞进来的不支持功能（如给抖音勾了任务/视频打卡）
        // 在这里统一清掉，保证界面置灰显示与实际运行一致（MainActivity.onCreate / doStart / AutoService.loop 都走 load）。
        int si = idxOf(g.appKey);
        if (si >= 0 && si < SUPPORT.length) {
            boolean[] s = SUPPORT[si];
            if (!s[0]) g.tasks = false;
            if (!s[1]) g.chest = false;
            if (!s[2]) g.ads = false;
            if (!s[3]) g.feed = false;
            if (!s[4]) g.videoCheckin = false;
        }
        return g;
    }

    public static void save(Context c, Cfg g) {
        sp(c).edit()
                .putString("appKey", g.appKey)
                .putBoolean("tasks", g.tasks)
                .putBoolean("chest", g.chest)
                .putBoolean("ads", g.ads)
                .putBoolean("feed", g.feed)
                .putBoolean("videoCheckin", g.videoCheckin)
                .putBoolean("loop", g.loop)
                .putInt("swipes", g.swipes)
                .putInt("watchMin", g.watchMin)
                .putInt("watchMax", g.watchMax)
                .putInt("gapSec", g.gapSec)
                .putInt("adsMax", g.adsMax)
                .putInt("adWatchSec", g.adWatchSec)
                .apply();
    }

    public String pkg() {
        return pkgOf(appKey);
    }

    public String appName() {
        return nameOf(appKey);
    }

    // ---------------- 词表 ----------------

    /** 绝对不点的按钮（花钱 / 装 App / 绕开玩法 / v11.32 购买类一律加进来） */
    public static final String[] DANGER = {
            "快速通", "立即下载", "点击下载", "下载并安装", "安装", "开通会员", "立即开通",
            "支付", "充值", "首充", "免密", "开通免密", "提现", "绑定银行卡", "授权登录",
            "跳过今日任务", "放弃", "清空", "卸载",
            "立即确认", "提取", "兑换", "认证", "到账", "绑卡", "实名", "领取权益",
            "打开App", "去体验", "了解详情", "查看详情", "允许", "同意",
            // v11.32：购买/下单类（用户明确要求：有购买界面的绝对不能点）
            "立即购买", "去购买", "马上购买", "立即抢购", "去抢购", "马上抢", "立即下单", "去下单",
            "加入购物车", "提交订单", "立即支付", "确认支付", "去支付", "收货地址", "去结算",
            "立即打开", "立即查看", "打开应用", "去安装"
    };

    /** 常见弹窗/浮层的关闭词 */
    public static final String[] CLOSERS = {
            "关闭", "关闭广告", "以后再说", "我知道了", "知道啦", "暂不", "暂不需要", "取消",
            "不再提示", "下次再说", "跳过", "跳过广告", "残忍离开", "先逛逛", "随便逛逛"
    };

    /** 进入金币任务页的入口词 */
    public static final String[] EARN_ENTRY = {
            "去赚钱", "赚金币", "领金币", "现金收益", "金币", "赚钱", "任务中心", "福利"
    };

    /** 任务页里可点的事 */
    public static final String[] TASK_DO = {
            "领取", "立即领取", "去领取", "收下", "去完成", "去观看", "去逛逛", "去浏览",
            "立即查看", "开宝箱", "领奖励", "签到", "去签到", "看视频", "领金币", "去参与"
    };

    /** 判定「广告播完了 / 已领取」 */
    public static final String[] AD_DONE = {
            "已成功领取", "领取成功", "恭喜获得", "金币已到账", "已完成", "明天再来", "明日可领"
    };

    /** 判定当前是广告页 */
    public static final String[] AD_PAGE = {
            "广告", "跳过广告", "跳过", "剩余", "秒后可关闭", "了解详情", "点击了解更多"
    };

    // ================= v11.0 页面状态识别用词表 =================

    /** 首页那屏才有的词（必须命中 >= 2 个才算「这是首页」，单命中会误判美食类视频） */
    public static final String[] HOME_MARK = {
            // v11.1：只留「首页功能区/底栏」才会有的结构性词。
            // 「美食」「团购」这类必须去掉 —— 美团视频流里的字幕和底部团购卡片全是这两个词，
            // 用户 1.mp4 里就是它们凑够 2 个把视频流判成首页，然后盲点去开了团购详情页。
            "外卖", "买菜", "超市", "酒店", "民宿", "门票", "看病买药",
            "我的订单", "全部服务", "扫一扫", "骑行", "火车票", "限时秒杀"
    };

    /**
     * 强「广告 / 领奖浮层」信号：这些词在正常视频流里不会出现，
     * 一旦读到就说明压在视频上的那张广告/领奖页还没关。
     * 注意不能收裸「广告」「跳过」「领取」——金币任务页里到处都是。
     */
    public static final String[] AD_STRONG = {
            "跳过广告", "关闭广告", "跳过此广告", "秒后可关闭", "后可关闭",
            // v11.33：删掉裸「再看」「继续观看」——普通视频/直播的字幕会带这两个词，
            // 整个视频流被判成广告页一直按返回（用户错4 反馈「把视频当广告一直点返回」）。
            // 结算浮层「再看1个」由 waitAd 自己的文字分支处理，不依赖这张表。
            "换一个广告", "s后可领取", "秒后可领取", "后可领取",
            "领晚饭", "领午饭", "领早饭", "领夜宵", "夜宵补贴", "补贴啦", "限时补贴", "领取补贴", "饭补"
    };

    /**
     * v11.2 审计修复：把「签到 / 领奖 / 补贴 / 活动」这类**奖励**信号从「关广告浮层」里单拆出来。
     * AD_STRONG 以前把广告跳过词和领奖词混在一起，导致领奖/签到页被当成普通广告盲关，
     * 与「遇签到/活动/奖励页须识别并暂停交人工、不自动领奖」的规则冲突。
     * 这些词是奖励弹窗的结构性短语，几乎不会出现在正常视频字幕里（误判率低）。
     * classify() 会在 AD 之前先判 REWARD，命中即归 P_REWARD（needsUser → 暂停交人工）。
     */
    public static final String[] REWARD_MARK = {
            "s后可领取", "秒后可领取", "后可领取",
            "领晚饭", "领午饭", "领早饭", "领夜宵", "夜宵补贴", "补贴啦", "限时补贴", "领取补贴", "饭补",
            "立即签到", "去签到", "签到成功", "签到领取", "开心收下", "拆红包",
            "领取奖励", "明日再领", "宝箱已装满", "继续点击领奖", "看视频领金币", "做任务赚金币"
    };

    /**
     * v11.2 审计修复：系统级弹窗（权限 / 更新 / 网络 / 安装）信号。
     * 这些是 OS 或 App 弹在视频流之上的对话框，既不是视频流也不该被盲点（误点可能改系统设置），
     * 命中即归 P_SYSTEM（needsUser → 暂停交人工）。只用**结构性长短语**，避免裸词误伤视频内容。
     */
    public static final String[] SYSTEM_MARK = {
            "始终允许", "仅在使用中允许", "拒绝并阻止", "同意用户协议", "同意隐私",
            "发现新版本", "立即升级", "升级新版本", "版本更新",
            "无网络连接", "网络异常", "连接失败", "重新加载", "加载失败",
            "系统设置", "授予权限", "悬浮窗权限", "后台运行权限", "立即安装", "安装应用"
    };

    /**
     * 详情页的「强特征」：只要命中一个就基本可以确定这一屏不是视频流。
     * 这些词只会在商品页 / 短剧页出现，视频字幕里几乎不会有。
     */
    public static final String[] DETAIL_STRONG = {
            "加入购物车", "立即购买", "立即预订", "点击免费看短剧", "店铺首页",
            // v11.1：美团团购/收银台/商品详情页（用户视频 1.mp4 里卡 40 秒那页就是它）。
            // 这页没有「立即购买」，只有「提交订单 / 立即抢 / 商品总价 / 支付方式」，以前判成视频流就一直滑它。
            "提交订单", "立即抢", "商品总价", "支付方式", "找人代付", "加速理赔", "团购优惠"
    };

    /**
     * v11.32 购买/收银台页面级强词：命中任何一个就整页判定为「购买页」，
     * 绝不点这页上的任何按钮（包括看着像关闭的），一律按返回退出。
     * 用户 2026-12-01 明确要求：识别是商品有购买界面的，禁止购买，绝对不能乱点。
     */
    public static final String[] BUY_MARK = {
            "立即购买", "加入购物车", "提交订单", "商品总价", "立即抢购", "马上购买",
            "确认支付", "立即支付", "收货地址", "购物车结算", "0元购", "先用后付",
            "自由购", "货到付款", "宝贝详情", "立即0元"
    };

    /**
     * 详情页的「弱特征」：必须同时命中 2 个以上才算。
     * 单个太容易误伤了——抖音视频里带小黄车的会显示「已选」，抖音顶栏还有「商城」。
     * 注意：绝对不要收「直播间 / 正在直播 / 直播中」——视频流里就有一条
     * 「点击进入直播间」的直播卡片，收了它整个视频流都会被误判成详情页（v11.0 第一次实测踩到）。
     */
    /** 美团底栏专属词：视频区是全屏、底栏消失，能读到这些就说明人在首页 */
    public static final String[] MT_BOTTOM = { "小团", "我的订单", "扫一扫" };   // v11.1：去掉「购物车」——商品详情页也有购物车图标，会误判首页

    public static final String[] DETAIL_MARK = {
            "已选", "规格", "用户评价", "图文详情", "选集", "第1集", "倍速", "清屏", "全屏观看",
            "全部评论", "条评论", "已售", "月售", "起送"
    };
    /**
     * 视频流「正向特征」：抖音/快手/火山的主视频页一定同时挂着顶部或底部这几个 tab。
     * 命中 2 个以上就优先判成视频流——比「找详情页特征词」可靠得多，
     * 因为详情页里不会同时出现「首页 + 朋友 + 推荐 + 关注」这一整套。
     */
    public static final String[] FEED_POS = {
            "首页", "朋友", "推荐", "精选", "关注", "同城", "发现"
    };
    /** 关广告时按优先级可以点的词（越靠前越安全；「继续观看」是让广告播完，不是关掉，所以排后面） */
    public static final String[] AD_CLOSE_WORDS = {
            "跳过广告", "关闭广告", "跳过此广告", "跳过", "关闭",
            "我知道了", "知道了", "知道啦", "以后再说", "下次再说", "暂不开启", "不用了",
            "残忍离开", "先逛逛", "随便逛逛", "开心收下", "开心领取", "领取成功"
            // v11.0：删掉「继续观看」—— 它只会让人继续看广告，不是关闭；关这种弹窗要点右上角的 ×（close_view）
    };
}