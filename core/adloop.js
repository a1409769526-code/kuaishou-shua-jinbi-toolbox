// core/adloop.js —— 「看完广告 → 退回 → 再点 → 再看完」，直到广告任务做完
// 依据：D:\脚本\完成看广告进度的快手脚本案例.mp4 的实际流程
//   打卡页「观看广告（3/20）」→ 点「去观看」→ 弹「今日广告任务」→ 点「去看看广告」
//   → 广告（直播间 / 游戏下载页 / 支付宝小程序 / 奖励视频）→ 看完关掉或 BACK
//   → 回到打卡页，进度 +1 → 再点「去观看」…
// 三条铁律：
//   1. 绝不点「快速通 / 跳过今日任务」—— 那是要付钱（0.54 元 + 9900 金币）的；
//   2. 绝不点「下载 / 安装 / 立即下载」—— 广告页上的下载按钮一律不碰；
//   3. 每次只按一次 BACK，按完必须验屏（和 escapeToFeed 同一套规矩）。
'use strict';
const { sleep, raw } = require('./adb');
const { classify, pickClose, closeX, flat, has, find, escapeToFeed } = require('./ui');
// 行级取文本：line 对象有 .t，快照有 .text，两种都吃
const lf = o => (o == null ? '' : (typeof o === 'string' ? o : (o.t != null ? o.t : (o.text || '')))).replace(/\s/g, '');

// 花钱的东西，出现就绕开
const PAY = ['快速通', '跳过今日', '去支付', '开通', '立即支付', '元+', '现金余额不足'];
// 能关广告的字
const AD_CLOSE = ['跳过广告', '跳过此广告', '关闭广告', '关闭', '退出', '放弃奖励', '残忍拒绝', '以后再说'];
// 奖励已到账的字
const REWARDED = /已成功领取|领取成功|奖励已发放|奖励到账|金币已到账|获得\d+金币/;

// 唤醒 + 强亮屏（长跑时手机容易自己熄屏，熄屏后 OCR 全是空行）
function wake(bot) {
  try {
    bot.md('shell', 'svc', 'power', 'stayon', 'true');
    bot.md('shell', 'input', 'keyevent', '224');   // 只亮屏，不解锁、不锁屏
  } catch (e) { /* 忽略 */ }
}

function fg(bot) {
  try {
    const r = raw(['-s', bot.serial, 'shell', 'dumpsys', 'window'], { timeout: 15000 });
    const m = /mCurrentFocus=Window\{[^}]*?\s([\w.]+)\/([\w.$]+)\}/.exec(r.out || '');
    return m ? { pkg: m[1], act: m[2] } : { pkg: '', act: '' };
  } catch (e) { return { pkg: '', act: '' }; }
}

// 「观看广告（3/20）」/「还差17个广告」
function progressOf(s) {
  const t = flat(s).replace(/[（）()]/g, '').replace(/\s/g, '');
  const m = /观看广告[^\d]{0,4}(\d{1,2})\/(\d{1,2})/.exec(t);
  if (m) return { cur: +m[1], total: +m[2] };
  const m2 = /还差\s*(\d{1,2})\s*个/.exec(t);
  if (m2) return { left: +m2[1] };
  if (/观看广告.*已完成|广告任务已完成/.test(t)) return { done: true };
  return null;
}

const isPay = l => PAY.some(p => lf(l).includes(p));

// 打卡页里的「去观看」（不要点它上面那个「快速通」）
function findGo(bot, s) {
  for (const l of s.lines) {
    const t = lf(l);
    if (!/去观看|立即观看|去观看广告/.test(t)) continue;
    if (t.length > 8) continue;
    if (isPay(l)) continue;
    if (l.cy > bot.H * 0.9) continue;
    if (bot.blocked && bot.blocked.has(`${Math.round(l.cx)},${Math.round(l.cy)}`)) continue;
    return l;
  }
  return null;
}

// 「今日广告任务」弹窗里的绿色按钮：去看看广告 / 立即去
function findPopupGo(bot, s) {
  const cands = [];
  for (const l of s.lines) {
    const t = lf(l);
    if (isPay(l)) continue;
    if (/去.{0,2}广告|立即去(?!支付)|去看广告/.test(t) && t.length <= 10) cands.push(l);
  }
  if (!cands.length) return null;
  cands.sort((a, b) => b.cy - a.cy);       // 弹窗按钮通常在下面
  return cands[0];
}

// 广告页上的关闭按钮（字优先，其次右上角 ×，再次固定坐标）
function findAdClose(bot, s) {
  for (const w of AD_CLOSE) {
    for (const l of s.lines) {
      const t = lf(l);
      if (!t.includes(w) || t.length > 12) continue;
      if (isPay(l)) continue;
      if (l.cy > bot.H * 0.95) continue;
      return l;
    }
  }
  const x = closeX(bot, s);
  if (x) return x;
  // 直播间/游戏广告的 × 基本固定在右上
  const top = s.lines.filter(l => l.cy < bot.H * 0.12 && l.cx > bot.W * 0.75)
    .sort((a, b) => b.cx - a.cx)[0];
  return top || null;
}

// 看一个广告：等到该关的时候再关
async function watchAd(bot, log, opt = {}) {
  const minWatch = (opt.minWatch || 26) * 1000;
  const maxWait = (opt.maxWait || 75) * 1000;
  const t0 = Date.now();
  let lastSig = '', still = 0, sawExternal = false;

  while (Date.now() - t0 < maxWait) {
    await sleep(2500);
    const f = fg(bot);
    const external = !!f.pkg && f.pkg !== bot.pkg && !/^com\.kuaishou/.test(f.pkg);
    if (external && !sawExternal) { sawExternal = true; log(`    广告跳到外部 App：${f.pkg}`); }

    const s = await bot.see('广告中');
    const txt = flat(s);
    const el = Date.now() - t0;

    if (REWARDED.test(txt)) { log('    广告奖励已到账'); return { r: 'reward', s }; }
    // 例片标准：广告看完会自己退回打卡页（进度已经 +1）—— 看到打卡进度就是真做完了
    if (el >= 12000 && progressOf(s)) { log('    广告自己退回了打卡页（完成）'); return { r: 'auto', s }; }
    if (PAY.some(p => txt.includes(p)) && /今日广告任务|快速通/.test(txt)) {
      log('    ⚠ 出现付费「快速通」弹窗，直接退');
      return { r: 'paypopup', s };
    }

    const sig = s.lines.map(l => l.t).sort().join('|');
    if (sig === lastSig) still++; else { still = 0; lastSig = sig; }

    // 屏黑了/显示器睡了：唤醒并强亮，否则后面全是空 OCR
    if (s.lines.length < 9) { wake(bot); continue; }

    // 外部 App 卡住不动（广告详情页），看够时间就退
    if (sawExternal && el >= Math.max(minWatch, 12000) && still >= 2) return { r: 'external', s };

    // 只有「看够时长 + 屏幕上出现关闭/跳过入口」才关；纯等时间到就退会拿不到奖励
    if (el >= minWatch) {
      const c = findAdClose(bot, s);
      if (c) { bot.tap(c.cx, c.cy, `关广告:${lf(c).slice(0, 8)}`); await sleep(1500); return { r: 'closed', s }; }
    }
    if (el >= maxWait - 6000) break;
  }
  return { r: 'timeout', s: await bot.see('广告超时') };
}

// 退回打卡页：每次 BACK 都验屏，最多 4 次
async function backToTask(bot, log) {
  for (let i = 0; i < 4; i++) {
    const s = await bot.see(`回打卡页${i ? i : ''}`);
    if (progressOf(s) || (has(s, '观看广告') && has(s, '今日打卡任务'))) return s;
    // 「确认要离开吗」之类先点掉
    const c = pickClose(bot, s);
    if (c && /离开|放弃|退出/.test(lf(c.l))) { bot.tap(c.l.cx, c.l.cy, '确认离开'); await sleep(1200); continue; }
    const f = fg(bot);
    log(`    BACK（当前 ${f.pkg || '未知'}）`);
    bot.md('shell', 'input', 'keyevent', '4');
    await sleep(1600);
  }
  return await bot.see('回打卡页末');
}

// 进打卡页：底栏「去赚钱」→ 找「看广告得金币」那行的按钮
async function openTaskPage(bot, cfg, log) {
  let s = await bot.see('找打卡页');
  if (progressOf(s) || (has(s, '观看广告') && has(s, '打卡'))) return true;

  s = (await openCenter(bot, cfg, log)) || s;

  // 任务中心是长列表，先滑回顶部，再往下找「看广告得金币」那一行
  const rowOf = st => st.lines.find(l => {
    const t = lf(l);
    if (/搜索/.test(t)) return false;
    return /看广告得金币|观看广告|看广告领金币/.test(t);
  });

  const scrollUp = async () => {
    bot.md('shell', 'input', 'swipe', String(Math.round(bot.W * 0.5)), String(Math.round(bot.H * 0.30)),
      String(Math.round(bot.W * 0.5)), String(Math.round(bot.H * 0.80)), '260');
    await sleep(1300);
  };
  const scrollDown = async () => {
    bot.md('shell', 'input', 'swipe', String(Math.round(bot.W * 0.5)), String(Math.round(bot.H * 0.80)),
      String(Math.round(bot.W * 0.5)), String(Math.round(bot.H * 0.30)), '260');
    await sleep(1300);
  };

  for (let i = 0; i < 4 && !rowOf(s); i++) { await scrollUp(); s = await bot.see('滑回顶'); }

  for (let round = 0; round < 6; round++) {
    const row = rowOf(s);
    if (row) {
      log(`  找到任务行：${lf(row).slice(0, 16)}`);
      const sameY = s.lines.filter(l => Math.abs(l.cy - row.cy) < bot.H * 0.045);
      const btns = sameY.filter(l => /领福利|去领取|去观看|立即去|去完成|领取/.test(lf(l))
        && !isPay(l) && Math.round(l.cx) !== Math.round(row.cx));
      if (btns.length) {
        btns.sort((a, b) => b.cx - a.cx);
        bot.tap(btns[0].cx, btns[0].cy, `进广告任务:${lf(btns[0])}`);
        await sleep(4000);
        s = await bot.see('打卡页?');
        if (progressOf(s)) return true;
        if (has(s, '今日打卡任务')) return true;
      } else {
        bot.tap(row.cx + bot.W * 0.1, row.cy, '点任务行');
        await sleep(3500);
        s = await bot.see('打卡页??');
        if (progressOf(s) || has(s, '今日打卡任务')) return true;
      }
    }
    await scrollDown();
    s = await bot.see('任务中心刷');
  }
  return !!progressOf(s);
}

// 快手自己的激励视频（AwardVideoPlayActivity）：「Ns后可领取N金币」
// 倒计时归零后标题会变成「已成功领取N金币」——这时候就不用再点了，直接回首页。
async function rewardVideo(bot, log, opt = {}) {
  const maxWait = (opt.maxWait || 70) * 1000;
  const t0 = Date.now();
  let last = '', still = 0;
  while (Date.now() - t0 < maxWait) {
    await sleep(2000);
    const s = await bot.see('激励视频');
    const t = flat(s);
    if (/已成功领取|观看奖励已领取|领取成功/.test(t)) { log('    已成功领取'); return { r: 'reward', s }; }
    const m = /(\d{1,2})\s*[S秒s]\s*后可领取/.exec(t);
    if (m) {
      const n = +m[1];
      if (n !== +last) { still = 0; last = String(n); } else still++;
      if (n === 0) { log('    倒计时归零'); return { r: 'zero', s }; }
      if (still >= 3) { log(`    倒计时卡在 ${n}s（广告暂停了），放弃这个`); return { r: 'frozen', s }; }
    } else {
      // 没有倒计时了：可能已经在结算页
      if (/领取奖励|再看1个|额外得/.test(t)) return { r: 'inters', s };
    }
  }
  return { r: 'timeout', s: await bot.see('激励视频超时') };
}

// 万能退场：直接拉首页 Activity（奖励已结算，不会丢；也不用连按 BACK）
async function leaveAds(bot, log, cfg) {
  const act = (cfg && cfg.act) || 'com.yxcorp.gifshow.HomeActivity';
  log(`    回首页（am start ${act.split('.').pop()}）`);
  bot.md('shell', 'am', 'start', '-n', `${bot.pkg}/${act}`, '-f', '0x10008000');
  await sleep(2500);
  return await bot.see('回首页后');
}

// 任务中心里「看广告得金币 / 刷广告视频赚金币」这一行
function findAdRow(bot, s) {
  return s.lines.find(l => {
    const t = lf(l);
    if (/搜索/.test(t)) return false;
    return /看广告得金币|观看广告|看广告领金币|刷广告视频/.test(t);
  });
}

// 主循环：点任务按钮 → 看广告 → 回首页 → 再点…
// 打卡页的入口行（任务中心里不止一行会通向它）
function findCheckinRow(bot, s) {
  return s.lines.find(l => {
    const t = lf(l);
    if (/搜索|快速通|跳过今日/.test(t)) return false;
    return /连续打卡|打卡任务|365天|白拿好礼|白拿新款手机/.test(t);
  });
}

// 打开任务中心：优先底栏「去赚钱」；万一那份 AB 列表残缺，再回 feed 点左上角红包宝箱。
// 注意「金币明细 / 金币兑换方式」是明细页，不是任务中心，要退出来。
async function openCenter(bot, cfg, log) {
  const centerish = s => {
    const t = flat(s);
    if (/金币明细|金币兑换方式|现金明细/.test(t)) return false;
    return /任务中心|看广告得金币|刷广告视频赚金币|连续打卡白拿|日常任务|今日打卡任务/.test(t);
  };
  for (let k = 0; k < 4; k++) {
    let s = await bot.see('找任务中心');
    if (/金币明细|金币兑换方式|现金明细/.test(flat(s))) { bot.back('离开金币明细页'); await sleep(1600); continue; }
    if (centerish(s)) return s;

    // ① 底栏「去赚钱」
    const [ex, ey] = bot.P(...(cfg.earnRel || [0.69, 0.974]));
    bot.tap(ex, ey, '底栏去赚钱');
    await sleep(4500);
    s = await bot.see('任务中心');
    if (centerish(s)) return s;

    // ② 回 feed，确认真的在 feed 上再点红包宝箱（宝箱只在 feed 上存在）
    s = await toFeed(bot, cfg, log);
    if (classify(bot, s) === 'feed') {
      const [cx, cy] = bot.P(...(cfg.chestEntry || [0.10, 0.203]));
      bot.tap(cx, cy, '首页红包宝箱');
      await sleep(4500);
      s = await bot.see('宝箱页');
      if (/金币明细|金币兑换方式/.test(flat(s))) { bot.back('离开金币明细页'); await sleep(1500); continue; }
      if (centerish(s)) return s;
    }
    if (s.lines.length < 26) { bot.back('关遮罩弹窗'); await sleep(1600); }
  }
  return null;
}

// 进「完成365天打卡任务」页（里面有「观看广告（x/20）」）
// 稳定入口：回 feed → 点左上角红包宝箱（打开 GrowthRnActivity 任务中心，这份列表里一定有
// 「连续打卡白拿新款手机 去领取」）→ 点去领取 → 打卡页
async function openCheckin(bot, cfg, log) {
  for (let k = 0; k < 3; k++) {
    let s = await bot.see('找打卡页');
    if (progressOf(s) || has(s, '今日打卡任务')) return s;

    // ① 去真·任务中心（宝箱入口最稳）
    s = await openCenter(bot, cfg, log);
    if (!s) { log('  进不去任务中心'); continue; }

    // ② 找「连续打卡」那一行
    let row = findCheckinRow(bot, s);
    for (let w = 0; w < 2 && !row; w++) {
      await sleep(1800);
      s = await bot.see('等列表');
      row = findCheckinRow(bot, s);
    }
    for (let d = 0; d < 3 && !row; d++) {
      bot.md('shell', 'input', 'swipe', String(Math.round(bot.W * .5)), String(Math.round(bot.H * .75)),
        String(Math.round(bot.W * .5)), String(Math.round(bot.H * .35)), '260');
      await sleep(1300);
      s = await bot.see('往下找打卡');
      row = findCheckinRow(bot, s);
    }
    if (!row) {
      // 这份任务列表是 AB 的：有的版本没有「连续打卡」，但有「看广告得金币」→ 走激励视频那条
      if (findAdRow(bot, s)) { log('  这份任务中心没有打卡入口，但有「看广告得金币」→ 走激励视频'); return null; }
      log(`  （第 ${k + 1} 次没找到打卡入口）`);
      continue;
    }

    const btn = s.lines.find(l => Math.abs(l.cy - row.cy) < bot.H * 0.045 && l.cx > bot.W * 0.78
      && /去领取|领福利|去观看|立即去|领取/.test(lf(l)) && !isPay(l));
    log(`  进打卡页：${lf(row).slice(0, 12)}${btn ? ' / ' + lf(btn) : ''}`);
    bot.tap(btn ? btn.cx : Math.round(bot.W * 0.875), btn ? btn.cy : Math.round(row.cy), '进打卡页');
    await sleep(5000);
    const s2 = await bot.see('打卡页');
    if (progressOf(s2) || has(s2, '今日打卡任务')) return s2;
  }
  return null;
}

// 主循环：图里那个流程 ——「看完一个广告 → 退回打卡页 → 再点去观看」，直到 20 个做完
async function grindAds(bot, cfg, log, opt = {}) {
  const max = opt.max || 20;
  const minWatch = opt.minWatch || 26;
  const maxWait = opt.maxWait || 75;
  let done = 0, idle = 0, noGain = 0;
  const stat = { video: 0, task20: 0, frozen: 0, nothing: 0 };
  let lastShow = '', lastCur = null;

  let s = await openCenter(bot, cfg, log);

  // 路线选择（2026-11-24 按用户要求改默认）：
  //   默认 → 打卡页路线（例片 D:\脚本\完成看广告进度的快手脚本案例.mp4 的标准流程）：
  //           任务中心「连续打卡」→ 去领取 → 打卡页「观看广告 x/20」→ 去观看 → 弹窗「去看看广告」
  //           → 看完退回打卡页，进度 +1 → 再点，直到 20/20。
  //   --video → 激励视频路线（任务中心「看广告得金币 领福利」）：每看一条都真到账，
  //           但不一定记进打卡进度 —— 保留着，用户两个都要用。
  //   （--checkin 仍兼容：明确点名打卡页，和默认一致）
  const hasAd = s && findAdRow(bot, s);
  const hasCheckin = s && findCheckinRow(bot, s);
  if (opt.video && hasAd) {
    log('  走激励视频路线（看广告得金币，--video）');
    return await grindRewardVideo(bot, cfg, log, { max, maxWait, stat });
  }
  if (hasCheckin) {
    log('  走打卡页路线（观看广告 x/20，例片标准；--video 可切激励视频）');
  } else if (hasAd) {
    log('  这份任务中心没有打卡入口 → 走激励视频路线（看广告得金币）');
    return await grindRewardVideo(bot, cfg, log, { max, maxWait, stat });
  }

  s = await openCheckin(bot, cfg, log);

  for (let i = 1; s && i <= max; i++) {
    const p = progressOf(s);
    const show = p ? (p.cur != null ? `${p.cur}/${p.total}` : `还差${p.left}`) : '未知';
    if (p && p.done) return { done, stopped: '打卡已完成', stat };
    if (p && p.total && p.cur >= p.total) return { done, stopped: `已做完 ${p.cur}/${p.total}`, stat };
    if (p && p.left === 0) return { done, stopped: '还差 0 个广告', stat };

    log(`── 第 ${i}/${max} 个广告（打卡进度 ${show}）`);
    const go = findGo(bot, s);
    if (!go) {
      // 打卡页上「今日广告任务」弹窗已经开着（上一条广告看完留下的状态）：
      // 没有「去观看」但有弹窗的「去看看广告」—— 直接点它，别傻等重进
      const pg = findPopupGo(bot, s);
      if (pg && /今日广告任务|任选|观看广告/.test(flat(s))) {
        log('  弹窗已开着，直接点「去看看广告」');
        bot.tap(pg.cx, pg.cy, `去看看广告:${lf(pg)}`);
        await sleep(2800);
        const f0 = fg(bot);
        if (/AwardVideoPlayActivity/.test(f0.act)) { /* 下面统一处理 */ }
        // 直接跳到看广告（不重复点弹窗）
        const r0 = /AwardVideoPlayActivity/.test(f0.act)
          ? await rewardVideo(bot, log, { maxWait })
          : await watchAd(bot, log, { minWatch, maxWait });
        log(`  广告结束（${r0.r}）`);
        if (r0.r === 'frozen' || r0.r === 'timeout') stat.frozen++;
        if (/AwardVideoPlayActivity/.test(f0.act)) await leaveAds(bot, log, cfg);
        s = await backToTask(bot, log);
        if (!s) { log('  回不到打卡页了'); return { done, stopped: '回不到打卡页', stat }; }
        const p0 = progressOf(s);
        if (p0 && p0.cur != null) { if (lastCur == null || p0.cur >= lastCur) noGain = 0; else noGain++; lastCur = p0.cur; }
        if (noGain >= 4) return { done, stopped: `连续 4 次进度没动（停在 ${p0 ? p0.cur + '/' + p0.total : '未知'}）`, stat };
        done++;
        continue;
      }
      log('  这一屏没看到「去观看」，重新进一次打卡页');
      s = await openCheckin(bot, cfg, log);
      const go2 = s && findGo(bot, s);
      if (!go2) {
        // 重进之后弹窗也可能开着 —— 再给一次直接点弹窗的机会
        const pg2 = s && findPopupGo(bot, s);
        if (pg2 && /今日广告任务|任选/.test(flat(s))) {
          log('  重进后弹窗开着，点「去看看广告」');
          bot.tap(pg2.cx, pg2.cy, `去看看广告:${lf(pg2)}`);
          await sleep(2800);
          continue;
        }
        log('  回到打卡页还是没有「去观看」（多半已做完或按钮没渲染）');
        return { done, stopped: `找不到去观看（进度 ${show}）`, stat };
      }
      continue;
    }

    bot.tap(go.cx, go.cy, '去观看');
    await sleep(2800);

    // 「今日广告任务 可任选一种方式」中间页：点「去看看广告」，绝不点付费那个
    let s2 = await bot.see('弹窗');
    if (/今日广告任务|任选一种方式|广告完成任务/.test(flat(s2))) {
      const adv = findPopupGo(bot, s2);
      if (adv) { bot.tap(adv.cx, adv.cy, `去看看广告:${lf(adv)}`); await sleep(2800); }
      else { log('  ⚠ 弹窗里没有「去看看广告」，回打卡页重来'); await backToTask(bot, log); continue; }
    }

    const f = fg(bot);
    if (/AwardVideoPlayActivity/.test(f.act)) {
      stat.video++;
      const r = await rewardVideo(bot, log, { maxWait });
      log(`  奖励视频结束（${r.r}）`);
      if (r.r === 'frozen' || r.r === 'timeout') stat.frozen++;
      await leaveAds(bot, log, cfg);
      await sleep(1500);
      s = await openCheckin(bot, cfg, log);
    } else {
      stat.task20++;
      const r = await watchAd(bot, log, { minWatch, maxWait });
      log(`  广告结束（${r.r}）`);
      s = await backToTask(bot, log);          // 单次 BACK，按完验屏
    }

    if (!s) { log('  回不到打卡页了'); return { done, stopped: '回不到打卡页', stat }; }
    const p2 = progressOf(s);
    const show2 = p2 ? (p2.cur != null ? `${p2.cur}/${p2.total}` : `还差${p2.left}`) : '未知';
    log(`  回到打卡页，进度 ${show2}`);
    if (p2 && p2.done) return { done: done + 1, stopped: '打卡已完成', stat };
    if (p2 && p2.total && p2.cur >= p2.total) return { done: done + 1, stopped: `已做完 ${p2.cur}/${p2.total}`, stat };
    if (p2 && p2.left === 0) return { done: done + 1, stopped: '还差 0 个广告', stat };
    // OCR 会把 3 认成 5、4 认成 5：差 1 以内都当「涨了」，只有连续 4 次完全不涨才算真卡住
    if (p2 && p2.cur != null) {
      if (lastCur == null || p2.cur - lastCur >= 1) noGain = 0;
      else if (p2.cur === lastCur) noGain++;
      else noGain = 0;                     // 数字变小 = 认错了，忽略
      lastCur = p2.cur;
    }
    if (noGain >= 4) return { done, stopped: `连续 4 次进度没动（停在 ${show2}）`, stat };
    lastShow = show2;
    done++;
  }

  if (!s) {
    // 打卡页进不去：退回「激励视频」模式，至少还能一个个看
    log('  ⚠ 没进到打卡页，改走任务列表里的广告视频');
    return await grindRewardVideo(bot, cfg, log, { max, maxWait, stat });
  }
  return { done, stopped: `跑满 ${max} 个（进度 ${lastShow}）`, stat };
}

// 备用：任务中心「看广告得金币 / 刷广告视频赚金币」→ 激励视频 → 回首页 → 再点
async function grindRewardVideo(bot, cfg, log, opt = {}) {
  const max = opt.max || 20;
  const maxWait = opt.maxWait || 75;
  const stat = opt.stat || { video: 0, task20: 0, frozen: 0, nothing: 0 };
  let done = 0, idle = 0;
  const [x, y] = bot.P(...(cfg.earnRel || [0.69, 0.974]));

  for (let i = 1; i <= max; i++) {
    let s = await bot.see('任务中心?');
    let row = findAdRow(bot, s);
    if (!row) {
      s = (await openCenter(bot, cfg, log)) || s;
      row = findAdRow(bot, s);
    }
    if (!row) {
      // 任务列表里这行是随机出现的；没有就改从首页红包宝箱拿广告
      log('  任务列表里没有广告行，改从首页红包宝箱进广告');
      const c = await chestAd(bot, cfg, log, { maxWait });
      if (c.r === 'center') { i--; continue; }     // 宝箱就开在任务中心，下轮直接找行
      if (c.r === 'none') return { done, stopped: '任务行和宝箱都进不去广告', stat };
      stat.video += c.r === 'video' ? 1 : 0;
      done++; continue;
    }

    const btn = s.lines.find(l => Math.abs(l.cy - row.cy) < bot.H * 0.04 && l.cx > bot.W * 0.78
      && /领福利|去领取|去观看|立即去|领取/.test(lf(l)) && !isPay(l));
    log(`── 第 ${i}/${max} 个（${lf(row).slice(0, 12)}${btn ? ' / ' + lf(btn) : ''}）`);
    bot.tap(btn ? btn.cx : Math.round(bot.W * 0.875), btn ? btn.cy : Math.round(row.cy), btn ? lf(btn) : '任务按钮');
    await sleep(3500);

    const f = fg(bot);
    const s2 = await bot.see('广告页');
    if (/AwardVideoPlayActivity/.test(f.act) || /\d{1,2}\s*[S秒s]\s*后可领取/.test(flat(s2))) {
      stat.video++;
      const r = await rewardVideo(bot, log, { maxWait });
      log(`  奖励视频（${r.r}）`);
      if (r.r === 'frozen' || r.r === 'timeout') stat.frozen++;
      done++; idle = 0;
    } else if (progressOf(s2)) {
      stat.task20++;
      done++; idle = 0;
    } else {
      log(`  ⚠ 没认出广告页（${f.pkg || '未知'}）`);
      stat.nothing++; idle++;
    }
    await leaveAds(bot, log, cfg);
    await sleep(1500);
    if (idle >= 3) return { done, stopped: '连续 3 次没进去广告', stat };
  }
  return { done, stopped: `跑满 ${max} 个`, stat };
}

// 回首页：走引擎那套脱困（能认出邀请页/详情页/广告页/权限框），比 am start 可靠
async function toFeed(bot, cfg, log) {
  const ok = await escapeToFeed(bot, '回首页');
  if (!ok) await leaveAds(bot, log, cfg);
  await sleep(1200);
  return await bot.see('回首页');
}

// 首页红包宝箱：点一下就是一条奖励广告（任务列表里没有广告行时用它）
async function chestAd(bot, cfg, log, opt = {}) {
  const maxWait = opt.maxWait || 75;
  for (let k = 0; k < 3; k++) {
    await toFeed(bot, cfg, log);
    const [cx, cy] = bot.P(...(cfg.chestEntry || [0.10, 0.203]));
    bot.tap(cx, cy, '首页红包宝箱');
    await sleep(3200);
    const f = fg(bot);
    const s = await bot.see('宝箱广告');
    if (/AwardVideoPlayActivity/.test(f.act) || /\d{1,2}\s*[S秒s]\s*后可领取/.test(flat(s))) {
      const r = await rewardVideo(bot, log, { maxWait });
      log(`  宝箱奖励视频（${r.r}）`);
      await leaveAds(bot, log, cfg);
      await sleep(1500);
      return { r: 'video' };
    }
    // 宝箱打开的其实就是任务中心（GrowthRnActivity）——这不是失败，交给调用方点任务行
    if (has(s, '任务中心') || has(s, '看广告得金币')) {
      log('  宝箱打开的是任务中心');
      return { r: 'center' };
    }
    // 宝箱里也可能弹「开宝箱」按钮或小弹窗
    const c = findPopupGo(bot, s) || pickClose(bot, s);
    if (c) { bot.tap(c.cx, c.cy, `宝箱弹窗:${lf(c)}`); await sleep(2800); continue; }
    if (progressOf(s)) return { r: 'task20' };
  }
  return { r: 'none' };
}

module.exports = { grindAds, watchAd, rewardVideo, leaveAds, chestAd, backToTask, openTaskPage, progressOf, fg, findAdRow, findGo, findPopupGo, findCheckinRow, openCheckin };
