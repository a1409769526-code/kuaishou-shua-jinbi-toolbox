// tests/pages.test.js —— core/pages.js 纯识别器的离线回放测试（零设备、零网络、零成本）
// 运行：node tests/pages.test.js
// 覆盖用户要求 14 类 + 审计 I 节重点：UNKNOWN 不误入 feed / 活动页不误入视频 /
// 广告页不误入视频 / 识别失败不继续执行（actionable=false 或 requiresUser=true）。
'use strict';
const P = require('../core/pages');

let pass = 0, fail = 0;
const H = 2400;
const mk = (arr) => ({ ok: true, lines: arr.map(([t, ry]) => ({ t, cy: Math.round(H * ry), cx: 500 })), text: arr.map(a => a[0]).join(' ') });

function chk(name, s, expect, opts) {
  const r = P.classify(s, Object.assign({ H }, opts || {}));
  const ok = r.state === expect;
  if (ok) { pass++; console.log(`  ✓ ${name} → ${r.state}  (${r.reason})`); }
  else { fail++; console.log(`  ✗ ${name} → 期望 ${expect}，实际 ${r.state}  (${r.reason})`); }
  return r;
}
function check(cond, name) {
  if (cond) { pass++; console.log(`  ✓ ${name}`); }
  else { fail++; console.log(`  ✗ ${name}`); }
}

console.log('\n== 1. 正常视频页（正向信号）==');
let r = chk('全屏观看', mk([['全屏观看', 0.5], ['@创作者', 0.7], ['推荐', 0.96], ['关注', 0.96]]), 'feed');
check(r.actionable, 'feed 可操作');
check(r.confidence >= 0.6, 'feed 置信度≥0.6');

console.log('\n== 2. 首页（打开即首页型 App，美团）==');
chk('美团首页(外卖+买菜)', mk([['外卖', 0.2], ['买菜', 0.25], ['扫一扫', 0.2], ['我的订单', 0.3]]), 'home', { homeApp: true });
chk('视频流里带团购词不误判首页', mk([['全屏观看', 0.5], ['团购优惠', 0.4], ['推荐', 0.96], ['关注', 0.96]]), 'feed', { homeApp: true });

console.log('\n== 3. 任务页面 ==');
r = chk('任务中心', mk([['任务中心', 0.1], ['赚金币', 0.2], ['每日签到', 0.3], ['去赚钱', 0.96]]), 'task');
check(r.requiresUser, '任务页 requiresUser=true（识别即暂停交人工）');
check(r.state !== 'feed', '任务页 ≠ feed');

console.log('\n== 4. 广告页面 ==');
r = chk('跳过广告', mk([['跳过广告 5', 0.1], ['广告 1/3', 0.5]]), 'ad');
check(r.requiresUser, '广告页 requiresUser=true');
check(r.state !== 'feed', '★广告页绝不落入 feed');
chk('秒后可关闭', mk([['15秒后可关闭', 0.1], ['立即体验', 0.6]]), 'ad');

console.log('\n== 4b. 领奖浮层（与广告分表，不误当广告盲点）==');
r = chk('更快拿奖', mk([['我要更快拿奖', 0.5], ['直接点击并浏览广告详情', 0.7]]), 'reward');
check(r.requiresUser, '领奖浮层 requiresUser=true');
check(r.state !== 'feed', '★领奖浮层绝不落入 feed');

console.log('\n== 5. 活动页面（无正向 feed 信号 → 不得当视频刷）==');
r = chk('活动页(红包/抽奖文案，无tab无全屏观看)', mk([['集卡瓜分红包', 0.3], ['立即开启好运', 0.5], ['活动规则', 0.7]]), 'unknown');
check(r.state !== 'feed', '★活动页绝不默认视频流');
check(r.actionable === false, '★活动页 actionable=false（无证据不执行）');

console.log('\n== 6. 详情页面 ==');
chk('商品详情(立即购买)', mk([['立即购买', 0.9], ['加入购物车', 0.85], ['店铺首页', 0.2]]), 'detail');
chk('短剧详情(选集+倍速)', mk([['选集', 0.2], ['倍速', 0.25], ['清屏', 0.2]]), 'detail');

console.log('\n== 7/8. 空白 vs 加载中（必须与「读屏失败/过渡帧」区分，且不落到 feed）==');
r = chk('空屏+上一屏是feed(旧版会误判feed)', mk([]), 'loading', { prev: 'feed' });
check(r.state !== 'feed', '★空屏绝不维持 feed（审计 D1 实锤点）');
check(r.actionable === false, '★空屏 actionable=false');

console.log('\n== 9. 系统弹窗 ==');
chk('退出确认', mk([['确定要退出快手吗？', 0.5], ['确定', 0.6], ['取消', 0.6]]), 'system_dialog');
r = chk('系统权限框', mk([['是否允许快手发送通知', 0.5], ['拒绝', 0.6], ['允许', 0.6]]), 'perm');
check(r.state === 'perm', '权限框=perm');

console.log('\n== 10. 未知页面（核心不变量）==');
r = chk('无信号杂页', mk([['随便一段没有任何已知特征的文字', 0.4]]), 'unknown');
check(r.state === 'unknown', '★未知=unknown，绝不=feed');
check(r.actionable === false, '★未知不可操作');
check(r.requiresUser === true, '★未知需交人工');

console.log('\n== 11. 页面快速切换（空屏=loading，不是 feed）==');
chk('切换瞬间读空', mk([]), 'loading', { prev: 'ad' });

console.log('\n== 12. 节点读取失败（ok:false + screencap error → net_error，不可操作）==');
r = P.classify({ ok: false, lines: [], text: '', error: 'screencap failed' }, { H });
check(r.state === 'net_error', '截图失败=net_error');
check(r.actionable === false, '★读屏失败不可执行操作');

console.log('\n== 13. OCR 识别失败（→ ocr_fail，不重启不盲操作）==');
r = P.classify({ ok: false, lines: [], text: '', error: 'ocr timeout' }, { H });
check(r.state === 'ocr_fail', 'OCR失败=ocr_fail');
check(r.requiresUser === true, '★OCR失败交人工，绝不 launch/盲点');

console.log('\n== 14. 识别超时 / 复用旧画面（stale → unknown）==');
r = P.classify({ ok: false, lines: [], text: '', error: 'ocr not started' }, { H, stale: true });
check(r.state === 'ocr_fail' && r.stale, 'stale 传播到结果');
r = P.classify(mk([]), { H, stale: true });
check(r.state === 'unknown', '★空屏+stale → unknown（审计 H：stale 阻断）');

console.log('\n== 不变量汇总扫描：任何状态都不得在「无正向 feed 信号」时返回 feed ==');
const tricky = [
  ['空屏(prev=feed)', mk([]), { prev: 'feed' }],
  ['活动页', mk([['开宝箱得金币', 0.3], ['立即开启', 0.5]]), {}],
  ['广告浮层盖视频', mk([['跳过广告', 0.1], ['全屏观看', 0.5], ['推荐', 0.96], ['关注', 0.96]]), {}],
  ['领奖浮层', mk([['再看15秒可得金币', 0.5]]), {}],
  ['未知', mk([['乱七八糟的新版页面', 0.5]]), {}],
];
for (const [n, s, o] of tricky) {
  const rr = P.classify(s, Object.assign({ H }, o));
  // 广告浮层盖在视频上：即便画面里有「全屏观看」，广告硬信号优先级更高，必须判 ad 不误刷
  if (n === '广告浮层盖视频') check(rr.state === 'ad', n + ' 优先判 ad 而非 feed');
  else check(rr.state !== 'feed', n + ' 未误入 feed（=' + rr.state + '）');
}

console.log(`\n结果：${pass} 通过 / ${fail} 失败\n`);
process.exit(fail ? 1 : 0);
