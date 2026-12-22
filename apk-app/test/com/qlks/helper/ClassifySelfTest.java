package com.qlks.helper;

import java.lang.reflect.*;

/**
 * v11.2 页面识别逻辑校验（离线，无设备/无 Robolectric）。
 *
 * 它**复用真实的 Cfg 词表**（通过反射读取静态 String[] 常量），
 * 并逐字转写 AutoService.classify() 的分支顺序，对一批代表屏文本断言判定结果。
 * 覆盖的是最易回归的「词表 → 判定」这一段：词表一改，本测试立刻反映。
 * 运行：见 tests\java-classify.ps1（用同一份 android.jar + build\classes 编译并 java 执行）。
 *
 * 重要：本测试是「逻辑镜像」，不是设备上的真机行为验证（本环境无手机）。
 * 它证明判定逻辑本身正确；真机手势/无障碍时序需用户实机复核。
 */
public class ClassifySelfTest {

    // —— 与 AutoService 保持一致的状态码 ——
    static final int P_FEED = 0, P_HOME = 1, P_AD = 2, P_DETAIL = 3,
            P_TASK = 4, P_BLANK = 5, P_UNKNOWN = 6, P_LOADING = 7, P_SYSTEM = 8, P_REWARD = 9;

    static int pass = 0, fail = 0;
    static void ok(String msg, boolean c) {
        if (c) { pass++; System.out.println("  \u2713 " + msg); }
        else { fail++; System.out.println("  \u2717 " + msg); }
    }

    // 反射读取 Cfg 的真实词表
    static String[] arr(String name) throws Exception {
        Field f = Cfg.class.getDeclaredField(name);
        f.setAccessible(true);
        return (String[]) f.get(null);
    }
    static boolean has(String t, String[] ws) {
        for (String w : ws) if (w != null && w.length() > 0 && t.indexOf(w) >= 0) return true;
        return false;
    }
    static int hits(String t, String[] ws) {
        int n = 0; for (String w : ws) if (w != null && w.length() > 0 && t.indexOf(w) >= 0) n++; return n;
    }
    static String firstHit(String t, String[] ws) {
        for (String w : ws) if (w != null && w.length() > 0 && t.indexOf(w) >= 0) return w; return null;
    }

    /** 转写 AutoService.classify() 的判定顺序（task 模式这里固定为 false，模拟纯刷视频场景） */
    static int classify(String t, boolean stale, boolean taskMode) {
        if (t.length() == 0) return stale ? P_LOADING : P_BLANK;
        if (taskMode) return P_TASK;
        if (firstHit(t, SY) != null) return P_SYSTEM;
        if (firstHit(t, RW) != null) return P_REWARD;
        if (firstHit(t, AD) != null) return P_AD;
        int st;
        if (hits(t, FEEDP) >= 2) st = P_FEED;
        else if (firstHit(t, DETS) != null || hits(t, DETM) >= 2) st = P_DETAIL;
        else st = P_UNKNOWN;
        // 与生产一致：stale 时「看着像视频流」不算数，降级 P_LOADING
        if (stale && st == P_FEED) st = P_LOADING;
        return st;
    }
    static boolean needsUser(int st) {
        return st == P_UNKNOWN || st == P_LOADING || st == P_SYSTEM || st == P_REWARD;
    }

    static String[] SY, RW, AD, FEEDP, DETS, DETM;

    /** 读真实源码，确认生产代码里确有这几处关键修复——防止「镜像测过了但生产没改」的假绿。 */
    static void assertProdHas(String src, String needle, String label) {
        ok("生产源码含「" + label + "」", src.contains(needle));
    }

    public static void main(String[] args) throws Exception {
        SY = arr("SYSTEM_MARK"); RW = arr("REWARD_MARK"); AD = arr("AD_STRONG");
        FEEDP = arr("FEED_POS"); DETS = arr("DETAIL_STRONG"); DETM = arr("DETAIL_MARK");

        System.out.println("—— 生产源码一致性（镜像非自证）——");
        String prod;
        try {
            prod = new String(java.nio.file.Files.readAllBytes(
                    java.nio.file.Paths.get("src/com/qlks/helper/AutoService.java")),
                    java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) { prod = ""; System.out.println("  (跳过：读不到源码 " + e.getMessage() + ")"); }
        if (prod.length() > 0) {
            assertProdHas(prod, "stale ? P_LOADING : P_BLANK", "空屏不再默认 feed");
            assertProdHas(prod, "st = P_UNKNOWN", "未知兜底不再 feed");
            assertProdHas(prod, "stale && st == P_FEED", "stale 降级 loading");
            assertProdHas(prod, "needsUser(st) || st == P_BLANK", "doFeed 需人工闸门");
            assertProdHas(prod, "firstHit(t, Cfg.REWARD_MARK)", "classify 先判奖励");
            assertProdHas(prod, "firstHit(t, Cfg.SYSTEM_MARK)", "classify 先判系统弹窗");
        }

        System.out.println("—— 词表完整性 ——");
        ok("REWARD_MARK 非空且 >=8 词", RW != null && RW.length >= 8);
        ok("SYSTEM_MARK 非空且 >=8 词", SY != null && SY.length >= 8);
        ok("REWARD 无裸词「广告」", !java.util.Arrays.asList(RW).contains("广告"));
        ok("SYSTEM 无裸词「升级」(只有长短语)", java.util.Arrays.stream(SY).noneMatch(x -> x.equals("升级") || x.equals("安装")));
        ok("REWARD 与 SYSTEM 词表无重叠", java.util.Arrays.stream(RW).noneMatch(x -> java.util.Arrays.asList(SY).contains(x)));

        System.out.println("—— 根因 1：空屏绝不等于视频流 ——");
        ok("空屏+新鲜 → P_BLANK", classify("", false, false) == P_BLANK);
        ok("空屏+超时 → P_LOADING", classify("", true, false) == P_LOADING);
        ok("空屏 ≠ P_FEED", classify("", true, false) != P_FEED && classify("", false, false) != P_FEED);

        System.out.println("—— 根因 2：未知页绝不默认 P_FEED ——");
        int unk = classify("一段跟金币广告详情都没关系的过渡文字啊", false, false);
        ok("无正向特征的杂页 → P_UNKNOWN", unk == P_UNKNOWN);
        ok("无正向特征的杂页 ≠ P_FEED", unk != P_FEED);
        ok("P_UNKNOWN 标记为需人工", needsUser(unk));

        System.out.println("—— 根因 3：stale 传播，过期画面的视频流判定降级 ——");
        String feedish = "推荐 关注 同城 热门";   // FEED_POS 命中 >=2
        ok("正常刷到正向视频流词(新鲜) → P_FEED", classify(feedish, false, false) == P_FEED);
        int staleFeed = classify(feedish, true, false);
        ok("同样的画面但读屏超时 → P_LOADING(降级)", staleFeed == P_LOADING);
        ok("stale 视频流判定 ≠ P_FEED(不会被拿去盲刷)", staleFeed != P_FEED);

        System.out.println("—— 约束：签到/领奖/补贴/活动 → 识别为需人工，暂停 ——");
        String sign = "每日签到 已连续签到3天 开心收下";
        ok("签到弹窗 → P_REWARD", classify(sign, false, false) == P_REWARD);
        ok("签到弹窗需人工", needsUser(classify(sign, false, false)));
        String subsidy = "领夜宵补贴啦 5秒后可领取";
        ok("补贴领奖弹窗 → P_REWARD(不再当普通广告盲关)", classify(subsidy, false, false) == P_REWARD);
        String task = "做任务赚金币 看视频领金币";
        ok("做任务领奖页 → P_REWARD", classify(task, false, false) == P_REWARD);

        System.out.println("—— 约束：系统弹窗 → 识别为需人工 ——");
        String perm = "允许「快手」使用麦克风? 始终允许 / 仅在使用中允许";
        ok("系统权限弹窗 → P_SYSTEM", classify(perm, false, false) == P_SYSTEM);
        String upd = "发现新版本 v12.3.0 立即升级";
        ok("系统更新弹窗 → P_SYSTEM", classify(upd, false, false) == P_SYSTEM);

        System.out.println("—— 不破坏既有：真广告关浮层 + 详情页 + 任务模式 ——");
        String ad = "跳过广告 3秒后可关闭";
        ok("纯广告(无领奖词) → P_AD(沿用原关浮层逻辑)", classify(ad, false, false) == P_AD);
        ok("P_AD 不计入 needsUser(广告浮层走原有 dismissOverlay)", !needsUser(classify(ad, false, false)));
        String detail = "加入购物车 立即购买";
        ok("商品详情页 → P_DETAIL", classify(detail, false, false) == P_DETAIL);
        ok("task 模式强制 P_TASK", classify(sign, false, true) == P_TASK);

        System.out.println("========================================");
        System.out.println("结果：" + pass + " 通过 / " + fail + " 失败");
        if (fail > 0) System.exit(1);
    }
}
