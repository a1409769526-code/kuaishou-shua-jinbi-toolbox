// tests/engine.test.js —— 页面识别安全闸离线测试（零设备、零点击副作用）
// 用真实 Bot(dry:true) 注入 fixture 屏 + spy 动作方法，验证 engine.safeLook /
// ui.escapeToFeed 的「识别不确定即暂停、读屏失败绝不 launch 重启」行为。
// 关键不变量（与用户硬约束对齐）：
//   未知/加载中/读屏失败  → 不盲操作；连续 3 次 → 停止交人工；读屏失败绝不 launch。
//   广告/任务/活动/奖励页 → handoff：stop=true + notify 交人工，不自动点。
//   真 feed              → 可操作。
//   pauseForUser=false   → 退回旧行为（见 parity.test.js）。
'use strict';
process.env.KS_DRY = '1';
const fs = require('fs');
const os = require('os');
const path = require('path');
const u = require('../core/ui');
const { safeLook } = require('../core/engine');

let pass = 0, fail = 0;
const ok = (m, c) => { if (c) { pass++; console.log('  ✓ ' + m); } else { fail++; console.log('  ✗ ' + m); } };
const L = (t, cy) => ({ t, cx: 540, cy: cy === undefined ? 1200 : cy });

function makeBot(fixtures, extra) {
  const b = new u.Bot(Object.assign({ serial: 'test', W: 1080, H: 2400, pkg: 'com.kuaishou.nebula', dry: true, log: () => {}, shotDir: '' }, extra || {}));
  let i = 0;
  b.see = async () => { const f = fixtures[Math.min(i, fixtures.length - 1)]; i++; return (typeof f === 'function') ? f() : f; };
  b.calls = { tap: 0, tapRel: 0, launch: 0, swipeUp: 0, back: 0 };
  ['tap', 'tapRel', 'launch', 'swipeUp', 'back'].forEach((name) => { b[name] = () => { b.calls[name]++; }; });
  b.notes = [];
  b.notify = (m) => b.notes.push(m);
  return b;
}

// fixture 屏
const feed = { ok: true, lines: [L('全屏观看')] };
const loading = { ok: true, lines: [] };
const ocrFail = { ok: false, error: 'ocr timeout', lines: [] };
const ad = { ok: true, lines: [L('跳过广告'), L('广告 1/20')] };
const task = { ok: true, lines: [L('任务中心'), L('日常任务'), L('签到领金币'), L('金币余额')] };
const reward = { ok: true, lines: [L('我要更快拿奖'), L('直接点击并浏览广告详情')] };
const adCountdown = { ok: true, lines: [L('再看15秒得金币'), L('奖励将于15秒后发放')] };
const unknown = { ok: true, lines: [L('乱七八糟的过渡画面XYZ'), L('嗯')] };

console.log('—— safeLook：handoff / wait / stop ——');

(async () => {
  // 1. feed 可操作，不暂停
  let b = makeBot([feed]);
  let g = await safeLook(b, () => {}, 't', null, { handoff: ['ad', 'task', 'reward'] });
  ok('feed → 可操作（不 stop 不 wait）', g.stop === false && g.wait === false && g.ex.state === 'feed');

  // 2. 广告 → handoff 命中 → stop + notify，且不点任何东西
  b = makeBot([ad]);
  g = await safeLook(b, () => {}, 't', null, { handoff: ['ad', 'task', 'reward'] });
  ok('广告 → stop=true（交人工）', g.stop === true);
  ok('广告 → notify 交人工', b.notes.length === 1 && /暂停|手动/.test(b.notes[0]));
  ok('广告 → 完全无点击/启动副作用', b.calls.tap + b.calls.tapRel + b.calls.launch === 0);

  // 3. 任务页 → handoff → stop，不自动点领奖按钮
  b = makeBot([task]);
  g = await safeLook(b, () => {}, 't', null, { handoff: ['ad', 'task', 'reward', 'earn'] });
  ok('任务页 → stop 且不点按钮', g.stop === true && g.ex.state === 'task' && b.calls.tap + b.calls.tapRel === 0);

  // 4. 领奖浮层（无倒计时的「我要更快拿奖」）→ reward → handoff → stop，不当广告盲点×
  b = makeBot([reward]);
  g = await safeLook(b, () => {}, 't', null, { handoff: ['ad', 'reward'] });
  ok('领奖浮层 → state=reward 且 stop 交人工', g.stop === true && g.ex.state === 'reward');
  ok('领奖浮层 → 无点击副作用', b.calls.tap + b.calls.tapRel + b.calls.launch === 0);

  // 4b. 倒计时领奖（含「再看15秒」）按硬广告判 → 仍 stop 交人工（不漏判）
  b = makeBot([adCountdown]);
  g = await safeLook(b, () => {}, 't', null, { handoff: ['ad', 'reward'] });
  ok('倒计时广告 → state=ad 且 stop 交人工', g.stop === true && g.ex.state === 'ad');

  // 5. 加载中 → wait（不 stop、不操作）
  b = makeBot([loading]);
  g = await safeLook(b, () => {}, 't', null, {});
  ok('加载中 → wait=true（等待重看）', g.stop === false && g.wait === true);
  ok('加载中 → 绝不 launch 重启', b.calls.launch === 0);

  // 6. 读屏失败 → wait，且不计入 launch
  b = makeBot([ocrFail]);
  g = await safeLook(b, () => {}, 't', null, {});
  ok('OCR失败 → wait 不重启', g.stop === false && g.wait === true && g.ex.state === 'ocr_fail');

  // 7. 未知页连续 3 次 uncertain → 第 3 次 stop 交人工
  b = makeBot([unknown]);
  g = await safeLook(b, () => {}, 't', null, {});
  ok('未知1 → wait', g.wait === true);
  g = await safeLook(b, () => {}, 't', null, {});
  ok('未知2 → wait', g.wait === true);
  g = await safeLook(b, () => {}, 't', null, {});
  ok('未知×3 → stop 交人工（不再盲滑）', g.stop === true && b.diag.uncertain >= 3);
  ok('全程未知无手势副作用', b.calls.swipeUp + b.calls.tap + b.calls.tapRel + b.calls.launch === 0);

  // 8. 截图存证：不确定态把画面复制进 shotDir
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'kstest-'));
  const src = path.join(tmp, 'src.png');
  fs.writeFileSync(src, 'PNGFAKE');
  b = makeBot([{ ok: true, lines: [L('过渡XYZ')], shot: src }]);
  b.shotDir = path.join(tmp, 'shots');
  g = await safeLook(b, () => {}, 't', null, {});
  ok('不确定态 → 截图存证已写入 shotDir', b.diag.screenshots.length >= 1 && fs.existsSync(b.diag.screenshots[0]));
  ok('状态切换记录 transitions 含 unknown', b.diag.transitions.length >= 1 && /unknown@/.test(b.diag.transitions[0]));

  // 9. pauseForUser=false → safeLook 一律放行（旧行为由调用方分支处理）
  b = makeBot([ad]); b.pauseForUser = false;
  g = await safeLook(b, () => {}, 't', null, { handoff: ['ad'] });
  ok('关闸 → safeLook 不拦（退回旧逻辑）', g.stop === false && g.wait === false);

  console.log('—— escapeToFeed：读屏失败/加载中 绝不 launch 重启 ——');
  // 10. 连续加载中脱困 → 不 launch，3 轮后 return false
  b = makeBot([loading]);
  const r = await u.escapeToFeed(b, '测试');
  ok('escapeToFeed 遇加载中 → 全程不 launch', b.calls.launch === 0);
  ok('escapeToFeed 加载中读不出 → 返回 false', r === false);

  // 11. OCR 失败脱困 → 不 launch
  b = makeBot([ocrFail]);
  const r2 = await u.escapeToFeed(b, '测试OCR');
  ok('escapeToFeed 遇 OCR 失败 → 不 launch、返回 false', b.calls.launch === 0 && r2 === false);

  console.log('========================================');
  console.log(`结果：${pass} 通过 / ${fail} 失败`);
  process.exit(fail ? 1 : 0);
})();
