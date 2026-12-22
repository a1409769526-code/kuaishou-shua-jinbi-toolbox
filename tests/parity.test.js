// tests/parity.test.js —— 向后兼容对照：新 ui.classify 在「旧代码有确定判断」的场景下，
// 必须给出与旧 classify **完全相同的字符串**；只在旧版「不安全兜底」处变安全。
// 这保证 Phase A 不改变 engine 运行时行为（真正的暂停在 Phase B 由 classifyEx 实现）。
'use strict';
process.env.KS_DRY = '1';                 // 关掉 vision 真截图分支，纯逻辑
const bot = { H: 2400, W: 1080, cfg: {} };
const { classify } = require('../core/ui');
const mk = (arr) => ({ ok: true, lines: arr.map(([t, ry]) => ({ t, cy: Math.round(bot.H * ry), cx: 500 })), text: arr.map(a => a[0]).join(' ') });

// 旧 ui.js classify 的真实期望值（逐条来自审计核对过的旧逻辑）
const cases = [
  ['视频流-全屏观看', mk([['全屏观看', 0.5], ['推荐', 0.96], ['关注', 0.96]]), 'feed'],
  ['视频流-点击重播', mk([['点击重播', 0.5]]), 'feed'],
  ['空屏', mk([]), 'blank'],
  ['权限框', mk([['是否允许发送通知', 0.5], ['拒绝', 0.6], ['允许', 0.6]]), 'perm'],
  ['再按一次退出', mk([['再按一次返回键退出', 0.5]]), 'exitPrompt'],
  ['直播间', mk([['小时榜', 0.2], ['为主播', 0.3]]), 'live'],
  ['广告', mk([['跳过广告 5', 0.1]]), 'ad'],
  ['危险落地页', mk([['下载', 0.2], ['安装', 0.3], ['应用商店', 0.4]]), 'danger'],
  ['个人主页', mk([['粉丝', 0.3], ['作品', 0.4], ['快手号', 0.2]]), 'profile'],
  ['任务页', mk([['任务中心', 0.2], ['赚金币', 0.3], ['任务', 0.4]]), 'earn'],
  ['详情页', mk([['加入购物车', 0.9], ['立即购买', 0.85]]), 'detail'],
];
let pass = 0, fail = 0;
for (const [n, s, want] of cases) {
  const got = classify(bot, s);
  if (got === want) { pass++; console.log(`  ✓ ${n} → ${got}（与旧版一致）`); }
  else { fail++; console.log(`  ✗ ${n} → 旧版应 ${want}，新版 ${got}`); }
}
// 旧版兜底=detail；新版对「无任何信号杂页」仍映射 detail（Phase A 行为不变，Phase B 才会因 classifyEx 暂停）
const junk = classify(bot, mk([['随便一段无特征文字', 0.5]]));
if (junk === 'detail') { pass++; console.log('  ✓ 未知杂页 Phase A 仍映射 detail（向后兼容，未改运行时行为）'); }
else { fail++; console.log(`  ✗ 未知杂页应映射 detail，实际 ${junk}`); }
console.log(`\n结果：${pass} 通过 / ${fail} 失败\n`);
process.exit(fail ? 1 : 0);
