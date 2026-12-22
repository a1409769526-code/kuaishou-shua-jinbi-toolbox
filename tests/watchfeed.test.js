// tests/watchfeed.test.js —— 驱动【真实】 core/engine.js watchFeed 循环的集成测试
// 目的：正面证明「上滑到搜索框→不动了」已修复，且不引入回归。
//   通过 grab/diff 注入钩子把画面固定为「静止」，从而进入 watchFeed 的静止分支；
//   seeEx 返回各态，断言循环的【控制流】而不是 safeLook 的返回值。
// ex 的取值（search/danger/ad/ocr_fail 的 actionable/requiresUser）与 pages.classify
//   对真实 dump(logs/search1.xml) 的输出一致 —— 那一层由 searchfix.test.js 用真 dump 钉死，
//   这里复用同一结论，专注测循环不冻结/不盲操作/不结束整轮。
'use strict';
const path = require('path');
const E = require(path.join(__dirname, '..', 'core', 'engine.js'));

let pass = 0, fail = 0;
function ok(name, cond, extra) {
  if (cond) { pass++; console.log('  ✓ ' + name); }
  else { fail++; console.log('  ✗ ' + name + (extra ? '  <<< ' + extra : '')); }
}

// 造一个 mock bot：实现 watchFeed/escapeToFeed/safeLook 实际会调到的方法。
// grab 走注入钩子返回相同假 PNG → diffFn 返 0 → 每轮都进「静止」分支。
function makeBot({ seeExScript, seeScript, pauseForUser = true }) {
  const bot = {
    pkg: 'com.ss.android.ugc.aweme.lite',
    serial: 'MOCK-DEVICE-NO-ADB',
    W: 1080, H: 2310,
    homeTabRel: [0.11, 0.962],
    adCloseRel: [0.90, 0.075],
    pauseForUser,
    diag: { sees: 0, uncertain: 0, fails: 0, byState: {}, transitions: [], classifyMsTotal: 0, readMsTotal: 0, lastReason: '', lastState: '', screenshots: [], stopped: null },
    clicks: new Map(),
    calls: { swipeUp: 0, back: 0, launch: 0, tap: 0, tapRel: 0, swipeDown: 0, md: 0, wake: 0 },
    logs: [],
    notifyMsgs: [],
    _seeExQ: (seeExScript || []).slice(),
    _seeQ: (seeScript || []).slice(),
    log(m) { this.logs.push(String(m)); },
    notify(m) { this.notifyMsgs.push(String(m)); },
    swipeUp() { this.calls.swipeUp++; },
    swipeDown() { this.calls.swipeDown++; },
    back() { this.calls.back++; },
    launch() { this.calls.launch++; },
    tap() { this.calls.tap++; },
    tapRel() { this.calls.tapRel++; },
    wake() { this.calls.wake++; },
    md() { this.calls.md++; return ''; },   // fgPkg 走 raw→execFileSync 会被 try/catch 吞掉返 ''
    // 默认静止帧（相同对象）→ diff 0
    grab() { const d = new Uint8Array(1080 * 2310 * 4); return { width: 1080, height: 2310, data: d }; },
    diffFn() { return 0; },
    // seeEx：safeLook 调用，返回 {s, ex, readMs, classifyMs}
    seeEx(tag) {
      const next = this._seeExQ.length > 1 ? this._seeExQ.shift() : this._seeExQ[this._seeExQ.length - 1];
      const ex = next || exFeed();
      this.diag.sees++;
      this.diag.byState[ex.state] = (this.diag.byState[ex.state] || 0) + 1;
      if (ex.requiresUser || !ex.actionable) this.diag.uncertain++; else this.diag.uncertain = 0;
      return Promise.resolve({ s: { lines: [], text: '', ok: true, shot: '' }, ex, readMs: 5, classifyMs: 5 });
    },
    // see：escapeToFeed / 旧 classify 分支调用，返回屏幕对象
    see() {
      const next = this._seeQ.length > 1 ? this._seeQ.shift() : this._seeQ[this._seeQ.length - 1];
      return Promise.resolve(next || { lines: [{ t: '首页', cx: 118, cy: 2222 }, { t: '推荐', cx: 540, cy: 170 }, { t: '全屏观看', cx: 540, cy: 1150 }], text: '推荐 首页 全屏观看', ok: true });
    },
  };
  return bot;
}
function ex(state, opt = {}) {
  return Object.assign({
    state, confidence: 0.7, hits: {}, reason: state + '(test-fixture)',
    stale: false,
    actionable: opt.actionable !== undefined ? opt.actionable : true,
    requiresUser: opt.requiresUser !== undefined ? opt.requiresUser : false,
  }, opt);
}
function exFeed() { return ex('feed'); }

async function run() {
  console.log('== watchFeed 真实循环集成测试 ==');

  // 场景 1：开刷前落在 danger → 立即硬停交人工，连一次滑动都不做。
  {
    const bot = makeBot({ seeExScript: [ex('danger', { actionable: false, requiresUser: true })] });
    await E.watchFeed(bot, { watch: [1, 1], /* no chest/earn */ }, bot.log.bind(bot), 1);
    ok('1 开刷前 danger → 不刷(无 swipeUp)', bot.calls.swipeUp === 0, JSON.stringify(bot.calls));
    ok('1 开刷前 danger → 日志记「停止本轮」', bot.logs.some(l => /停止本轮/.test(l)));
  }

  // 场景 2：★核心★ 开刷前在 feed，刷的过程中卡在搜索页 → 每轮 BACK 回 feed 继续，绝不提前 return 冻结。
  {
    const bot = makeBot({ seeExScript: [ex('feed'), ex('search', { actionable: true, requiresUser: false })] });
    await E.watchFeed(bot, { watch: [1, 1] }, bot.log.bind(bot), 1);
    ok('2 搜索页 → 触发 BACK 退页', bot.calls.back >= 5, 'back=' + bot.calls.back);
    ok('2 循环持续运行(多次 swipeUp，不是不动了)', bot.calls.swipeUp >= 5, 'swipeUp=' + bot.calls.swipeUp);
    ok('2 命中「搜索页 → 返回」恢复日志', bot.logs.some(l => /搜索页\s*→\s*返回/.test(l)));
    ok('2 未因搜索页提前结束整轮(无「停止本轮」)', !bot.logs.some(l => /停止本轮/.test(l)));
    ok('2 未对搜索页盲点 tap', bot.calls.tap === 0 && bot.calls.tapRel === 0, JSON.stringify(bot.calls));
    // 收工文案是「停在搜索页 交人工检查」（恢复 6 次仍没走掉才停），不是「落在需人工页 停止本轮」
    ok('2 收尾是恢复耗尽(stuck) 而非冻结判定', bot.logs.some(l => /停在搜索页|本轮收工|本轮刷完/.test(l)));
  }

  // 场景 3：卡在广告/领奖页 → 通知交人工 + 脱困继续，绝不自动领取、绝不结束整轮。
  {
    const bot = makeBot({
      seeExScript: [ex('feed'), ex('reward', { actionable: false, requiresUser: true })],
      seeScript: [{ lines: [{ t: '首页', cx: 118, cy: 2222 }, { t: '推荐', cx: 540, cy: 170 }, { t: '全屏观看', cx: 540, cy: 1150 }], text: '推荐 首页 全屏观看', ok: true }],
    });
    await E.watchFeed(bot, { watch: [1, 1] }, bot.log.bind(bot), 1);
    ok('3 广告/领奖 → 通知交人工', bot.notifyMsgs.some(m => /reward|广告|手动处理/.test(m)), JSON.stringify(bot.notifyMsgs));
    ok('3 广告/领奖 → 未自动领取(无 tap/tapRel)', bot.calls.tap === 0 && bot.calls.tapRel === 0, JSON.stringify(bot.calls));
    ok('3 广告/领奖 → 循环未结束整轮(仍多轮 swipe)', bot.calls.swipeUp >= 4, 'swipeUp=' + bot.calls.swipeUp);
    ok('3 未把 reward 当 danger 提前 return', !bot.logs.some(l => /落在需人工页.*停止/.test(l)));
  }

  // 场景 4：读屏/OCR 失败 → 等待重看，绝不 launch 重启 App（旧 bug：把读屏失败当死机重启）。
  {
    const bot = makeBot({ seeExScript: [ex('feed'), ex('ocr_fail', { actionable: false, requiresUser: true })] });
    await E.watchFeed(bot, { watch: [1, 1] }, bot.log.bind(bot), 1);
    ok('4 ocr_fail → 绝不 launch 重启', bot.calls.launch === 0, 'launch=' + bot.calls.launch);
    ok('4 ocr_fail → 循环未冻结(多轮)', bot.calls.swipeUp >= 5, 'swipeUp=' + bot.calls.swipeUp);
    ok('4 ocr_fail → 收工文案是读屏失败/收工，不是停止本轮', bot.logs.some(l => /读屏失败|本轮收工|本轮刷完/.test(l)) && !bot.logs.some(l => /停止本轮/.test(l)));
  }

  // 场景 5：pauseForUser=false → 旧行为路径不崩、仍按 classify 走（回归护栏）。
  {
    const bot = makeBot({ seeExScript: [ex('feed')], seeScript: [{ lines: [{ t: '首页', cx: 118, cy: 2222 }, { t: '推荐', cx: 540, cy: 170 }, { t: '全屏观看', cx: 540, cy: 1150 }], text: '推荐 首页 全屏观看', ok: true }], pauseForUser: false });
    let threw = false;
    try { await E.watchFeed(bot, { watch: [1, 1] }, bot.log.bind(bot), 1); } catch (e) { threw = true; console.log('   异常:', e.message); }
    ok('5 pauseForUser=false 旧路径不抛异常', !threw);
    ok('5 旧路径仍在跑(swipeUp>0)', bot.calls.swipeUp >= 1);
  }

  console.log(`\n结果：${pass} 通过 / ${fail} 失败`);
  process.exit(fail ? 1 : 0);
}
run().catch(e => { console.error('测试崩溃:', e); process.exit(2); });
