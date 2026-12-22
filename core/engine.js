// core/engine.js —— 通用引擎：认页 → 领金币/看广告/签到 → 像人一样刷视频
// v7：随机点赞功能已按用户要求整体删除（不再双击、不再有 likeRate），只看不点。
// 一个引擎带四个 App，App 之间的差异全部写在 apps/*.js 的配置里。
'use strict';
const fs = require('fs');
const path = require('path');
const { ensureDevice, sleep, hasPkg } = require('./adb');
const { Bot, classify, classifyEx, handleAd, escapeToFeed, pickDo, pickClose, closeX, dismissPerm, flat, fgPkg, PAGES } = require('./ui');
const { grindAds } = require('./adloop');

const ROOT = path.resolve(__dirname, '..');

function makeLogger(dir, tag) {
  fs.mkdirSync(dir, { recursive: true });
  const file = path.join(dir, `${tag}-${new Date().toISOString().replace(/[:.]/g, '-')}.log`);
  return (m) => {
    const line = `[${new Date().toISOString().slice(11, 19)}] ${m}`;
    console.log(line);
    try { fs.appendFileSync(file, line + '\n', 'utf8'); } catch (e) {}
  };
}

function parseArgs(argv) {
  const o = { rounds: 2, swipes: 12, gap: 30, loop: false, dry: false, box: true, ads: 0, watchAd: 0, checkin: false, video: false, mix: false };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    const nxt = () => (i + 1 < argv.length ? argv[++i] : '');
    if (a === '--rounds') o.rounds = parseInt(nxt(), 10) || o.rounds;
    else if (a === '--swipes') o.swipes = parseInt(nxt(), 10) || o.swipes;
    else if (a === '--gap') o.gap = parseFloat(nxt()) || o.gap;
    else if (a === '--loop') o.loop = true;
    else if (a === '--dry') o.dry = true;
    else if (a === '--box') o.box = nxt() !== 'off';
    else if (a === '--device' || a === '--serial') o.device = nxt();
    else if (a === '--ip') o.ip = nxt();
    else if (a === '--port') o.port = parseInt(nxt(), 10);
    else if (a === '--code') o.code = nxt();
    else if (a === '--ads') o.ads = parseInt(nxt(), 10) || 0;
    else if (a === '--watch-ad') o.watchAd = parseFloat(nxt()) || 0;
    else if (a === '--checkin') o.checkin = true;
    else if (a === '--mix') o.mix = true;                     // 看广告打卡跑完继续做任务/刷视频
    else if (a === '--video') o.video = true;                // 强制走「看广告得金币」激励视频路线            // 走例片那条「观看广告 x/20」路线
  }
  return o;
}

// ── 页面识别安全闸 ────────────────────────────────────────
// 调 bot.seeEx 拿结构化结果。遇「需人工/证据不足」态按策略决定 stop / wait：
//   stop=true  → 调用方应停止本轮并交人工（已 notify + 存证）
//   wait=true  → 调用方应等待后重看，**不要**盲操作（loading/unknown/读屏失败）
//   否则 actionable（feed/detail/live/...）→ 调用方照常处理
// pauseForUser=false 时整体退回旧行为（由调用方原来的 classify 分支处理）。
async function safeLook(bot, log, tag, ctx, opts) {
  opts = opts || {};
  const { s, ex, readMs, classifyMs } = await bot.seeEx(tag, ctx);
  log(`  [${tag}] state=${ex.state} conf=${ex.confidence.toFixed(2)} actionable=${ex.actionable} needsUser=${ex.requiresUser} 用时 读${readMs}ms/判${classifyMs}ms :: ${ex.reason}`);
  if (!bot.pauseForUser) return { stop: false, wait: false, s, ex };
  const hand = opts.handoff || [];          // 调用方指定的"交人工"态
  if (hand.includes(ex.state)) {
    bot.diag.stopped = tag + ':handoff:' + ex.state;
    bot.notify(`识别到「${ex.state}」页，按规则暂停，交您手动处理。存证截图：${bot.diag.screenshots.slice(-1)[0] || '无'}`);
    return { stop: true, wait: false, s, ex };
  }
  if (ex.requiresUser || !ex.actionable) {  // unknown/loading/ocr_fail/net_error/system_dialog
    if (bot.diag.uncertain >= (opts.maxUncertain || 3)) {
      bot.diag.stopped = tag + ':uncertain:' + ex.state;
      bot.notify(`连续 ${bot.diag.uncertain} 次识别不确定/失败（${ex.state}），已暂停交人工，不再盲操作。存证：${bot.diag.screenshots.slice(-1)[0] || '无'}`);
      return { stop: true, wait: false, s, ex };
    }
    return { stop: false, wait: true, s, ex };
  }
  return { stop: false, wait: false, s, ex };
}

// ── 帧差：判断视频是不是真的在动 ─────────────────────────
async function grab(bot) {
  const { execFileSync } = require('child_process');
  const { PNG } = require('pngjs');
  const { ADB } = require('./adb');
  try {
    const buf = execFileSync(ADB, ['-s', bot.serial, 'exec-out', 'screencap', '-p'], { maxBuffer: 32 * 1024 * 1024, timeout: 60000 });
    return PNG.sync.read(buf);
  } catch (e) { return null; }
}
function diff(a, b) {
  if (!a || !b) return 1;
  let hit = 0, n = 0;
  const step = 12;
  const y1 = Math.round(a.height * 0.15), y2 = Math.round(a.height * 0.85);
  for (let y = y1; y < y2; y += step) for (let x = 0; x < a.width; x += step) {
    const i = (a.width * y + x) << 2;
    const d = Math.abs(a.data[i] - b.data[i]) + Math.abs(a.data[i + 1] - b.data[i + 1]) + Math.abs(a.data[i + 2] - b.data[i + 2]);
    if (d > 40) hit++;
    n++;
  }
  return n ? hit / n : 1;
}

// ── 开宝箱：快手/抖音 feed 左上角那个红包图标 ────────────
// 点开之后可能是「看广告得金币」也可能是「签到领金币」，
// 一律交给 handleAd / pickDo 判断，不许硬点下载按钮。
async function openChest(bot, cfg, log) {
  const [cx, cy] = cfg.chestEntry;
  log('  🧧 点开宝箱');
  bot.tapRel(cx, cy, '宝箱入口');
  await sleep(3000);
  for (let i = 0; i < 7; i++) {
    const s = await bot.see('宝箱' + i);
    const k = classify(bot, s);
    log(`    宝箱页=${k}`);
    if (k === 'feed') return true;
    if (k === 'blank') { await sleep(1500); continue; }
    if (k === 'perm') { dismissPerm(bot, s); await sleep(1200); continue; }
    if (k === 'ad') {
      const r = await handleAd(bot, s);
      log(`      广告 → ${r || '未识别'}`);
      if (r === 'ad-wait') { await sleep(5000); continue; }
      await sleep(800); continue;
    }
    if (k === 'danger' || k === 'profile' || k === 'detail' || k === 'live') {
      await escapeToFeed(bot, '宝箱后' + k);
      return true;
    }
    const d = pickDo(bot, s);
    if (d) { bot.tap(d.l.cx, d.l.cy, `宝箱「${d.l.t}」`); await sleep(2600); continue; }
    const cl = pickClose(bot, s);
    if (cl) { bot.tap(cl.l.cx, cl.l.cy, `宝箱「${cl.l.t}」`); await sleep(1400); continue; }
    const x = closeX(bot, s);
    if (x) { bot.tap(x.cx, x.cy, '宝箱弹窗×'); await sleep(1400); continue; }
    break;                                        // 没什么可点的了，收手
  }
  const s2 = await bot.see('宝箱收尾');
  if (classify(bot, s2) !== 'feed') await escapeToFeed(bot, '宝箱结束');
  return true;
}

// ── 刷视频：滑动 + 停留 + 卡住就救（不点赞、不双击）──────
// 轮间休息，但不让手机熄屏：分片睡，每 10 秒发一次 WAKEUP（224 只唤醒、不锁屏），
// 顺便把 stayon 再加强一次 —— 小米/红米的省电策略会无视 svc power stayon。
async function idleAwake(bot, ms, log) {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    await sleep(Math.min(10000, Math.max(800, end - Date.now())));
    try { bot.md('shell', 'svc', 'power', 'stayon', 'true'); } catch (e) {}
    try { bot.md('shell', 'input', 'keyevent', '224'); } catch (e) {}
    const left = Math.ceil((end - Date.now()) / 1000);
    if (left > 0) log(`  下轮还有 ${left}s（已保持亮屏）`);
  }
}

// ── 美团类 App：找到并进入「视频」频道 ────────────────────
// 美团的「视频」入口不确定在顶栏频道还是底栏 tab，启动还常落在「我的」页 ——
// 不写死坐标，全屏按字找 tab（短文本），底栏优先；找不到就先回「首页」再找一遍。
// 真找不到（该版本没有视频频道）就明说，绝不在原地打转。
async function enterVideoChannel(bot, cfg, log) {
  const words = (cfg.feedEntry && cfg.feedEntry.words) || ['视频'];
  const isTab = l => {
    const t = (l.t || '').replace(/\s/g, '');
    return t.length > 0 && t.length <= 4 && words.some(w => t === w || t.includes(w));
  };
  for (let k = 0; k < 3; k++) {
    // 前台跑到桌面/别的 App（vivo 上 am start 有时没拉起来）→ 先拉回本 App
    const fg = fgPkg(bot);
    if (fg && !fg.startsWith(bot.pkg)) {
      log(`  ⚠ 前台是 ${fg}，先拉回 ${bot.pkg}`);
      bot.launch(); await sleep(5000);
      continue;
    }
    const s = await bot.see('找视频频道' + (k ? k : ''));
    const tabs = s.lines.filter(isTab);
    if (tabs.length) {
      tabs.sort((a, b) => b.cy - a.cy);                    // 底栏 tab 优先
      bot.tap(tabs[0].cx, tabs[0].cy, `视频频道「${tabs[0].t}」`);
      await sleep(3200);
      return true;
    }
    // 没看到视频 tab：先确认在「首页」（启动常落在「我的」），再扫一遍
    const home = s.lines.find(l => /^首页$/.test((l.t || '').replace(/\s/g, '')) && l.cy > bot.H * 0.88);
    if (home) bot.tap(home.cx, home.cy, '底栏首页');
    else bot.tapRel(bot.homeTabRel[0], bot.homeTabRel[1], '底栏首页(坐标兜底)');
    await sleep(2600);
  }
  log('  ⚠ 3 轮都没找到「视频」入口：请手动打开一次美团视频页再跑；如果这版美团没有视频频道，脚本会就地轻滑，不会乱点');
  return false;
}

async function watchFeed(bot, cfg, log, n) {
  const wMin = (cfg.watch && cfg.watch[0]) || 6, wMax = (cfg.watch && cfg.watch[1]) || 12;
  let done = 0, stuck = 0, tries = 0;
  let nextChest = 4 + Math.floor(Math.random() * 4);
  // 安全闸①：开刷前确认在 feed。落点是搜索/详情/未知等「可恢复导航页」→ 先回 feed 再确认；
  // 只有 danger/perm/system_dialog（真需人工、无法自动恢复）才停止整轮。
  if (bot.pauseForUser) {
    const g0 = await safeLook(bot, log, '开刷前', null, { handoff: [], maxUncertain: 99 });
    const st0 = g0.ex.state;
    if (['danger', 'perm', 'system_dialog'].includes(st0)) { log(`  开刷前落在需人工页(${st0})，停止本轮`); return; }
    if (st0 !== 'feed') {
      log(`  开刷前不在 feed（${st0}），先回视频流再继续（不盲滑）`);
      if (st0 === 'search') { bot.back('退出搜索页'); await sleep(1500); }
      else if (cfg.feedEntry) await enterVideoChannel(bot, cfg, log);
      else await escapeToFeed(bot, '开刷前' + st0);
      const g0b = await safeLook(bot, log, '开刷前2', null, { handoff: [], maxUncertain: 99 });
      if (['danger', 'perm', 'system_dialog'].includes(g0b.ex.state)) { log(`  回退后落在需人工页(${g0b.ex.state})，停止本轮`); return; }
      if (g0b.ex.state !== 'feed') { log('  回退后仍无法确认 feed，停止本轮'); return; }
    }
  }
  while (done < n && tries < n * 2 + 4) {
    tries++;
    bot.swipeUp();
    log(`  观看 ${done + 1}/${n}`);
    await sleep(1200);

    // grab/diff 走可注入钩子（默认仍是真实 adb 截图 + 像素 diff，生产行为不变）。
    // 注入点仅用于离线集成测试驱动「静止」分支，不改变任何判定逻辑。
    const _grab = (typeof bot.grab === 'function') ? (() => bot.grab()) : (() => grab(bot));
    const _diff = (typeof bot.diffFn === 'function') ? ((x, y) => bot.diffFn(x, y)) : ((x, y) => diff(x, y));
    const a = await _grab();
    await sleep(1500);
    const b = await _grab();
    const d = _diff(a, b);

    if (d < 0.03) {
      stuck++;
      log(`  ⚠ 画面静止(${d.toFixed(3)})，认一下页`);
      // 安全闸②（重做）：静止时结构化识别。只有 danger/perm/system_dialog 真需人工 → 硬停整轮。
      // 其余全是「可恢复」：搜索页→BACK 回 feed；广告/任务/领奖→通知交人工但脱困继续(不自动领取)；
      // loading/读屏失败→等待重看(绝不 launch)；feed→再滑一次；unknown/detail 等→脱困。
      // 统一由 stuck 上限兜死循环，不再因「识别不确定」直接结束整轮（那才是「不动了」根因）。
      const g = await safeLook(bot, log, '静止', null, { handoff: [], maxUncertain: 99 });
      const st = g.ex.state;
      if (['danger', 'perm', 'system_dialog'].includes(st)) {
        log(`  静止落在需人工页(${st})，停止本轮（已交人工）`); return;
      }
      if (!bot.pauseForUser) {                         // 旧行为：关闸时按 legacy 走原分支
        const k = classify(bot, await bot.see('静止'));
        if (k === 'ad') { await handleAd(bot, await bot.see('静止ad')); continue; }
        if (k === 'feed') { await sleep(1200); if (stuck >= 6) { log('  连续 6 次静止，本轮收工'); return; } continue; }
        if (cfg.feedEntry) { const ok = await enterVideoChannel(bot, cfg, log); stuck = ok ? 0 : stuck + 1; if (stuck >= 6) { log('  连续 6 次进不了视频频道，本轮收工'); return; } continue; }
        const ok = await escapeToFeed(bot, '静止在' + k); stuck = ok ? 0 : stuck + 1; if (stuck >= 6) { log('  救不回来，本轮收工'); return; } continue;
      }
      if (st === 'search') {                           // 修复「上滑到搜索框不动了」：BACK 回 feed 继续
        log('    搜索页 → 返回上一页继续刷视频（不再卡住）');
        bot.back('退出搜索页'); await sleep(1500);
        if (stuck >= 6) { log('  连续 6 次停在搜索页，本轮收工（交人工检查）'); return; }
        continue;
      }
      if (st === 'feed') { await sleep(1200); if (stuck >= 6) { log('  连续 6 次静止，本轮收工'); return; } continue; }
      if (['ad', 'reward', 'task', 'earn'].includes(st)) {
        bot.notify(`识别到「${st}」页，已通知您手动处理，先返回视频流继续（未自动领取）`);
        const ok = await escapeToFeed(bot, '静止在' + st);
        stuck = ok ? 0 : stuck + 1;
        if (stuck >= 6) { log('  连续 6 次脱困失败，本轮收工（交人工检查）'); return; }
        continue;
      }
      if (['ocr_fail', 'net_error', 'loading'].includes(st)) {   // 读屏/加载中：等待重看，绝不重启 App
        await sleep(1600);
        if (stuck >= 6) { log('  连续读屏失败/加载中，本轮收工（已存证）'); return; }
        continue;
      }
      // 其余可恢复导航页（unknown/detail/profile/home/live）：脱困回 feed 继续。
      const k = PAGES.toLegacy(st);
      if (cfg.feedEntry) {
        const ok = await enterVideoChannel(bot, cfg, log);
        stuck = ok ? 0 : stuck + 1;
        if (stuck >= 6) { log('  连续 6 次进不了视频频道，本轮收工'); return; }
        continue;
      }
      const ok = await escapeToFeed(bot, '静止在' + k);
      stuck = ok ? 0 : stuck + 1;
      if (stuck >= 6) { log('  连续 6 次静止/认不出发视频流，本轮收工（已交人工检查）'); return; }
      continue;
    }

    // 停留时长随机，别像机器
    await sleep((wMin + Math.random() * (wMax - wMin)) * 1000);

    // v7：随机点赞已删除 —— 只滑动、只等待，屏幕上不点任何视频区域。
    // （原来这里按 likeRate 概率双击 0.30~0.58W × 0.34~0.55H，
    //   用户要求彻底去掉，避免误触暂停/搜索/点进别人主页。）
    done++;
    // 隔几条去开个宝箱（像人一样，不固定节奏）
    if (cfg.chestEntry && done % nextChest === 0 && done < n) {
      await openChest(bot, cfg, log);
      nextChest = 4 + Math.floor(Math.random() * 4);
    }
  }
  log(`  本轮刷完 ${done} 条`);
}

// ── 领金币 / 看广告 / 签到 ──────────────────────────────
async function runTasks(bot, cfg, log, maxSteps) {
  log('  → 进任务页');
  let entered = false;
  for (const e of (cfg.earnEntry || [])) {
    if (e.kind === 'rel') { bot.tapRel(e.x, e.y, '赚钱入口(坐标)'); await sleep(2600); entered = true; break; }
    if (e.kind === 'word') {
      for (let i = 0; i < 2; i++) {
        const s = await bot.see('找入口');
        const hit = s.lines.find(l => e.words.some(w => l.t.replace(/\s/g, '').includes(w)) && l.cy > bot.H * 0.90);
        if (hit) { bot.tap(hit.cx, hit.cy, `「${hit.t}」`); await sleep(2800); entered = true; break; }
        await sleep(1200);
      }
      if (entered) break;
    }
  }
  if (!entered) { bot.tapRel(0.69, 0.065, '赚钱入口兜底'); await sleep(2600); }

  // 任务页默认可能停在列表中间，先滚回顶部才看得到签到/宝箱
  bot.swipeDown(); await sleep(700); bot.swipeDown(); await sleep(900);

  let adRounds = 0, idle = 0, scrolls = 0, samePage = 0, lastSig = '';
  let adFrozen = 0, lastAdText = '';
  let escFail = 0;                                   // 连续脱困失败次数，防死循环
  for (let i = 1; i <= maxSteps; i++) {
    // 安全闸：步首结构化识别。
    //   广告/签到/活动/奖励页 → 按规则暂停交人工（用户硬约束：禁自动领奖）。
    //   loading/unknown/读屏失败 → 等待重看，不盲点；连续不确定 3 次 → 停止交人工。
    //   pauseForUser=false 时整体退回旧逻辑（see+classify，下面各分支照常）。
    let s, k;
    if (bot.pauseForUser) {
      const g = await safeLook(bot, log, '任务' + i, null, { handoff: ['ad', 'reward', 'task', 'earn'] });
      if (g.stop) { log('  步' + i + ' 落在需人工页，退出任务（已交人工）'); break; }
      if (g.wait) { log('    识别不确定，等待稳定后重看（不盲操作）'); await sleep(1600); i--; continue; }
      s = g.s; k = PAGES.toLegacy(g.ex.state);
    } else {
      s = await bot.see('任务' + i);
      k = classify(bot, s);
    }
    log(`  步${i} 页=${k}`);

    if (k === 'perm') { dismissPerm(bot, s); await sleep(1500); i--; continue; }

    if (k === 'ad') {
      const r = await handleAd(bot, s);
      log(`    广告 → ${r || '未识别'}`);
      if (r === 'ad-wait' || r === null) {
        adRounds++;
        const fz = flat(s);
        if (fz === lastAdText) adFrozen++; else { adFrozen = 0; lastAdText = fz; }
        // 读秒一直不动 = 这类广告要你点进广告详情才发奖（等于去下载别人的 App），放弃
        if (adFrozen >= 2 || adRounds > 24) {
          log('    读秒不动，放弃这条广告离开');
          const [cx, cy] = bot.adCloseRel || [0.913, 0.088];
          bot.tapRel(cx, cy, '广告×放弃');
          adRounds = 0; adFrozen = 0;
          await sleep(1800); i--; continue;
        }
        await sleep(5000); i--; continue;
      }
      adRounds = 0; adFrozen = 0; i--; continue;
    }
    adRounds = 0; adFrozen = 0;

    if (k === 'danger') { log('    ⚠ 下载/安装落地页，禁点，退回'); await escapeToFeed(bot, 'danger'); i--; continue; }
    if (k === 'live' || k === 'profile') {
      const ok = await escapeToFeed(bot, k);
      if (!ok) { escFail++; if (escFail >= 2) { log('    连续救不回来，退出任务页'); break; } }
      else escFail = 0;
      i--; continue;
    }
    if (k === 'detail') {
      // 任务页点进去的「看广告得金币」之类的子页，也常常没有底栏 —— 先看看有没有
      // 能领的按钮，没有再退，别一进来就把好好的领奖页关掉
      const d0 = pickDo(bot, s);
      if (d0 && bot.once(`${Math.round(d0.l.cx)},${Math.round(d0.l.cy)}`, [d0.l.cx, d0.l.cy])) {
        log(`    子页里点「${d0.l.t}」`);
        await sleep(2500); idle = 0; i--; continue;
      }
      const ok = await escapeToFeed(bot, k);
      if (!ok) { escFail++; if (escFail >= 2) { log('    连续救不回来，退出任务页'); break; } }
      else escFail = 0;
      i--; continue;
    }
    if (k === 'blank') { await sleep(2000); bot.launch(); await sleep(3000); i--; continue; }
    escFail = 0;

    const x = closeX(bot, s);
    if (k === 'feed') break;

    // 有任务按钮就点
    const d = pickDo(bot, s);
    if (d) {
      const key = `${Math.round(d.l.cx)},${Math.round(d.l.cy)}`;
      if (bot.once(key, [d.l.cx, d.l.cy])) { await sleep(2400); idle = 0; i--; continue; }
      log('    这个按钮点过没反应，继续找下一个');
    }

    // 弹窗：先关 ×，再点「知道了/跳过」
    const cl = pickClose(bot, s);
    if (x && (x.cy < bot.H * 0.85)) { bot.tap(x.cx, x.cy, '弹窗×'); await sleep(1400); idle++; i--; continue; }
    if (cl) { bot.tap(cl.l.cx, cl.l.cy, `「${cl.l.t}」`); await sleep(1400); idle++; i--; continue; }

    // 这一屏没什么可点：往下翻任务列表（最多 4 屏）
    const sig = s.lines.map(l => l.t).join('|');
    if (sig === lastSig) samePage++; else { samePage = 0; lastSig = sig; }
    if (scrolls < 4 && samePage < 2) {
      scrolls++; bot.swipe(0.5, 0.78, 0.5, 0.34, 240); await sleep(1600); i--; continue;
    }
    log('  任务页没有可做的了');
    break;
  }

  // 回首页（点底栏「首页」最稳，失败再 am start）
  const s = await bot.see('回首页');
  if (classify(bot, s) !== 'feed') {
    const home = s.lines.find(l => /^(首页|推荐)$/.test(l.t.replace(/\s/g, '')) && l.cy > bot.H * 0.90);
    if (home) { bot.tap(home.cx, home.cy, '首页 tab'); await sleep(2200); }
    else { bot.tapRel(bot.homeTabRel[0], bot.homeTabRel[1], '首页 tab 兜底'); await sleep(2200); }
  }
  const s2 = await bot.see('首页确认');
  if (classify(bot, s2) !== 'feed') await escapeToFeed(bot, '任务后回首页');
  return true;
}

// ── 入口 ────────────────────────────────────────────────
async function run(cfg, argv = process.argv.slice(2)) {
  const opt = parseArgs(argv);
  const logDir = path.join(ROOT, 'logs');
  const log = makeLogger(logDir, cfg.key);

  log(`=== ${cfg.name} ${cfg.version || 'v6'} ===`);
  const dev = await ensureDevice({ device: opt.device, ip: opt.ip, port: opt.port, code: opt.code });
  log(`设备 ${dev.serial}（${dev.mode}）`);
  if (!hasPkg(dev.serial, cfg.pkg)) {
    log(`  ✗ 手机上没找到「${cfg.name}」（${cfg.pkg}）`);
    log(`    先装上 App 再跑；包名不一样就改 apps\\index.js 里 ${cfg.key}.pkg。`);
    log(`    查包名：adb -s ${dev.serial} shell pm list packages ^| findstr 关键字`);
    process.exit(3);
  }

  const sz = await (async () => {
    const { raw } = require('./adb');
    const r = raw(['-s', dev.serial, 'shell', 'wm', 'size']);
    const m = /(\d+)\s*x\s*(\d+)/.exec(r.out);
    return m ? { W: +m[1], H: +m[2] } : { W: 1080, H: 2400 };
  })();

  const bot = new Bot({
    serial: dev.serial, W: sz.W, H: sz.H, pkg: cfg.pkg, act: cfg.act,
    dry: opt.dry, log, shotDir: path.join(ROOT, 'data', 'shots'),
    homeTabRel: cfg.homeTabRel,
  });
  if (cfg.adCloseRel) bot.adCloseRel = cfg.adCloseRel;
  await bot.start();
  log('  OCR 就绪');

  bot.md('shell', 'svc', 'power', 'stayon', 'true');
  bot.md('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP');
  await sleep(400);
  bot.md('shell', 'wm', 'dismiss-keyguard');
  await sleep(500);
  bot.launch();
  await sleep(6000);
  let s = await bot.see('启动后');
  log(`  当前页=${classify(bot, s)}  ${flat(s).slice(0, 60)}`);
  // 美团这类 App 的首页/我的页本来就认不成 feed，不能丢给 escapeToFeed 死循环
  //（那就是「一直卡页面」的根因）；交给 enterVideoChannel 专用逻辑。
  if (classify(bot, s) !== 'feed' && !cfg.feedEntry) await escapeToFeed(bot, '启动落点不对');

  // 有的 App 视频不是首屏（美团）：找到「视频」频道点进去
  if (cfg.feedEntry) await enterVideoChannel(bot, cfg, log);

  const runCfg = { ...cfg };

  let pass = 0;
  do {
    pass++;
    const t0 = Date.now();
    log(`──── ${opt.loop ? `第${pass}遍 ` : ''}开始 ────`);
    bot.resetClicks();

    // 看广告打卡模式：只做「看完广告 → 退回 → 再点」，不做别的
    if (cfg.adGrind) {
      const g = cfg.adGrind;
      try {
        const r = await grindAds(bot, runCfg, log, {
          max: opt.ads > 0 ? opt.ads : (g.max || 20),
          minWatch: opt.watchAd > 0 ? opt.watchAd : (g.minWatch || 26),
          maxWait: g.maxWait || 75,
          checkin: !!opt.checkin,
          video: !!opt.video,
        });
        log(`  广告打卡结果：走完 ${r.done} 个，停止原因=${r.stopped}`);
      } catch (e) {
        log('  广告打卡异常：' + e.message);
        await escapeToFeed(bot, '广告打卡异常');
      }
      log(`  本轮耗时 ${((Date.now() - t0) / 1000).toFixed(0)}s`);
      // --mix：广告打卡只是第一段，接着往下做任务/刷视频（面板上同时勾了几项时用）
      if (opt.mix) {
        log('  看广告这一段结束，接着做任务 / 刷视频');
        log('  ── 回到首页 ──');
        await escapeToFeed(bot, '广告打卡后回首页');
      } else {
        if (!opt.loop) break;
        log(`── 歇 ${opt.gap} 秒 ──`);
        await idleAwake(bot, opt.gap * 1000, log);
        bot.launch();
        await sleep(5000);
        continue;
      }
    }

    // 只勾了「开宝箱」、且这一轮不刷视频（--swipes 0）：宝箱只在刷视频过程中
    // 顺手点，不刷就一个都不会开，所以这里单独点一次，勾了才算数。
    if (!cfg.tasks && cfg.chestEntry && opt.box && opt.swipes === 0) {
      try { await openChest(bot, runCfg, log); }
      catch (e) { log('  开宝箱异常：' + e.message); }
    }

    if (cfg.tasks && opt.box) {
      // 任务页只能在首页进；落点不对就先救回首页，救不回来宁可这轮不做任务，
      // 也不能在乱七八糟的页面上瞎点（那正是旧版卡进用户主页的原因）
      let ok = classify(bot, await bot.see('任务前')) === 'feed';
      if (!ok) ok = await escapeToFeed(bot, '任务前不在首页');
      if (ok && classify(bot, await bot.see('任务前确认')) === 'feed') {
        try { await runTasks(bot, runCfg, log, cfg.taskSteps || 24); }
        catch (e) { log('  任务页异常：' + e.message); await escapeToFeed(bot, '任务异常'); }
      } else {
        log('  回不到首页，跳过本轮任务，直接刷视频');
        bot.launch(); await sleep(4000);
      }
    }
    // --swipes 0 = 这一轮不刷视频（只用来看广告打卡 / 做任务），这样面板上的
    // 「只做任务不刷视频」才会真的生效。旧版不管填几都会刷。
    if (opt.swipes > 0) await watchFeed(bot, runCfg, log, opt.swipes);
    else log('  刷视频条数=0，本轮只做任务');
    log(`  本轮耗时 ${((Date.now() - t0) / 1000).toFixed(0)}s`);

    if (!opt.loop) break;
    log(`── 歇 ${opt.gap} 秒 ──`);
    await idleAwake(bot, opt.gap * 1000, log);
    bot.launch();
    await sleep(5000);
    const s2 = await bot.see('下一轮');
    if (classify(bot, s2) !== 'feed') await escapeToFeed(bot, '下一轮起点');
  } while (true);

  const end = await bot.see('收尾');
  log(`=== 结束 当前页=${classify(bot, end)} ===`);
  bot.stop();
  process.exit(0);
}

module.exports = { run, parseArgs, watchFeed, runTasks, openChest, idleAwake, grab, diff, enterVideoChannel, safeLook };
