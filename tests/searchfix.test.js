// tests/searchfix.test.js —— 「上滑到搜索框→不动了」修复回归守卫
// 覆盖三件事（全部基于真实/复现文本，非 mock 期望）：
//   1) 真实搜索落地页文本 → pages.classify = search / actionable / needsUser=false / legacy=detail
//   2) engine 静止分支所用的 safeLook 选项({handoff:[],maxUncertain:99}) 下：
//        search → 不 stop 不 wait（交回 watchFeed 走 BACK 恢复，不再结束整轮）
//        unknown → wait 而非 stop（watchFeed 走脱困 continue，不再因 uncertain 满 3 终止）
//   3) feed 页带「相关搜索·xxx」chip 绝不被误判 search（防 feed→search→BACK 空转）
// 注：watchFeed 是含 grab/diff 的整轮循环，这里测其分支所用的「识别+safeLook 契约」，
//     不伪造整轮断言。整轮行为另由真机 live-probe 实测（见交付报告）。
'use strict';
process.env.KS_DRY = '1';
const u = require('../core/ui');
const PAGES = require('../core/pages');
const { safeLook } = require('../core/engine');

let pass = 0, fail = 0;
const ok = (m, c) => { if (c) { pass++; console.log('  ✓ ' + m); } else { fail++; console.log('  ✗ ' + m); } };
const L = (t, cy) => ({ t, cx: 540, cy: cy === undefined ? 1200 : cy });

// 真机复现的搜索落地页文本（logs/search1.xml 的 OCR 文本节点 + content-desc）
const searchScreen = { ok: true, lines: [L('小跳蛙'), L('搜索'), L('抖音热榜'), L('兰州榜'), L('直播榜'), L('团购榜'), L('品牌榜'), L('语音搜索')] };
// feed 带相关搜索 chip（绝不能判成 search）
const feedWithRelatedChip = { ok: true, lines: [L('全屏观看'), L('相关搜索·兰州旅游攻略'), L('相关搜索·今日热点'), L('首页'), L('朋友'), L('消息'), L('我')] };
// 普通 feed 屏
const feedScreen = { ok: true, lines: [L('全屏观看'), L('点赞'), L('评论'), L('首页'), L('朋友'), L('消息'), L('我')] };
const unknownScreen = { ok: true, lines: [L('乱七八糟的过渡画面XYZ'), L('嗯')] };
const dangerScreen = { ok: true, lines: [L('立即下载'), L('安全安装'), L('应用介绍'), L('用户评分4.8'), L('版本更新'), L('88MB'), L('开发者 某某科技有限公司'), L('隐私政策')] };

function makeBot(screens, extra) {
  const b = new u.Bot(Object.assign({ serial: 'test', W: 1080, H: 2310, pkg: 'com.ss.android.ugc.aweme.lite', dry: true, log: () => {}, shotDir: '' }, extra || {}));
  let i = 0;
  b.see = async () => { const f = screens[Math.min(i, screens.length - 1)]; i++; return f; };
  b.calls = { back: 0, launch: 0, swipeUp: 0, tap: 0, tapRel: 0 };
  ['back', 'launch', 'swipeUp', 'tap', 'tapRel'].forEach((n) => { b[n] = () => { b.calls[n]++; }; });
  b.notes = []; b.notify = (m) => b.notes.push(m);
  return b;
}

(async () => {
  console.log('—— 1. 搜索落地页识别 ——');
  let ex = PAGES.classify(searchScreen, { W: 1080, H: 2310 });
  ok('真实搜索页 → state=search', ex.state === 'search');
  ok('搜索页 → actionable=true（可恢复，非需人工）', ex.actionable === true && ex.requiresUser === false);
  ok('搜索页 → legacy=detail（旧消费方仍走原脱困）', PAGES.toLegacy(ex.state) === 'detail');
  ok('搜索页 confidence ≥ 0.6', ex.confidence >= 0.6);

  console.log('—— 2. watchFeed 所用 safeLook 选项不再结束整轮 ——');
  // search：用静止分支同参数 {handoff:[],maxUncertain:99}
  let b = makeBot([searchScreen]);
  let g = await safeLook(b, () => {}, '静止', null, { handoff: [], maxUncertain: 99 });
  ok('search → safeLook 不 stop（交回 watchFeed 走 BACK 恢复）', g.stop === false);
  ok('search → safeLook 不 wait 卡死', g.wait === false);
  ok('search → state=search', g.ex.state === 'search');

  // unknown：watchFeed 现在也走脱困 continue，不再因 uncertain 满 3 直接 stop（关键：maxUncertain:99）
  b = makeBot([unknownScreen, unknownScreen, unknownScreen]);
  g = await safeLook(b, () => {}, '静止', null, { handoff: [], maxUncertain: 99 });
  ok('unknown×1（新选项）→ wait 不 stop（交给脱困，不结束整轮）', g.stop === false && g.wait === true);

  // danger：识别正确（requiresUser），watchFeed 据此硬停整轮交人工
  b = makeBot([dangerScreen]);
  g = await safeLook(b, () => {}, '静止', null, { handoff: [], maxUncertain: 99 });
  ok('danger → state=danger（watchFeed 命中需人工态硬停）', g.ex.state === 'danger');

  console.log('—— 3. 防误判不变量 ——');
  // feed 带相关搜索 chip 不能判成 search
  ex = PAGES.classify(feedWithRelatedChip, { W: 1080, H: 2310 });
  ok('feed 带「相关搜索」chip → 仍不是 search', ex.state !== 'search');
  ok('feed 带「相关搜索」chip → 判为 feed', ex.state === 'feed');
  // 纯 feed 仍 feed
  ex = PAGES.classify(feedScreen, { W: 1080, H: 2310 });
  ok('普通 feed → state=feed（无 search 回归）', ex.state === 'feed');
  // 搜索页单独「热榜」词（榜单成排）才算，单个裸词不误判：构造只含一个非结构词
  ex = PAGES.classify({ ok: true, lines: [L('首页'), L('推荐'), L('关注'), L('商城')] }, { W: 1080, H: 2310 });
  ok('仅顶栏无搜索结构词 → 非 search', ex.state !== 'search');

  console.log('========================================');
  console.log(`结果：${pass} 通过 / ${fail} 失败`);
  process.exit(fail ? 1 : 0);
})();
