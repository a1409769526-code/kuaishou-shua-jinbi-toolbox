// core/ui.js —— 看屏 + 认页 + 安全脱困
// 这里的每一条规则都对着真机截图/录屏定过，注释写的是「为什么」。
'use strict';
const { raw, sleep } = require('./adb');
const { Vision, find, findAll, soloClose } = require('../vision');

// ── 关键词表 ────────────────────────────────────────────
const DANGER = ['下载', '安装', '版本', '权限', '隐私', '科技有限公司', '应用', '评分', '介绍', '功能', '更新', 'MB'];
const BLOCK = [
  '下载', '安装', '应用商店', '去更新', '升级', '打开应用', '立即打开', '打开看看', '去逛逛',
  '授权', '允许', '充值', '购买', '付费', '开通', '借款', '借钱', '领额度', '申请', '绑定', '支付',
  '分享', '邀请', '评论', '转发', '私信', '发送', '关注',
  '换一个广告', '看详情', '同意', '立即体验', '试玩', '去参与', '去搜索',
  '更快拿奖',            // 河马剧场的「我要更快拿奖」= 跳到广告详情，等于去下别人的 App
  '点击下载', '第三方应用',
  '快速通', '跳过今日',            // 快手的「快速通 / 跳过今日任务」= 要付钱（0.5~0.7 元 + 金币）
];
// 会真的加金币的按钮，按优先级
const DO = [
  { w: '立即打卡', pri: 100 }, { w: '去打卡', pri: 99 }, { w: '立即签到', pri: 98 }, { w: '去签到', pri: 97 },
  { w: '开宝箱', pri: 96 }, { w: '开宝箱得金币', pri: 96 }, { w: '领取宝箱', pri: 95 },
  { w: '一键领取', pri: 92 }, { w: '立即领取', pri: 91 }, { w: '点击领取', pri: 90 },
  { w: '领取奖励', pri: 89 }, { w: '确认领取', pri: 88 }, { w: '开心收下', pri: 87 },
  { w: '仅领取基础奖励', pri: 40 },              // 有它就说明上面还有个更大的「领取」
  { w: '领取', pri: 86 },                        // 光秃秃的「领取」（河马剧场的红按钮）
  { w: '继续观看', pri: 80 }, { w: '继续看', pri: 79 }, { w: '继续播放', pri: 78 },
  { w: '去观看', pri: 70 }, { w: '点击观看', pri: 69 }, { w: '去看内容', pri: 68 }, { w: '去看广告', pri: 67 },
  { w: '去查看', pri: 66 }, { w: '去完成', pri: 64 }, { w: '去领取', pri: 62 }, { w: '领福利', pri: 60 },
  { w: '去抽奖', pri: 59 }, { w: '抽奖', pri: 58 }, { w: '去听书', pri: 56 },
  { w: '每日签到', pri: 58 }, { w: '签到', pri: 57 },
  { w: '知道了', pri: 30 }, { w: '我知道了', pri: 29 }, { w: '好的', pri: 28 },
];
const CLOSE = ['关闭', '以后再说', '暂不', '跳过', '残忍拒绝', '取消', '不再提醒', '拒绝', '稍后再说', '下次再说'];
const LIVE_W = ['小时榜', '成就馆', 'PK段位', '人气榜排名', '为主播', '直播间公告'];

const flat = s => (s.text || '').replace(/\s/g, '').trim();
const sigOf = s => s.lines.map(l => l.t).sort().join('|').slice(0, 400);
const has = (s, w) => flat(s).includes(w);
const countDanger = s => DANGER.filter(w => flat(s).includes(w)).length;

// ── 认页 ────────────────────────────────────────────────
// 真相源已迁到 core/pages.js（纯函数，可离线回放测试）。这里只做两件事：
//   classify()  —— 向后兼容：返回旧引擎认识的字符串（新状态经 LEGACY_MAP 映射），行为不变。
//   classifyEx() —— 新接口：返回结构化 {state, reason, hits, confidence, stale, actionable, requiresUser}。
//                   engine 的「未知/失败/广告/任务暂停交人工」消费这个。
const PAGES = require('./pages');

function classifyEx(bot, s, ctx) {
  return PAGES.classify(s, Object.assign({
    H: bot.H, W: bot.W,
    homeApp: !!(bot.cfg && bot.cfg.feedEntry),   // 美团这类「打开是首页」型 App
    stale: !!(ctx && ctx.stale),
  }, ctx || {}));
}

function classify(bot, s) {
  return PAGES.toLegacy(classifyEx(bot, s).state);
}

// 点掉系统权限框：优先「拒绝」（不给通知权限也不影响刷金币）
function dismissPerm(bot, s) {
  const pick = ['拒绝', '仅在使用中允许', '允许', '始终允许'];
  for (const w of pick) {
    const l = s.lines.find(x => x.t.replace(/\s/g, '') === w || x.t.replace(/\s/g, '') === w + '了');
    if (l) { bot.tap(l.cx, l.cy, `权限框「${l.t}」`); return true; }
  }
  return false;
}

// 弹窗里那个单独的 ×
function closeX(bot, s) {
  const x = soloClose(s.lines);
  if (x) return x;
  for (const l of s.lines) {
    const t = l.t.replace(/\s/g, '');
    if (/^[×✕xX]$/.test(t) && l.cy < bot.H * 0.9) return l;
  }
  return null;
}

function pickDo(bot, s) {
  const navY = bot.H * 0.90;
  const cands = [];
  for (const l of s.lines) {
    if (l.cy > navY) continue;                     // 底栏永远不是任务按钮
    const t = l.t.replace(/\s/g, '');
    if (t.length > 16) continue;
    if (bot.blocked && bot.blocked.has(ck(l))) continue;
    if (BLOCK.some(b => t.includes(b))) continue;
    for (const r of DO) if (t.includes(r.w)) { cands.push({ l, w: r.w, pri: r.pri }); break; }
  }
  if (!cands.length) return null;
  cands.sort((a, b) => b.pri - a.pri);
  return cands[0];
}

const ck = l => `${Math.round(l.cx)},${Math.round(l.cy)}`;
const NOT_CLOSE = ['任务', '跳过今日', '设置', '帮助', '规则', '说明', '隐私', '反馈'];
function pickClose(bot, s) {
  const navY = bot.H * 0.955;
  const cands = [];
  for (const w of CLOSE) for (const l of s.lines) {
    if (l.cy > navY) continue;
    const t = l.t.replace(/\s/g, '');
    if (!t.includes(w) || t.length > 12) continue;
    if (NOT_CLOSE.some(x => t.includes(x))) continue;      // 「跳过今日任务」不是弹窗按钮
    if (bot.blocked && bot.blocked.has(ck(l))) continue;
    cands.push({ l, w });
  }
  if (!cands.length) return null;
  cands.sort((a, b) => b.l.cy - a.l.cy);           // 按钮一定在标题下面
  return cands[0];
}

// ── 机器人的手和眼 ──────────────────────────────────────
class Bot {
  constructor(o) {
    this.serial = o.serial;
    this.W = o.W; this.H = o.H;
    this.pkg = o.pkg; this.act = o.act || '';
    this.dry = !!o.dry;
    this.log = o.log || (() => {});
    this.shotDir = o.shotDir || '';
    this.vision = new Vision(o.scriptDir || require('path').resolve(__dirname, '..'), this.serial);
    this.clicks = new Map();       // 同一坐标反复点没反应就拉黑
    this.blocked = new Set();      // 彻底不再点的坐标（key = "x,y"）
    this.lastPage = '';
    this.pageStreak = 0;
    this.homeTabRel = o.homeTabRel || [0.11, 0.967];   // 底栏「首页」的兜底坐标
    this._triedHome = false;
    // —— 页面识别诊断（用户要求：耗时/连续失败/状态切换/超时原因/截图存证）——
    this.diag = {
      sees: 0,                 // 总识别次数
      uncertain: 0,            // 连续「证据不足/需交人工」次数
      fails: 0,                // 连续读屏/OCR 失败次数
      byState: {},             // 每个状态出现过几次
      transitions: [],         // 状态切换记录（state@时间）
      classifyMsTotal: 0,      // 识别累计耗时
      readMsTotal: 0,          // 读屏+OCR 累计耗时
      lastReason: '',          // 最近一次识别原因
      lastState: '',
      screenshots: [],         // 不确定态存证截图路径
      stopped: '',             // 因何停止（pause reason）
    };
    this.pauseForUser = o.pauseForUser !== false;     // 默认开启：识别不确定即暂停交人工
    this.notify = o.notify || ((m) => this.log('  ⚠ ' + m));
    this.onStale = false;                             // seeEx 置位：本次结果是否复用旧画面
  }
  async start() { await this.vision.start(); }
  stop() { try { this.vision.stop(); } catch (e) {} }
  P(rx, ry) { return [Math.round(this.W * rx), Math.round(this.H * ry)]; }
  md(...a) { raw(['-s', this.serial, ...a]); }
  tap(x, y, note) {
    this.log(`  tap ${note || ''} (${Math.round(x)},${Math.round(y)})`);
    if (!this.dry) this.md('shell', 'input', 'tap', String(Math.round(x)), String(Math.round(y)));
  }
  tapRel(rx, ry, note) { const [x, y] = this.P(rx, ry); this.tap(x, y, note); }
  // v7：dbltap（双击点赞）已删除 —— 用户要求去掉随机点赞，脚本不再双击屏幕。
  swipe(rx1, ry1, rx2, ry2, ms) {
    if (this.dry) return;
    const [x1, y1] = this.P(rx1, ry1), [x2, y2] = this.P(rx2, ry2);
    this.md('shell', 'input', 'swipe', String(x1), String(y1), String(x2), String(y2), String(ms || 260));
  }
  swipeUp() { this.swipe(0.5, 0.72, 0.5, 0.28, 240); }
  swipeDown() { this.swipe(0.5, 0.30, 0.5, 0.78, 200); }
  back(note) {
    this.log(`  BACK ${note || ''}`);
    if (!this.dry) this.md('shell', 'input', 'keyevent', 'KEYCODE_BACK');
  }
  home(note) { this.log(`  HOME ${note || ''}`); if (!this.dry) this.md('shell', 'input', 'keyevent', 'KEYCODE_HOME'); }
  launch() {
    this.log(`  am start ${this.pkg}`);
    if (this.dry) return;
    // -f 0x10008000 = NEW_TASK|CLEAR_TASK：把整个返回栈清掉，从「任意深层页/广告页」直接回主页。
    // 不加这个 flag，单实例的 HomeActivity 会把旧的深层页原样还给你（看起来就像 am start 没用）——
    // 这是之前「广告页怎么拉都拉不回来」的真正原因。
    if (this.act) this.md('shell', 'am', 'start', '-n', `${this.pkg}/${this.act}`, '-f', '0x10008000');
    else this.md('shell', 'monkey', '-p', this.pkg, '-c', 'android.intent.category.LAUNCHER', '1');
  }
  async see(tag) {
    let s = await this.vision.see();
    // 熄屏/黑屏时 OCR 只剩几行：亮屏 + 强亮，再读一次（长跑时这是最常见的「假卡死」）
    if ((s.lines || []).length < 8) {
      try {
        this.md('shell', 'input', 'keyevent', '224');
        this.md('shell', 'svc', 'power', 'stayon', 'true');
      } catch (e) { /* 忽略 */ }
      await new Promise(r => setTimeout(r, 900));
      s = await this.vision.see();
    }
    s.ok = s.ok !== false;
    if (tag && s.lines.length) this.log(`  [${tag}] ${s.lines.length} 行`);
    return s;
  }
  // 结构化识别 + 诊断：读屏耗时、识别耗时、状态计数、状态切换、不确定态存证截图。
  // 返回 { s, ex, readMs, classifyMs }。ex = pages.classify 的结构化结果。
  async seeEx(tag, ctx) {
    const t0 = Date.now();
    const s = await this.see(tag);
    const readMs = Date.now() - t0;
    const c0 = Date.now();
    const ex = classifyEx(this, s, ctx);
    const classifyMs = Date.now() - c0;
    const d = this.diag;
    d.sees++; d.readMsTotal += readMs; d.classifyMsTotal += classifyMs;
    d.lastReason = ex.reason; d.lastState = ex.state;
    d.byState[ex.state] = (d.byState[ex.state] || 0) + 1;
    if (ex.state !== d.lastTransitionState) {
      d.lastTransitionState = ex.state;
      d.transitions.push(`${ex.state}@${new Date().toISOString().slice(11, 19)}`);
      if (d.transitions.length > 200) d.transitions.shift();
    }
    if (ex.state === 'ocr_fail' || ex.state === 'net_error') d.fails++; else d.fails = 0;
    if (ex.requiresUser || !ex.actionable) {
      d.uncertain++;
      // 存证：把当前截图复制进 shotDir，记路径 + 识别原因 + 节点摘要
      try {
        if (this.shotDir && s.shot) {
          const fs = require('fs');
          fs.mkdirSync(this.shotDir, { recursive: true });
          const dst = `${this.shotDir}/uncertain-${d.sees}-${ex.state}.png`;
          fs.copyFileSync(s.shot, dst);
          d.screenshots.push(dst);
          if (d.screenshots.length > 30) d.screenshots.shift();
        }
      } catch (e) { /* 存证失败不影响主流程 */ }
      this.log(`  [识别] ${ex.state} 置信${ex.confidence.toFixed(2)} 用时 读${readMs}ms/判${classifyMs}ms：${ex.reason}`);
    } else {
      d.uncertain = 0;
    }
    return { s, ex, readMs, classifyMs };
  }
  once(key, p) {                                    // 同坐标最多点 2 次
    const n = (this.clicks.get(key) || 0) + 1;
    this.clicks.set(key, n);
    if (n > 2) { this.log(`  跳过（同点已点 ${n - 1} 次没反应）`); this.blocked.add(key); return false; }
    this.tap(p[0], p[1], key);
    return true;
  }
  resetClicks() { this.clicks.clear(); }             // 拉黑的点保留，避免一轮里反复撞墙
}

// ── 广告 / 领取条 ───────────────────────────────────────
// 用户实测的正确顺序：先关中途弹窗（那个 × 在屏幕中上部），再等读秒，
// 最后点顶部「已成功领取N金币」那一行的 ×，金币才真的入账。
//
// 另一类广告（河马剧场常见）是「奖励将于15秒后发放 + 我要更快拿奖」：
// 想拿奖必须点进广告详情看 15 秒，而点进去等于去下载别人的 App ——
// 按用户的规矩不点，这类直接「放弃奖励离开」，绝不为了几个金币装软件。
async function handleAd(bot, s) {
  const f = flat(s);

  // ⓪ 已经弹「确认要离开吗？」→ 放弃奖励离开（继续等也不会发奖）
  if (/确认要离开吗|放弃奖励离开/.test(f)) {
    const give = s.lines.find(l => /放弃奖励离开|放弃.*离开/.test(l.t));
    if (give) { bot.tap(give.cx, give.cy, '放弃奖励离开'); await sleep(1600); return 'ad-giveup'; }
    bot.tapRel(0.30, 0.55, '放弃奖励离开(坐标)');
    await sleep(1600);
    return 'ad-giveup';
  }

  // ⓪b 「我要更快拿奖 / 直接点击并浏览广告详情」= 要跳到广告详情才发奖 → 放弃
  if (/我要更快拿奖|更快拿奖|直接点击并浏览广告详情/.test(f)) {
    bot.log('    这类广告要跳去下载别人的 App 才发奖，放弃');
    const x = closeX(bot, s);
    if (x) { bot.tap(x.cx, x.cy, '广告×'); await sleep(1500); return 'ad-giveup'; }
    const [cx, cy] = bot.adCloseRel || [0.913, 0.088];
    bot.tapRel(cx, cy, '广告×右上角');
    await sleep(1600);
    return 'ad-giveup';
  }

  // ① 中途诱导弹窗「再看1个 最高领3000金币」
  if (/再看[1-9]个|最高领\d*金币/.test(f)) {
    const x = closeX(bot, s);
    if (x && x.cy > bot.H * 0.18 && x.cy < bot.H * 0.75) { bot.tap(x.cx, x.cy, '关诱导弹窗×'); await sleep(1500); return 'ad-popup'; }
    bot.tapRel(0.79, 0.385, '诱导弹窗×兜底');
    await sleep(1400);
    return 'ad-popup';
  }
  // ② 提前退出确认：必须点「继续观看」，否则倒计时不动
  if (/再看\s*\d+\s*秒可得|再看\d+秒/.test(f) && find(s.lines, '继续观看')) {
    const y = find(s.lines, '继续观看');
    bot.tap(y.cx, y.cy, '继续观看');
    await sleep(2000);
    return 'ad-continue';
  }
  // ③ 结算完成：顶部状态条「已成功领取N金币 ×」（OCR 常认成「已成珈领取」）
  const bar = s.lines.find(l => /领取/.test(l.t) && /金币/.test(l.t) &&
    !/后可|再看|将可|待领取|可领取/.test(l.t) && l.cy < bot.H * 0.14 && l.t.replace(/\s/g, '').length < 26);
  if (bar) {
    bot.tap(bar.x + bar.w - Math.round(bar.h * 0.75), bar.cy, '领取条×');
    await sleep(2000);
    return 'ad-claim';
  }
  if (/后可领取|后可领|\d+\s*[sS]\s*后可|倒计时|奖励将于\d+秒|观看满\d+秒/.test(f)) return 'ad-wait';

  // ④ 广告页常见的「跳过广告 5」/「跳过 3s」
  const skip = s.lines.find(l => /跳过/.test(l.t) && l.cy < bot.H * 0.2);
  if (skip) { bot.tap(skip.cx, skip.cy, '跳过广告'); await sleep(1500); return 'ad-skip'; }

  return null;
}

function fgPkg(bot) {
  try {
    const r = raw(['-s', bot.serial, 'shell', 'dumpsys', 'window'], { timeout: 15000 });
    const m = /mCurrentFocus=Window\{[^}]*?\s([\w.]+)\//.exec(r.out || '');
    return m ? m[1] : '';
  } catch (e) { return ''; }
}

// ── 安全脱困：把「卡在任意页」救回视频流 ────────────────
// 铁律：只有在「确认不是首页、也不是广告页」的时候才按 BACK，且每按一次
//       都必须重新看一眼屏幕。连按 BACK 会直接退出 App（丢奖励）。
async function escapeToFeed(bot, reason, opt = {}) {
  bot.log(`  ⚠ 脱困（${reason}）`);
  let backs = 0, adWaits = 0, adTries = 0, escUncertain = 0;
  bot._triedHome = false;
  for (let i = 0; i < 6; i++) {
    const s = await bot.see('脱困' + (i + 1));
    const ex = classifyEx(bot, s);
    const k = PAGES.toLegacy(ex.state);
    bot.log(`    当前页=${k}（state=${ex.state} ${ex.reason}）`);
    // 读屏/OCR 失败 或 加载中：不是「App 死了」，等画面稳定重看，绝不乱 launch/盲点
    if (bot.pauseForUser && (ex.state === 'ocr_fail' || ex.state === 'net_error' || ex.state === 'loading')) {
      escUncertain++;
      if (escUncertain >= 3) { bot.notify && bot.notify('脱困中连续读屏失败/加载中，停止盲操作，交人工'); return false; }
      await sleep(1800); continue;
    }

    // 前台跑到系统界面/别的 App（盲点会点出设置面板）→ 先拉回本 App，再谈脱困
    const pkgNow = fgPkg(bot);
    if (pkgNow && !pkgNow.startsWith(bot.pkg)) {
      bot.log(`  ⚠ 前台不是本 App（${pkgNow}），先拉回来`);
      bot.back('关掉系统面板');
      await sleep(700);
      bot.launch();
      await sleep(3200);
      continue;
    }
    if (k === 'feed') return true;
    if (k === 'blank') { await sleep(2200); bot.launch(); await sleep(3500); continue; }
    if (k === 'perm') { dismissPerm(bot, s); await sleep(1500); continue; }
    if (k === 'exitPrompt') { bot.tapRel(0.5, 0.5, '点掉退出提示'); await sleep(700); continue; }
    if (k === 'ad') {
      const r = await handleAd(bot, s);
      bot.log(`    广告处理 → ${r || '未识别'}`);
      if (r === 'ad-wait') {
        adWaits++;
        if (adWaits <= 2) { await sleep(6000); continue; }
        // 读秒不动 = 这类广告要你去点广告详情才发奖。开启人工闸门时**不盲点**广告×，交人工；
        // 关闸（旧行为）才按坐标点。
        if (bot.pauseForUser) { bot.notify && bot.notify('广告读秒不动，不盲点关闭，交您手动处理'); return false; }
        const [cx, cy] = bot.adCloseRel || [0.913, 0.088];
        bot.tapRel(cx, cy, '广告×放弃奖励');
        await sleep(1800);
        continue;
      }
      // 「再看1个/领取奖励」这种结算弹窗没有可点的 ×，点两次没变化就直接拉首页
      adTries++;
      if (adTries >= 2) { bot.log('    广告关不掉，直接拉首页 Activity'); break; }
      continue;
    }
    if (k === 'live') {
      bot.tapRel(0.045, 0.06, '直播间左上角返回');
      await sleep(1400);
      const s2 = await bot.see('离开直播');
      if (classify(bot, s2) === 'feed') return true;
      bot.launch(); await sleep(3200);
      continue;
    }
    if (k === 'danger') {
      bot.tapRel(0.045, 0.06, '落地页左上角返回');
      await sleep(1500);
      const s2 = await bot.see('离开落地页');
      if (classify(bot, s2) !== 'danger' && classify(bot, s2) === 'feed') return true;
      bot.launch(); await sleep(3200);
      continue;
    }
    // profile / detail / earn / unknown：先把弹窗关掉，再考虑退
    const before = sigOf(s);

    // ① 有底栏 → 点底栏「首页」，这是最安全的回法（BACK 在首页会退 App）
    const homeTab = s.lines.find(l => /^(首页|推荐|关注)$/.test(l.t.replace(/\s/g, '')) && l.cy > bot.H * 0.88);
    const hasNav = s.lines.filter(l => l.cy > bot.H * 0.88 && l.t.replace(/\s/g, '').length <= 4).length >= 2;
    if (!bot._triedHome && (homeTab || (hasNav && (k === 'earn' || k === 'detail')))) {
      bot._triedHome = true;
      if (homeTab) bot.tap(homeTab.cx, homeTab.cy, '底栏首页');
      else bot.tapRel(bot.homeTabRel[0], bot.homeTabRel[1], '底栏首页(坐标兜底)');
      await sleep(1900);
      const s2 = await bot.see('点底栏后');
      if (classify(bot, s2) === 'feed') { bot._triedHome = false; return true; }
      if (sigOf(s2) !== before) { bot._triedHome = false; continue; }
    }

    // ② 没有底栏（用户主页/详情页就是这样）→ 只按一次 BACK，按完必须验屏
    if (backs >= 2) break;
    bot.back(`第${backs + 1}次（${k}）`);
    backs++;
    await sleep(1300);
    const s2 = await bot.see('BACK 之后');
    const k2 = classify(bot, s2);
    bot._triedHome = false;
    if (k2 === 'feed') return true;
    if (sigOf(s2) === before) {
      bot.log('    BACK 后画面没变，改用 am start');
      break;
    }
    if (k2 === 'ad' || k2 === 'danger') continue;
  }
  // 最后一招：把 App 主 Activity 拉到前台（不杀进程、不丢奖励）
  bot.launch();
  await sleep(3800);
  const s3 = await bot.see('拉回后');
  const k3 = classify(bot, s3);
  bot.log(`  脱困结束 → ${k3}`);
  return k3 === 'feed';
}

module.exports = { Bot, classify, classifyEx, handleAd, escapeToFeed, fgPkg, pickDo, pickClose, closeX, dismissPerm, flat, sigOf, has, find, findAll, soloClose, DANGER, BLOCK, DO, PAGES };
