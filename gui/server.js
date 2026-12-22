// gui/server.js —— 「刷金币工具箱」本地控制面板后端（v8：多设备并行）
// 只做三件事：① 管设备（USB/无线）② 起停任务（每台手机一个子进程，互不影响）③ 把日志实时喂给网页
// 不用 AutoX、不用任何 APK：电脑这边跑 node，手机只在「开发者选项 → USB调试/无线调试」里开着就行。
'use strict';
const http = require('http');
const fs = require('fs');
const path = require('path');
const { spawn, spawnSync } = require('child_process');
const { raw, devices, ADB, hasPkg } = require('../core/adb');

const ROOT = path.resolve(__dirname, '..');
const WEB = path.join(__dirname, 'web');
const DATA = path.join(ROOT, 'data');
const PORT_FILE = path.join(DATA, 'gui-port.txt');
const NODE = process.execPath;

fs.mkdirSync(DATA, { recursive: true });

// ── 面板上能选的 App（key 对应 apps/index.js）────────────────
const APP_LIST = [
  { key: 'kuaishou', name: '快手极速版', sub: '签到 · 宝箱 · 看广告 · 刷视频', features: ['tasks', 'chest', 'ads', 'feed'] },
  { key: 'douyin', name: '抖音极速版', sub: '刷视频 · 开宝箱', features: ['chest', 'feed'] },
  { key: 'volcano', name: '抖音火山版', sub: '刷视频 · 领红包', features: ['chest', 'feed'] },
  { key: 'meituan', name: '美团（视频）', sub: '视频频道纯刷', features: ['feed'] },
  { key: 'hema', name: '河马剧场', sub: '福利中心 · 刷剧', features: ['tasks', 'feed'] },
];
const appsCfg = require('../apps');

// ── 日志环形缓冲（所有设备写进同一条流，行首带 [设备] 前缀）────────
const LOG_MAX = 4000;
let logSeq = 0;
let logBuf = [];
function pushLog(rawLine, tag) {
  const s = String(rawLine == null ? '' : rawLine).replace(/\r/g, '');
  for (const line of s.split('\n')) {
    if (!line.trim()) continue;
    const t = tag ? `[${tag}] ${line}` : line;
    logBuf.push({ i: ++logSeq, t, cls: clsOf(line) });
  }
  if (logBuf.length > LOG_MAX) logBuf = logBuf.slice(-LOG_MAX);
}
function clsOf(t) {
  if (/✗|FATAL|异常|错误|失败|Error|error:|不可用|没找到/.test(t)) return 'err';
  if (/⚠|警告|跳过|放弃|脱困/.test(t)) return 'warn';
  if (/✓|成功|连上|就绪|已连接/.test(t)) return 'ok';
  return '';
}

// ── 任务（每台设备一个子进程，可以同时跑多个）──────────────────
/** serial -> {id, proc, startedAt, appName, appKey, status, exit, spec} */
const jobs = new Map();
let jobSeq = 0;

function shortName(serial) {
  const d = devices().find(x => x.serial === serial);
  const m = d ? modelOf(serial) : '';
  return m || serial;
}
function jobRunning(serial) {
  const j = jobs.get(serial);
  return !!(j && j.proc && j.proc.exitCode === null && j.status === 'running');
}
function jobOf(serial) {
  const j = jobs.get(serial);
  if (!j) return { status: 'idle', running: false };
  return {
    id: j.id, status: j.status, appName: j.appName, appKey: j.appKey,
    device: serial, startedAt: j.startedAt, exit: j.exit, running: jobRunning(serial),
  };
}
function runningCount() { let n = 0; for (const s of jobs.keys()) if (jobRunning(s)) n++; return n; }

function startJob(spec) {
  const serial = spec.device;
  if (jobRunning(serial)) throw new Error(`这台手机（${shortName(serial)}）已经在跑了，先点它的「停止」`);
  const id = ++jobSeq;
  const tag = shortName(serial);
  const specFile = path.join(DATA, `job-${id}.json`);
  fs.writeFileSync(specFile, JSON.stringify(spec, null, 2), 'utf8');
  pushLog(`==== 开始：${spec.appName}（${tag}）====`, tag);

  const p = spawn(NODE, [path.join(__dirname, 'run-app.js'), specFile], {
    cwd: ROOT, env: Object.assign({}, process.env, { QLKS_DEVICE: serial }), windowsHide: true,
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  const rec = { id, proc: p, startedAt: Date.now(), appName: spec.appName, appKey: spec.appKey, status: 'running', exit: null, spec };
  jobs.set(serial, rec);
  try { fs.writeFileSync(procFile(id), JSON.stringify({ id, serial, pid: p.pid, at: Date.now() }), 'utf8'); } catch (e) {}

  p.stdout.setEncoding('utf8');
  p.stdout.on('data', d => pushLog(d, tag));
  p.stderr.setEncoding('utf8');
  p.stderr.on('data', d => pushLog(d, tag));
  p.on('error', e => { pushLog('启动失败：' + e.message, tag); rec.status = 'idle'; });
  p.on('exit', (code, sig) => {
    rec.exit = code;
    rec.status = 'idle';
    try { fs.unlinkSync(procFile(id)); } catch (e) {}
    pushLog(code === 0 ? '==== 任务正常结束 ====' : `==== 任务结束（退出码 ${code}${sig ? '，' + sig : ''}）====`, tag);
  });
  return id;
}

function procFile(id) { return path.join(DATA, `proc-${id}.json`); }

/** 强杀一个进程及其子进程（win32）。同步执行，失败不抛。 */
function killTree(pid) {
  if (!pid) return;
  try { spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], { windowsHide: true, timeout: 8000 }); } catch (e) {}
}

/** 把所有 run-app.js 的 node 进程都干掉（清历史残留 / 全部停止时用） */
function killAllRuns() {
  const script = "Get-CimInstance Win32_Process -Filter \"Name='node.exe'\" | " +
    "Where-Object { $_.CommandLine -like '*run-app.js*' } | ForEach-Object { $_.ProcessId }";
  let out = '';
  try {
    const r = spawnSync('powershell', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-Command', script],
      { windowsHide: true, timeout: 15000, encoding: 'utf8' });
    out = (r && r.stdout) || '';
  } catch (e) { return 0; }
  const pids = out.split(/\s+/).map(s => parseInt(s, 10)).filter(n => n > 0);
  for (const pid of pids) killTree(pid);
  // 清掉 pid 记录
  try {
    for (const f of fs.readdirSync(DATA)) if (/^proc-\d+\.json$/.test(f)) { try { fs.unlinkSync(path.join(DATA, f)); } catch (e) {} }
  } catch (e) {}
  return pids.length;
}

/** 按 pid 记录文件杀掉某台设备残留的任务（面板重启后 map 是空的，就靠这个） */
function killByRecords(serial) {
  let n = 0;
  let files = [];
  try { files = fs.readdirSync(DATA).filter(f => /^proc-\d+\.json$/.test(f)); } catch (e) { return 0; }
  for (const f of files) {
    const fp = path.join(DATA, f);
    let rec = null;
    try { rec = JSON.parse(fs.readFileSync(fp, 'utf8')); } catch (e) { try { fs.unlinkSync(fp); } catch (e2) {} continue; }
    if (serial && rec.serial !== serial) continue;
    killTree(rec.pid);
    try { fs.unlinkSync(fp); } catch (e) {}
    n++;
  }
  return n;
}

function stopJob(serial) {
  if (serial) {
    const j = jobs.get(serial);
    const p = j && j.proc;
    let did = 0;
    if (p && p.exitCode === null) { pushLog('收到停止指令，正在结束任务…', shortName(serial)); killTree(p.pid); did++; }
    // 不管 map 里有没有，都按 pid 记录再清一遍（面板重启过 / 同一台手机插了 USB+无线两张卡）
    did += killByRecords(serial);
    if (j) { j.status = 'idle'; j.proc = null; }
    if (!did) {
      // 兜底：实在没有记录，就把所有 run-app 都停掉，保证「点了就停」
      const n = killAllRuns();
      if (n) { pushLog('没有这台设备的记录，已把在跑的任务全部结束（' + n + ' 个）', shortName(serial)); return '已停止（清了 ' + n + ' 个残留任务）'; }
      return '这台手机没有在跑的任务';
    }
    pushLog('已停止', shortName(serial));
    return '已停止';
  }
  // 没指定设备 = 全部停
  let n = 0;
  for (const s of Array.from(jobs.keys())) { if (jobRunning(s)) { stopJob(s); n++; } }
  n += killAllRuns();
  for (const s of jobs.keys()) { const j = jobs.get(s); if (j) { j.status = 'idle'; j.proc = null; } }
  return n ? `已停止（${n} 个任务）` : '没有在跑的任务';
}
// ── 设备 ───────────────────────────────────────────────
const modelCache = new Map();
function modelOf(serial) {
  if (modelCache.has(serial)) return modelCache.get(serial);
  const r = raw(['-s', serial, 'shell', 'getprop', 'ro.product.model'], { timeout: 8000 });
  const m = (r.out || '').trim().split('\n')[0] || '';
  modelCache.set(serial, m);
  return m;
}
function wifiIpOf(serial) {
  const r = raw(['-s', serial, 'shell', 'ip', '-4', 'addr', 'show', 'wlan0'], { timeout: 8000 });
  const m = /inet\s+(\d+\.\d+\.\d+\.\d+)/.exec(r.out || '');
  return m ? m[1] : '';
}

function deviceList() {
  const list = devices().filter(d => d.state === 'device' || d.state === 'unauthorized');
  return list.map(d => ({
    serial: d.serial, state: d.state, wireless: d.wireless,
    model: d.state === 'device' ? modelOf(d.serial) : '',
    job: jobOf(d.serial),
  }));
}

function installedMap(serial) {
  const out = {};
  if (!serial) return out;
  for (const a of APP_LIST) {
    const cfg = appsCfg[a.key];
    if (!cfg) { out[a.key] = false; continue; }
    try { out[a.key] = hasPkg(serial, cfg.pkg); } catch (e) { out[a.key] = false; }
  }
  return out;
}

function fixAdb() {
  raw(['kill-server'], { timeout: 15000 });
  const s = raw(['start-server'], { timeout: 20000 });
  modelCache.clear();
  return s.ok ? '已重启 ADB 服务' : ('重启 ADB 失败：' + (s.err || '').trim());
}

// 一键开无线：用 USB 那台把 adbd 切到 5555，读出 WiFi IP，再连过去
async function enableWireless(serial) {
  if (!serial) throw new Error('先选一台用 USB 连着、状态正常的手机');
  const steps = [];
  const ip = wifiIpOf(serial);
  if (!ip) {
    steps.push('这台手机的 WiFi 没连上（读不到 wlan0 的 IP），请先在手机上打开 WiFi 连到和电脑同一个网络');
    return { ok: false, steps };
  }
  steps.push(`手机 WiFi 地址：${ip}`);
  const t = raw(['-s', serial, 'tcpip', '5555'], { timeout: 20000 });
  steps.push('开启无线端口 5555：' + ((t.out || t.err || '').trim() || (t.ok ? 'ok' : '失败')));
  // adbd 重启后 USB 会短暂掉线，等一下再连无线
  await new Promise(r => setTimeout(r, 4000));
  const ep = `${ip}:5555`;
  raw(['disconnect', ep]);
  const c = raw(['connect', ep], { timeout: 25000 });
  steps.push('连接 ' + ep + '：' + ((c.out || c.err || '').trim()));
  await new Promise(r => setTimeout(r, 1500));
  const alive = raw(['-s', ep, 'shell', 'echo', 'ok'], { timeout: 15000 });
  if (alive.ok && /ok/.test(alive.out || '')) {
    require('../core/adb').saveWifiCfg({ ip, port: 5555, lastWifi: Date.now() });
    return { ok: true, serial: ep, steps };
  }
  steps.push('连不上。常见原因：手机 WiFi 和电脑不在同一网段 / 路由器开了「AP 隔离」/ 手机锁屏后断网 / 系统限制 adb 无线（部分手机每重启都要重开一次）');
  return { ok: false, steps };
}

// 急救：把手机拉回该 App 首页 + 保持亮屏（不动数据、不杀进程）
function rescue(serial, appKey) {
  if (!serial) throw new Error('先选一台手机');
  const cfg = appsCfg[appKey] || appsCfg.kuaishou;
  const steps = [];
  const run = (args, note) => { const r = raw(['-s', serial, ...args], { timeout: 20000 }); steps.push(`${note}：${r.ok ? 'ok' : (r.err || '').trim().slice(0, 60)}`); };
  run(['shell', 'svc', 'power', 'stayon', 'true'], '保持亮屏');
  run(['shell', 'input', 'keyevent', 'KEYCODE_WAKEUP'], '点亮屏幕');
  run(['shell', 'input', 'keyevent', 'KEYCODE_BACK'], '返回一次');
  run(['shell', 'am', 'start', '-n', `${cfg.pkg}/${cfg.act}`, '-f', '0x10008000'], '拉回首页');
  return steps;
}

// ── HTTP ──────────────────────────────────────────────
function json(res, code, obj) {
  const b = Buffer.from(JSON.stringify(obj), 'utf8');
  res.writeHead(code, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store', 'Content-Length': b.length });
  res.end(b);
}
function body(req) {
  return new Promise((resolve) => {
    let b = '';
    req.on('data', c => { b += c; if (b.length > 1e6) req.destroy(); });
    req.on('end', () => { try { resolve(b ? JSON.parse(b) : {}); } catch (e) { resolve({}); } });
  });
}

const MIME = { '.html': 'text/html; charset=utf-8', '.css': 'text/css; charset=utf-8', '.js': 'application/javascript; charset=utf-8', '.png': 'image/png', '.svg': 'image/svg+xml', '.ico': 'image/x-icon' };

function serveStatic(req, res, urlPath) {
  let rel = decodeURIComponent(urlPath.split('?')[0]);
  if (rel === '/' || rel === '') rel = '/index.html';
  const file = path.join(WEB, rel.replace(/^\/+/, ''));
  if (!file.startsWith(WEB)) { res.writeHead(403); return res.end('no'); }
  fs.readFile(file, (err, buf) => {
    if (err) { res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' }); return res.end('找不到文件'); }
    res.writeHead(200, { 'Content-Type': MIME[path.extname(file).toLowerCase()] || 'application/octet-stream', 'Cache-Control': 'no-store' });
    res.end(buf);
  });
}

function progressOf() {
  for (let i = logBuf.length - 1; i >= 0 && i > logBuf.length - 120; i--) {
    const t = logBuf[i].t;
    let m = /观看\s*(\d+)\s*\/\s*(\d+)/.exec(t);
    if (m) return { label: '刷视频', cur: +m[1], total: +m[2] };
    m = /第\s*(\d+)\s*\/\s*(\d+)\s*个广告/.exec(t);
    if (m) return { label: '看广告', cur: +m[1], total: +m[2] };
    m = /进度\s*(\d+)\s*\/\s*(\d+)/.exec(t);
    if (m) return { label: '打卡进度', cur: +m[1], total: +m[2] };
  }
  return null;
}

const server = http.createServer(async (req, res) => {
  const u = new URL(req.url, 'http://127.0.0.1');
  const p = u.pathname;
  try {
    if (p === '/api/state') {
      return json(res, 200, {
        ok: true, apps: APP_LIST,
        devices: deviceList(),
        running: runningCount(),
        logSeq, progress: progressOf(),
        backup: readBackupInfo(),
        snapshots: listSnapshots(),
      });
    }
    if (p === '/api/logs') {
      const since = parseInt(u.searchParams.get('since') || '0', 10) || 0;
      const lines = logBuf.filter(l => l.i > since);
      return json(res, 200, { ok: true, seq: logSeq, lines });
    }
    if (p === '/api/devices') {
      return json(res, 200, { ok: true, devices: deviceList() });
    }
    if (p === '/api/packages') {
      const serial = u.searchParams.get('serial') || '';
      return json(res, 200, { ok: true, installed: installedMap(serial) });
    }
    if (p === '/api/fix-adb' && req.method === 'POST') {
      const msg = fixAdb();
      pushLog('[面板] ' + msg);
      return json(res, 200, { ok: true, msg, devices: deviceList() });
    }
    if (p === '/api/wireless-enable' && req.method === 'POST') {
      const b = await body(req);
      const r = await enableWireless(b.device);
      pushLog('[面板] 开无线：' + r.steps.join(' / '));
      return json(res, 200, Object.assign({ devices: deviceList() }, r));
    }
    if (p === '/api/wifi-connect' && req.method === 'POST') {
      const b = await body(req);
      const ip = (b.ip || '').trim();
      if (!ip) return json(res, 400, { ok: false, msg: '先填手机显示的 IP' });
      const ports = [b.port, 5555, 40099].map(x => parseInt(x, 10)).filter(Boolean);
      const tried = [];
      if (b.code) {
        const md = require('../core/adb').mdnsServices();
        const target = md.pair[0];
        if (target) {
          const r = raw(['pair', target.ep, String(b.code)], { timeout: 30000 });
          tried.push(`配对 ${target.ep}：${(r.out || r.err).trim()}`);
          await new Promise(r2 => setTimeout(r2, 1200));
        } else {
          tried.push('没发现等待配对的端口（配对码可以留空再试）');
        }
      }
      for (const port of [...new Set(ports)]) {
        const ep = `${ip}:${port}`;
        raw(['disconnect', ep]);
        const r = raw(['connect', ep], { timeout: 20000 });
        const alive = raw(['-s', ep, 'shell', 'echo', 'ok'], { timeout: 12000 });
        tried.push(`${ep} → ${(r.out || r.err).trim()}`);
        if (alive.ok && /ok/.test(alive.out)) {
          require('../core/adb').saveWifiCfg({ ip, port, lastWifi: Date.now() });
          pushLog('[面板] 无线已连接 ' + ep);
          return json(res, 200, { ok: true, serial: ep, msg: '无线连上了：' + ep, tried });
        }
      }
      return json(res, 200, { ok: false, msg: '没连上，按提示检查：手机 WiFi 与电脑同网段 / 手机没开过无线端口（上一次用 USB 点「一键开启无线」）', tried });
    }
    if (p === '/api/run' && req.method === 'POST') {
      const b = await body(req);
      const serial = (b.device || '').trim();
      if (!serial) return json(res, 400, { ok: false, msg: '先选一台手机' });
      const app = APP_LIST.find(a => a.key === b.appKey);
      if (!app) return json(res, 400, { ok: false, msg: '请先选一个 App' });
      if (!deviceList().some(d => d.serial === serial && d.state === 'device')) {
        return json(res, 400, { ok: false, msg: `手机 ${serial} 不在线了，点「重新检测设备」` });
      }
      const t = b.tasks || {};
      const spec = {
        appKey: b.appKey, appName: app.name, device: serial,
        tasks: !!t.tasks, chest: !!t.chest, adGrind: !!t.ads, swipes: parseInt(b.swipes, 10) || 0,
        gap: parseFloat(b.gap) || 30, loop: !!b.loop,
        ads: parseInt(b.ads, 10) || 0, watchAd: parseFloat(b.watchAd) || 0,
        watch: b.watch ? [parseFloat(b.watch[0]) || 6, parseFloat(b.watch[1]) || 12] : null,
      };
      if (!spec.tasks && !spec.chest && !spec.adGrind && !spec.swipes) {
        return json(res, 400, { ok: false, msg: '至少勾一项要做的事（任务/宝箱/看广告/刷视频）' });
      }
      if (spec.adGrind && b.appKey !== 'kuaishou') spec.adGrind = false;
      const id = startJob(spec);
      return json(res, 200, { ok: true, id, msg: '已开始运行' });
    }
    if (p === '/api/stop' && req.method === 'POST') {
      const b = await body(req);
      return json(res, 200, { ok: true, msg: stopJob((b.device || '').trim()) });
    }
    if (p === '/api/rescue' && req.method === 'POST') {
      const b = await body(req);
      const steps = rescue(b.device, b.appKey);
      pushLog('[急救] ' + steps.join(' / '));
      return json(res, 200, { ok: true, msg: '已执行急救', steps });
    }
    if (p === '/api/backup' && req.method === 'POST') {
      const r = await snapshot('手动备份');
      return json(res, 200, r);
    }
    if (p === '/api/snapshots') {
      return json(res, 200, { ok: true, list: listSnapshots() });
    }
    if (p === '/api/rollback' && req.method === 'POST') {
      const b = await body(req);
      const r = rollbackSnapshot(b.name);
      return json(res, 200, r);
    }
    if (p === '/api/open-folder') {
      const which = u.searchParams.get('which');
      const dir = which === 'backup' ? path.dirname(SNAP_ROOT) : ROOT;
      spawn('explorer', [dir], { windowsHide: true, detached: true });
      return json(res, 200, { ok: true });
    }
    if (p === '/api/quit' && req.method === 'POST') {
      json(res, 200, { ok: true, msg: '面板已关闭' });
      setTimeout(() => process.exit(0), 300);
      return;
    }
    return serveStatic(req, res, p);
  } catch (e) {
    pushLog('[面板错误] ' + ((e && e.message) || e));
    return json(res, 500, { ok: false, msg: (e && e.message) || String(e) });
  }
});

// ── 版本化备份：每次改动存一份快照，可回滚 ──────────────────
// 快照根目录：E:\项目备份\刷金币工具箱\历史\<时间>_<说明>
// 另有 当前\ 是「最新一份」的镜像，方便直接打包发人。
const SNAP_ROOT = 'E:\\项目备份\\刷金币工具箱\\历史';
const CUR_DIR = 'E:\\项目备份\\刷金币工具箱\\当前';
const BACKUP_INFO = path.join(ROOT, 'data', 'backup-info.json');
const SNAP_KEEP = 30;                 // 最多留 30 份，超了删最老的

function readBackupInfo() {
  try {
    const j = JSON.parse(fs.readFileSync(BACKUP_INFO, 'utf8'));
    // 快照目录被手动删过就别再显示它，否则界面上会挂着一条早就不存在的「最近备份」
    if (j && j.dir && !fs.existsSync(j.dir)) return null;
    return j;
  } catch (e) { return null; }
}
function listSnapshots() {
  try {
    return fs.readdirSync(SNAP_ROOT, { withFileTypes: true })
      .filter(d => d.isDirectory())
      .map(d => ({ name: d.name, time: fs.statSync(path.join(SNAP_ROOT, d.name)).mtimeMs }))
      .sort((a, b) => b.time - a.time)
      .slice(0, 40);
  } catch (e) { return []; }
}

const ROBOC_EX = [
  '/XD', 'node_modules', 'dist', 'apk', 'logs', 'shots', 'vframe', 'v2frame', 'v3frame', 'vid',
  '.git', '.mitm', '.mitm-venv', 'chromeprofile', '__pycache__', '_archive',
  // android-sdk 是安卓构建链（aapt2/d8/apksigner/android.jar，220MB），随时可重下，不进快照
  'android-sdk',
  '/XF', '*.zip', '*.png', '*.jpg', '*.mp4', '*.pyc', '*.log', '*.jks', '*.apk',
  '/NFL', '/NDL', '/NJH', '/NJS', '/R:1', '/W:1',
];

function copyTree(dst) {
  return new Promise((resolve) => {
    fs.mkdirSync(dst, { recursive: true });
    const p = spawn('robocopy', [ROOT, dst, '/MIR', ...ROBOC_EX], { windowsHide: true });
    let out = '';
    p.stdout.on('data', d => { out += d; });
    p.stderr.on('data', d => { out += d; });
    p.on('error', e => resolve({ ok: false, code: -1, msg: e.message }));
    p.on('exit', (code) => resolve({ ok: code < 8, code }));
  });
}

function stamp() {
  const d = new Date();
  const p2 = n => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p2(d.getMonth() + 1)}-${p2(d.getDate())}_${p2(d.getHours())}${p2(d.getMinutes())}${p2(d.getSeconds())}`;
}

async function snapshot(note) {
  const name = `${stamp()}_${String(note || '改动').replace(/[\\/:*?"<>|\s]+/g, '_').slice(0, 40)}`;
  const dir = path.join(SNAP_ROOT, name);
  pushLog(`[备份] 正在存一份快照：${name}`);
  const r = await copyTree(dir);
  if (r.ok) {
    // 「当前」也更新成这一份（覆盖式：下次改动前再更新）
    try { fs.rmSync(CUR_DIR, { recursive: true, force: true }); } catch (e) {}
    await copyTree(CUR_DIR);
    // 只留最近 N 份
    const all = listSnapshots();
    for (const s of all.slice(SNAP_KEEP)) {
      try { fs.rmSync(path.join(SNAP_ROOT, s.name), { recursive: true, force: true }); } catch (e) {}
      pushLog(`[备份] 删掉过老的快照 ${s.name}`);
    }
    const info = { time: new Date().toISOString(), name, dir, ok: true };
    try { fs.writeFileSync(BACKUP_INFO, JSON.stringify(info, null, 2), 'utf8'); } catch (e) {}
    pushLog(`[备份] 快照完成：${dir}`);
    return { ok: true, msg: `已存一份快照（可随时撤回）：${name}`, info };
  }
  pushLog(`[备份] 失败（robocopy 退出码 ${r.code}）`);
  return { ok: false, msg: `备份失败，退出码 ${r.code}` };
}

function rollbackSnapshot(name) {
  if (!name) return { ok: false, msg: '没指定要撤回哪一份' };
  const src = path.join(SNAP_ROOT, String(name).replace(/[\\/]/g, ''));
  if (!fs.existsSync(src)) return { ok: false, msg: '找不到这份快照：' + name };
  pushLog('[备份] 正在撤回：' + name + '（先把当前状态另存一份，防止误操作）');
  // 先给当前状态存一份，别把用户刚做的东西弄丢
  const safety = path.join(SNAP_ROOT, `${stamp()}_撤回前自动保存`);
  return copyTree(safety).then(async () => {
    const r = await copyTreeFrom(src, ROOT);
    pushLog(r.ok ? `[备份] 已撤回 ${name}` : `[备份] 撤回失败（退出码 ${r.code}）`);
    return { ok: r.ok, msg: r.ok ? `已撤回到 ${name}` : `撤回失败，退出码 ${r.code}` };
  });
}

function copyTreeFrom(src, dst) {
  return new Promise((resolve) => {
    const p = spawn('robocopy', [src, dst, '/MIR', ...ROBOC_EX], { windowsHide: true });
    let out = '';
    p.stdout.on('data', d => { out += d; });
    p.stderr.on('data', d => { out += d; });
    p.on('error', e => resolve({ ok: false, code: -1, msg: e.message }));
    p.on('exit', (code) => resolve({ ok: code < 8, code }));
  });
}

// ── 启动 ───────────────────────────────────────────────
const BASE_PORT = parseInt(process.env.QLKS_PORT || '7799', 10);
const WANT_OPEN = process.argv.includes('--open');

function listen(port, maxTry) {
  server.once('error', (e) => {
    if (e.code === 'EADDRINUSE' && maxTry > 0) { listen(port + 1, maxTry - 1); }
    else { console.error('面板启动失败：' + e.message); process.exit(1); }
  });
  server.listen(port, '127.0.0.1', () => {
    const url = `http://127.0.0.1:${port}/`;
    try { fs.writeFileSync(PORT_FILE, String(port)); } catch (e) {}
    console.log('');
    console.log('  ================================================');
    console.log('   刷金币工具箱 已启动（多设备版）');
    console.log('   网址（浏览器里打开）: ' + url);
    console.log('   提示：关掉浏览器页面没事，任务还在跑；关掉这个黑窗口才会停。');
    console.log('  ================================================');
    console.log('');
    if (WANT_OPEN) spawn('cmd', ['/c', 'start', '', url], { windowsHide: true, detached: true });


  });
}
// 启动时清掉上一次没退干净的 run-app.js（否则「停止」按钮对它无效，看着就像停止没用）
setTimeout(() => { const n = killAllRuns(); if (n) pushLog('[清理] 结束了 ' + n + ' 个上次残留的任务进程'); }, 300);

listen(BASE_PORT, 20);