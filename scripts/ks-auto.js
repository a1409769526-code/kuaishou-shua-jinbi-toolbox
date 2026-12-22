// ks-auto.js v5 —— 快手极速版自动刷金币（OCR 驱动 + 通用设备 + 分辨率自适应）
//
// 相对 v4 的关键修正：
//   1. 广告流程按真机实测顺序重写：先关掉中途的「再看1个 最高领3000金币」诱导弹窗，
//      再等倒计时走完，最后点左上角「已成功领取N金币」那条的 ×。
//      —— 绝不 force-stop 掉还没结算的广告，否则金币白刷。
//   2. 不写死设备串号：自动挑一台已授权的 USB 设备（可用 --serial 指定）。
//   3. 不写死分辨率：所有固定坐标按 wm size 自动缩放，任何手机都能用。
//
// 用法:
//   node ks-auto.js --loop                    一直挂着刷（桌面快捷方式用这个）
//   node ks-auto.js --rounds 3 --swipes 12
//   node ks-auto.js --serial XXXXX            指定设备
//   node ks-auto.js --box off                 不开宝箱任务
//   node ks-auto.js --dry                     干跑
'use strict';
const { execFileSync } = require('child_process');
const fs = require('fs');
const path = require('path');
const { PNG } = require('pngjs');
const { Vision, find, soloClose, listDevices, pickDevice } = require('./vision');

const ROOT = fs.existsSync(path.join(__dirname, 'data')) ? __dirname : path.resolve(__dirname, '..');
const ADB = process.env.ADB_PATH || 'C:\\Android\\platform-tools\\adb.exe';
const LOGDIR = path.join(ROOT, 'logs');
const SHOTDIR = path.join(ROOT, 'data', 'shots');
const PKG = 'com.kuaishou.nebula';

// ── 参数 ────────────────────────────────────────────────
const argv = process.argv.slice(2);
function argOf(name, def) {
  const i = argv.indexOf('--' + name);
  return i >= 0 && i + 1 < argv.length ? argv[i + 1] : def;
}
const ROUNDS = parseInt(argOf('rounds', '3'), 10);
const SWIPES = parseInt(argOf('swipes', '10'), 10);
const BOX = argOf('box', 'on') !== 'off';
const LOOP = argv.includes('--loop');
const GAP = parseInt(argOf('gap', '5'), 10);
const DRY = argv.includes('--dry');
if (DRY) process.env.KS_DRY = '1';
if (argOf('serial', '')) process.env.ADB_SERIAL = argOf('serial', '');

fs.mkdirSync(LOGDIR, { recursive: true });
fs.mkdirSync(SHOTDIR, { recursive: true });
const LOGFILE = path.join(LOGDIR, 'ks-auto-' + new Date().toISOString().replace(/[:.]/g, '-') + '.log');

function log(m) {
  const line = `[${new Date().toISOString().slice(11, 19)}] ${m}`;
  console.log(line);
  try { fs.appendFileSync(LOGFILE, line + '\n', 'utf8'); } catch (e) {}
}

// ── 设备与分辨率 ────────────────────────────────────────
let SERIAL = '';
let W = 1080, H = 2400;
let SX = 1, SY = 1;

function adb(...a) {
  if (!SERIAL) return '';
  try {
    return execFileSync(ADB, ['-s', SERIAL, ...a], { encoding: 'utf8', timeout: 60000, stdio: ['ignore', 'pipe', 'pipe'] });
  } catch (e) {
    const msg = String((e && e.stderr) || (e && e.message) || e).split('\n')[0];
    log('adb 失败: ' + msg);
    return '';
  }
}
function initDevice() {
  SERIAL = pickDevice();
  const sz = adb('shell', 'wm', 'size');
  const m = /(\d+)\s*x\s*(\d+)/.exec(sz);
  if (m) { W = +m[1]; H = +m[2]; }
  SX = W / 1080; SY = H / 2400;
  log(`设备 ${SERIAL}  分辨率 ${W}x${H}  缩放 ${SX.toFixed(3)}/${SY.toFixed(3)}`);
}
// 基准坐标（按 1080x2400 写），过 P() 换算到真机
function P(x, y) { return [Math.round(x * SX), Math.round(y * SY)]; }
const XY = {
  tabHome: () => P(113, 2319),
  tabEarn: () => P(745, 2319),
  topRightX: () => P(1018, 329),
};

const sleep = ms => new Promise(r => setTimeout(r, ms));

// 同一坐标反复点没效果就拉黑（避免在游戏卡片「去领取」上死循环）
const CLICK_TRIES = new Map();
function resetClickTries() { CLICK_TRIES.clear(); }
function tapOnce(key, p, note) {
  const n = (CLICK_TRIES.get(key) || 0) + 1;
  CLICK_TRIES.set(key, n);
  if (n > 2) { log(`  跳过（已点过 ${n - 1} 次没反应）${note || ''}`); return false; }
  tap(p, note);
  return true;
}

function tap(p, note) {
  log(`  tap ${note || ''} (${p[0]},${p[1]})`);
  if (!DRY) adb('shell', 'input', 'tap', String(p[0]), String(p[1]));
}
function back(note) {
  log(`  BACK ${note || ''}`);
  if (!DRY) adb('shell', 'input', 'keyevent', 'KEYCODE_BACK');
}
function home(note) {
  log(`  HOME ${note || ''}`);
  if (!DRY) adb('shell', 'input', 'keyevent', 'KEYCODE_HOME');
}
function swipeUp() {
  if (!DRY) {
    const a = P(540, 1700), b = P(540, 700);
    adb('shell', 'input', 'swipe', String(a[0]), String(a[1]), String(b[0]), String(b[1]), '260');
  }
}
// 内容往下移 = 回到列表顶部
function swipeDown() {
  if (!DRY) {
    const a = P(540, 700), b = P(540, 1900);
    adb('shell', 'input', 'swipe', String(a[0]), String(a[1]), String(b[0]), String(b[1]), '200');
  }
}

// ── 单实例锁 ────────────────────────────────────────────
const LOCK = path.join(ROOT, 'data', '.ks-auto.lock');
function acquireLock() {
  try {
    const old = parseInt(fs.readFileSync(LOCK, 'utf8'), 10);
    if (old && old !== process.pid) {
      try { process.kill(old, 0); log(`已有实例在跑 (PID ${old})，本次不重复启动`); process.exit(2); } catch (e) {}
    }
  } catch (e) {}
  try { fs.writeFileSync(LOCK, String(process.pid)); } catch (e) {}
  const bye = () => { try { fs.unlinkSync(LOCK); } catch (e) {} };
  process.on('exit', bye);
  process.on('SIGINT', () => { bye(); process.exit(130); });
}

// ── 画面静止检测（刷视频用，比 OCR 快）────────────────────
async function grabPng() {
  if (DRY) return null;
  try {
    const buf = execFileSync(ADB, ['-s', SERIAL, 'exec-out', 'screencap', '-p'], { timeout: 60000, maxBuffer: 32 * 1024 * 1024 });
    return PNG.sync.read(buf);
  } catch (e) { return null; }
}
function savePng(png, name) {
  if (!png) return '';
  const f = path.join(SHOTDIR, `ksa-${new Date().toISOString().slice(0, 19).replace(/[:T]/g, '')}-${name}.png`);
  try { fs.writeFileSync(f, PNG.sync.write(png)); return f; } catch (e) { return ''; }
}
function diffRatio(a, b) {
  if (!a || !b) return 1;
  let hit = 0, n = 0;
  const y1 = Math.round(120 * SY), y2 = Math.round(2180 * SY), step = Math.round(12 * SX) || 12;
  for (let y = y1; y < y2; y += step) {
    for (let x = 0; x < a.width; x += step) {
      const i = (a.width * y + x) << 2;
      const d = Math.abs(a.data[i] - b.data[i]) + Math.abs(a.data[i + 1] - b.data[i + 1]) + Math.abs(a.data[i + 2] - b.data[i + 2]);
      if (d > 40) hit++;
      n++;
    }
  }
  return n ? hit / n : 1;
}

// ── OCR 视野 ────────────────────────────────────────────
let vision = null;
async function see(note) {
  const s = await vision.see();
  if (!s.ok) { log(`  看不清(${s.error || '?'})`); return { lines: [], text: '', ok: false }; }
  if (note) log(`  [${note}] ${s.lines.length} 行`);
  return s;
}

// ── 文字规则 ────────────────────────────────────────────
const BLOCK_WORDS = [
  // ── 会下载 / 安装 / 跳转外部 App 的，一律不点 ──
  '下载', '安装', '安装包', '继续安装', '完成安装', '应用商店', '去更新', '升级',
  '打开应用', '立即打开', '打开看看', '打开看看', '去逛逛', '去参与', '去搜索',
  '喂饲料', '添加组件', '添加到桌面', '添加桌面', '打开', '唤醒',
  // ── 会让账号有风险 / 花钱的 ──
  '授权', '允许', '充值', '购买', '付费', '开通', '借款', '借钱', '领额度',
  '去申请', '立即申请', '领取额度', '绑定', '投币', '支付',
  // ── 社交动作（会发出去东西） ──
  '关注', '分享', '邀请', '评论', '转发', '私信', '发送',
  // ── 广告里的坑 ──
  '换一个广告', '看详情', '详情', '同意', '立即体验', '试玩',
];

// 命中两个以上就判定这是「应用商店 / 广告落地页」，整页一个任务按钮都不许点
const DANGER_PAGE = [
  '下载', '安装', '版本', '权限', '隐私', '科技有限公司', '应用', '打开',
  'MB', '评分', '介绍', '功能', '更新',
];
function isDangerPage(flat) {
  let n = 0;
  for (const w of DANGER_PAGE) if (flat.includes(w)) n++;
  return n >= 3;
}
const DO_RULES = [
  { w: '立即打卡', pri: 100 },
  { w: '去签到', pri: 95 }, { w: '立即签到', pri: 95 },
  { w: '一键领取', pri: 90 }, { w: '立即领取', pri: 90 },
  { w: '领取奖励', pri: 88 }, { w: '确认领取', pri: 88 },
  { w: '开心收下', pri: 85 }, { w: '点击领取', pri: 85 },
  { w: '继续观看', pri: 80 },                    // 广告提前退出的确认，点它才能拿满
  { w: '去看内容', pri: 75 }, { w: '去看广告', pri: 75 },
  { w: '继续赚钱', pri: 70 },
  { w: '去打卡', pri: 68 },
  { w: '去领取', pri: 60 }, { w: '领福利', pri: 60 }, { w: '去完成', pri: 60 },
  { w: '知道了', pri: 40 }, { w: '我知道了', pri: 40 }, { w: '好的', pri: 38 },
];
const CLOSE_WORDS = ['关闭', '以后再说', '暂不', '跳过', '残忍拒绝', '取消', '不再提醒', '拒绝'];

function pickDo(lines) {
  const cands = [];
  const navY = H * 0.90;                                        // 底栏（首页/朋友/去赚钱/我）在下方 10%，永远不是任务按钮
  for (const l of lines) {
    if (l.cy > navY) continue;
    const t = l.t.replace(/\s/g, '');
    if (t.length > 16) continue;                                  // 长句多是标题，不是按钮
    if (BLOCK_WORDS.some(b => t.includes(b))) continue;
    if ((CLICK_TRIES.get(Math.round(l.cx) + ',' + Math.round(l.cy)) || 0) > 2) continue;
    for (const r of DO_RULES) {
      if (t.includes(r.w)) { cands.push({ line: l, word: r.w, pri: r.pri }); break; }
    }
  }
  if (!cands.length) return null;
  cands.sort((a, b) => b.pri - a.pri);
  return cands[0];
}function pickClose(lines) {
  const navY = H * 0.96;                 // 只排除最底那条导航栏（约 0.97H）
  const cands = [];
  for (const w of CLOSE_WORDS) {
    for (const l of lines) {
      if (l.cy > navY) continue;
      const t = l.t.replace(/\s/g, '');
      if (!t.includes(w)) continue;
      if (t.length > 12) continue;       // 排除「关闭或开启行为影响。」这类正文
      cands.push({ line: l, word: w });
    }
  }
  if (!cands.length) return null;
  // 同一文案常出现两次（顶部标题 + 底部按钮），按钮一定在下面 → 取 cy 最大的
  cands.sort((a, b) => b.line.cy - a.line.cy);
  return cands[0];
}
function hasBottomNav(lines) {
  return !!(find(lines, '首页') && find(lines, '去赚钱'));
}
// 直播间：底栏被弹幕/礼物挡住，BACK 也退不干净，只能直接拉回首页。
// 判定必须用首页视频里绝不会出现的词（「说点什么」「直播间」普通视频页也有，不能用）。
function isLiveRoom(lines) {
  return !!(find(lines, '小时榜') || find(lines, '成就馆') || find(lines, 'PK段位') ||
            find(lines, '人气榜排名') || find(lines, '为主播'));
}
function flatOf(s) { return s.text.replace(/\s/g, ''); }
// 在指定纵向区间里找一个「只有 × 的行」
function closeXIn(lines, y0, y1) {
  for (const l of lines) {
    const t = l.t.replace(/\s/g, '');
    if (/^[×✕xXⅩ]$/.test(t) && l.cy >= y0 && l.cy <= y1) return l;
  }
  return null;
}

// ── 广告页状态机（用户实测的正确顺序）─────────────────────
// 返回: 'ad-popup' 关掉诱导弹窗 / 'ad-claim' 点了领取条× / 'ad-wait' 还在读秒
//       'ad-stuck' 兜底 / null 不是广告页
async function handleAdPage(s) {
  const flat = flatOf(s);

  // ① 中途诱导弹窗「再看1个 最高领3000金币」盖在最上层，必须先关掉它
  //    它的 × 在屏幕中上部（约 0.39H），绝不能误点顶部状态条那个 ×（约 0.08H）
  if (/再看[1-9]个|最高领\d*金币/.test(flat)) {
    const x = closeXIn(s.lines, H * 0.22, H * 0.72);
    if (x) { tap([x.cx, x.cy], '关诱导弹窗×'); await sleep(1600); return 'ad-popup'; }
    tap(P(854, 925), '诱导弹窗×兜底');
    await sleep(1500);
    return 'ad-popup';
  }

  // ② 提前退出确认：「再看20秒可得170金币」+「继续观看」。
  //    必须点「继续观看」，否则倒计时卡住不动，等多久都领不到。
  //    （「换一个广告」绝不能点，点了当前这个奖励清零）
  if (/再看\d+秒可得/.test(flat)) {
    const go = s.lines.find(l => /继续观看/.test(l.t));
    if (go) { tap([go.cx, go.cy], '继续观看'); await sleep(2200); return 'ad-continue'; }
    return 'ad-wait';
  }

  // ③ 已经结算：「已成功领取N金币 ×」。OCR 常认成「已成珈领取」，
  //    所以用「领取+金币」双关键词，但必须排除「后可领取/再看」（那还在倒计时）,
  //    并限制在状态条那一行（cy < 0.14H）。
  const topBar = s.lines.find(l =>
    /领取/.test(l.t) && /金币/.test(l.t) &&
    !/后可|再看|将可|待领取|可领取/.test(l.t) &&
    l.cy < H * 0.14 && l.t.replace(/\s/g, '').length < 26);
  if (topBar) {
    const tx = topBar.x + topBar.w - Math.round(topBar.h * 0.75);
    tap([tx, topBar.cy], '领取条×');
    await sleep(2200);
    return 'ad-claim';
  }

  // ④ 正常读秒：等
  if (/后可领取|后可领|S后可/.test(flat)) return 'ad-wait';

  return null;
}

// ── 一步智能动作 ────────────────────────────────────────
async function smartStep(tag) {
  const s = await see(tag);
  if (!s.lines.length) {
    // 白屏/加载中：只等 + 拉前台，绝不 BACK（BACK 会退出 App）
    log('  空白页，等 2.5s 后拉前台');
    await sleep(2500);
    adb('shell', 'am', 'start', '-n', `${PKG}/com.yxcorp.gifshow.HomeActivity`);
    await sleep(2500);
    return 'blank';
  }

  // 0a) 「再按一次返回键退出」 —— BACK 已经按过了，再按 App 就退到桌面。
  //     必须点屏幕中间把提示消掉，然后继续，绝不能再来一次 BACK。
  if (/再按一次返回键退出|再按一次.*退出/.test(flatOf(s))) {
    log('  出现「再按一次返回键退出」，点屏幕取消');
    tap(P(540, 1150), '点一下取消退出');
    await sleep(900);
    return 'exitprompt';
  }

  // 0b) 首页左边的抽屉菜单被滑出来了（扫一扫 / 快手小店 / 常用小程序 / 草稿箱）
  //     点右侧那条视频区域就能收回去。
  if (find(s.lines, '扫一扫') && find(s.lines, '快手小店') &&
      (find(s.lines, '常用小程序') || find(s.lines, '草稿箱'))) {
    log('  侧边栏被拉开，点右侧收回');
    tap(P(980, 800), '点右侧关闭侧边栏');
    await sleep(1200);
    return 'sidebar';
  }

  // 0) 直播间死路交给后面的「全屏页脱困」处理：点左上角返回箭头才是唯一有效退法
  if (isLiveRoom(s.lines)) {
    log('  在直播间');
    await escapeFullScreen(1);
    return 'live';
  }

  const ad = await handleAdPage(s);
  if (ad) return ad;

  // 应用商店 / 下载落地页：一个任务按钮都不许点，只找关闭，找不到就回首页。
  // 这是「脚本自己把软件装上」的唯一入口，必须在这里掐死。
  // 特别注意这种页底部是「安装 / 取消」上下排列，位置挨得很近，只点左上角返回箭头最安全。
  if (isDangerPage(flatOf(s))) {
    log('  ⚠ 这是下载/安装落地页，禁止点任何按钮');
    // 应用商店/广告落地页在快手里是独立 Activity，点「首页」tab 会被它吃掉。
    // 实测最有效的是直接 am start 把快手的 HomeActivity 拉到前台（不杀进程、不丢奖励）。
    for (let k = 0; k < 3; k++) {
      if (k === 0) {
        log('  用 am start 拉回快手');
        adb('shell', 'am', 'start', '-n', `${PKG}/com.yxcorp.gifshow.HomeActivity`);
      } else if (k === 1) {
        tap(P(100, 200), '左上角返回');
      } else {
        tap(P(1010, 200), '右上角×');
      }
      await sleep(2000);
      const sn = await see('离开后');
      if (!isDangerPage(flatOf(sn))) {
        // 顺手把顶部「已成功领取N金币 ×」收掉，奖励才算真入账
        const tb = sn.lines.find(l =>
          /领取/.test(l.t) && /金币/.test(l.t) &&
          !/后可|再看|将可|待领取|可领取/.test(l.t) && l.cy < H * 0.14);
        if (tb) {
          tap([tb.x + tb.w - Math.round(tb.h * 0.75), tb.cy], '领取条×');
          await sleep(1500);
        }
        return 'danger-close';
      }
    }
    tap(XY.tabHome(), '首页');
    await sleep(1800);
    return 'danger-close';
  }

  const doIt = pickDo(s.lines);
  if (doIt) {
    const key = Math.round(doIt.line.cx) + ',' + Math.round(doIt.line.cy);
    const did = tapOnce(key, [doIt.line.cx, doIt.line.cy], `「${doIt.line.t}」`);
    await sleep(2400);
    return did ? 'do:' + doIt.word : 'skip';
  }

  const cl = pickClose(s.lines);
  if (cl) {
    tap([cl.line.cx, cl.line.cy], `「${cl.line.t}」`);
    await sleep(1500);
    return 'close';
  }

  if (hasBottomNav(s.lines) && !find(s.lines, '任务中心') && !find(s.lines, '我的金币')) return 'feed';

  const x = soloClose(s.lines);
  if (x) { tap([x.cx, x.cy], '独立×'); await sleep(1200); return 'x'; }

  // 兜底：没有底栏 = 全屏内容页（广告 / 落地页 / 短剧）。
  // 这种页面绝对不能 BACK —— BACK 会把广告退出，奖励不结算，等于白看。
  if (!hasBottomNav(s.lines)) {
    log('  疑似全屏页（广告/落地页），不 BACK，静等 6s');
    await sleep(6000);
    return 'wait';
  }

  // 还有底栏说明不是全屏页。这里也不按 BACK —— 在首页按 BACK 会弹
  // 「再按一次返回键退出」，按第二下直接退到桌面，未结算的奖励全丢。
  // 改用点「首页」tab 的方式回到视频流。
  log('  认不出的页面，点「首页」回去');
  tap(XY.tabHome(), '首页');
  await sleep(1600);
  return 'back';
}

// ── 子流程 ──────────────────────────────────────────────
async function ensureForeground() {
  adb('shell', 'svc', 'power', 'stayon', 'true');
  adb('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP');
  await sleep(400);
  adb('shell', 'wm', 'dismiss-keyguard');
  await sleep(600);
  adb('shell', 'am', 'start', '-n', `${PKG}/com.yxcorp.gifshow.HomeActivity`);
  await sleep(5200);
  const s = await see('启动后');
  log(`  当前：${s.text.slice(0, 70).replace(/\|/g, ' ')}`);
}

// 任务中心连续做有意义的事
async function workEarn(maxSteps) {
  let adRounds = 0, idle = 0, lastSig = '', sameSig = 0, popupTries = 0, waitRounds = 0, claimTries = 0;
  for (let i = 1; i <= maxSteps; i++) {
    const r = await smartStep(`任务${i}`);
    log(`  步骤${i} → ${r}`);

    if (r === 'feed') { log('  已回到首页'); return true; }

    if (r === 'ad-wait') {
      adRounds++;
      if (adRounds > 20) { log('  ⚠ 广告读秒太久(100s)，放弃本次广告'); break; }
      await sleep(5000);
      i--;
      continue;
    }
    if (r === 'wait') {
      waitRounds++;
      log(`  全屏页无进展（第 ${waitRounds} 次），脱困`);
      await escapeFullScreen(waitRounds);
      if (waitRounds > 9) {
        // 兜底：软的脱困手段全试过了还在原地，这条广告的奖励肯定已经废了，
        // 此时才允许 force-stop —— 这是唯一能把 App 从卡死的广告层里拽出来的办法。
        log('  ⚠ 脱困 9 次无效，强制重启 App 收尾（这条广告的奖励已放弃）');
        adb('shell', 'am', 'force-stop', PKG);
        await sleep(1600);
        adb('shell', 'am', 'start', '-n', `${PKG}/com.yxcorp.gifshow.HomeActivity`);
        await sleep(5200);
        return false;
      }
      i--;
      continue;
    }
    waitRounds = 0;
    if (r === 'ad-claim') {
      claimTries++;
      if (claimTries > 5) {
        log('  ⚠ 领取条点了 5 次还在，脱困');
        claimTries = 0;
        await escapeFullScreen(2);
      }
      adRounds = 0; popupTries = 0; i--; continue;
    }
    if (r === 'ad-continue') { claimTries = 0; adRounds = 0; popupTries = 0; i--; continue; }
    if (r === 'danger-close' || r === 'danger-home') { i--; continue; }
    if (r === 'live' || r === 'exitprompt' || r === 'sidebar') { claimTries = 0; i--; continue; }
    claimTries = 0;
    if (r === 'ad-popup') {
      popupTries++;
      if (popupTries > 4) { log('  ⚠ 诱导弹窗关了 4 次还在，点屏幕中央'); popupTries = 0; tap(P(540, 1150), '点中央'); await sleep(1500); }
      i--;
      continue;
    }
    adRounds = 0; popupTries = 0;

    const sig = r;
    if (sig === lastSig) sameSig++; else { sameSig = 0; lastSig = sig; }
    if (r === 'close' || r === 'x') idle++; else idle = 0;
    if (idle >= 4) { log('  连续 4 次只关弹窗，收工'); break; }
    if (sameSig >= 6) { log(`  ⚠ 「${r}」重复 6 次没进展，收工`); break; }
  }
  return false;
}

// 刷视频
async function watchFeed(n) {
  let done = 0, stuck = 0, tries = 0;
  const maxTry = n * 3;
  while (done < n && tries < maxTry) {
    tries++;
    swipeUp();
    log(`  观看 ${done + 1}/${n}`);
    await sleep(6000);
    const a = await grabPng();
    await sleep(1600);
    const b = await grabPng();
    const d = diffRatio(a, b);
    if (d < 0.04) {
      stuck++;
      log(`  ⚠ 画面静止(${d.toFixed(3)})，OCR 看看卡在哪`);
      savePng(b, `stuck-${done + 1}`);
      const s = await see('卡住');
      log(`  卡住页：${s.text.slice(0, 90).replace(/\|/g, ' ')}`);
      // 卡住时多半是个待领弹窗或广告页
      const ad = s.lines.length ? await handleAdPage(s) : null;
      if (ad) { tries--; continue; }
      const r = await smartStep('卡住处理');
      log(`  卡住处理 → ${r}`);
      // 只有「退不动」才手动回首页；点掉了弹窗/关掉了横幅就别打断，让它继续
      if (r === 'back' || r === 'blank') {
        tap(XY.tabHome(), '首页');
        await sleep(1800);
      }
      if (stuck >= 5) { log('  连续 5 次卡住，本轮收工'); return; }
      if (r === 'exitprompt' || r === 'sidebar' || r === 'danger-close' || r === 'danger-home') { stuck = 0; continue; }
      continue;    }
    await sleep(2200 + Math.floor(Math.random() * 2500));
    done++;
  }
}

// 全屏页脱困：先点左上角返回箭头（直播间/落地页都是这个退法），再 BACK，最后 HOME 拉前台。
// 一律不用 force-stop —— 杀进程会把还没上报的广告奖励一起带走。
async function escapeFullScreen(n) {
  // 注意：绝不连按 BACK。快手在首页按 BACK 会弹「再按一次返回键退出」，
  // 再按一次 App 直接退到桌面，之前所有未上报的奖励全丢。
  // 正确做法是：先点屏幕中央把提示/遮罩点掉，再用「首页」tab 或重拉 Activity。
  tap(P(540, 1200), '点屏幕中央取消');
  await sleep(700);
  if (n % 2 === 1) {
    tap(P(50, 150), '左上角返回');
    await sleep(900);
  }
  tap(XY.tabHome(), '首页');
  await sleep(1400);
  if (n >= 3) {
    home('回桌面');
    await sleep(700);
    adb('shell', 'am', 'start', '-n', `${PKG}/com.yxcorp.gifshow.HomeActivity`);
    await sleep(3200);
  }
}

// ── 主流程 ──────────────────────────────────────────────
async function runOnce(passNo) {
  for (let r = 1; r <= ROUNDS; r++) {
    const rt = Date.now();
    log(`────${passNo ? ` 第${passNo}遍` : ''} 第 ${r}/${ROUNDS} 轮 ────`);
    resetClickTries();
    tap(XY.tabEarn(), '去赚钱');
    await sleep(3000);
    // 任务中心默认可能停在游戏卡片区，先滚回顶部才能看到「一键领取 / 打卡」
    swipeDown(); await sleep(600); swipeDown(); await sleep(900);
    savePng(await grabPng(), `r${r}-earn`);

    const ok = await workEarn(BOX ? 26 : 18);
    savePng(await grabPng(), `r${r}-after`);

    if (!ok) {
      log('  没自然回首页，手动回');
      tap(XY.tabHome(), '首页');
      await sleep(2200);
    }
    await watchFeed(SWIPES);
    savePng(await grabPng(), `r${r}-feed`);
    log(`  本轮耗时 ${((Date.now() - rt) / 1000).toFixed(0)}s`);
  }
}

(async () => {
  const t0 = Date.now();
  log('=== 快手极速版 自动刷金币 v5 ===');
  if (!DRY) acquireLock();

  const devs = listDevices();
  log('adb devices: ' + (devs.length ? devs.map(d => `${d.serial}(${d.state})`).join(', ') : '无'));
  if (!DRY) initDevice();

  vision = new Vision(__dirname, SERIAL);
  try { await vision.start(); log('  OCR 服务就绪'); }
  catch (e) { log('  OCR 服务启动失败：' + e.message); process.exit(1); }

  log(`rounds=${ROUNDS} swipes=${SWIPES} box=${BOX} loop=${LOOP} gap=${GAP}min`);
  await ensureForeground();

  let pass = 0;
  do {
    pass++;
    await runOnce(LOOP ? pass : 0);
    if (!LOOP) break;
    log(`── 歇 ${GAP} 分钟 ──`);
    await sleep(GAP * 60 * 1000);
    await ensureForeground();
  } while (true);

  const s = await see('收尾');
  log(`=== 结束（${((Date.now() - t0) / 1000).toFixed(0)}s）当前：${s.text.slice(0, 60).replace(/\|/g, ' ')} ===`);
  vision.stop();
  process.exit(0);
})().catch(e => {
  log('FATAL ' + (e.stack || e.message));
  try { vision && vision.stop(); } catch (x) {}
  process.exit(1);
});
