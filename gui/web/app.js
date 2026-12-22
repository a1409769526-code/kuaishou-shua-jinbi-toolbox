// gui/web/app.js —— 面板前端（多设备版）
'use strict';
const $ = s => document.querySelector(s);
const el = (tag, cls, html) => { const e = document.createElement(tag); if (cls) e.className = cls; if (html != null) e.innerHTML = html; return e; };

const FEAT = {
  tasks: '做金币任务',
  chest: '开宝箱',
  ads: '看广告打卡',
  feed: '刷视频',
};

let STATE = { devices: [], apps: [] };
let perDev = loadPrefs();          // serial -> {appKey, feats:{tasks:1,...}}
let lastSeq = 0;
let pollTimer = null;

function loadPrefs() {
  try { return JSON.parse(localStorage.getItem('qlks.perdev') || '{}') || {}; } catch (e) { return {}; }
}
function savePrefs() { try { localStorage.setItem('qlks.perdev', JSON.stringify(perDev)); } catch (e) {} }

function params() {
  const num = (id, d) => { const v = parseFloat($(id).value); return isFinite(v) ? v : d; };
  return {
    swipes: Math.max(0, Math.round(num('#p-swipes', 10))),
    watch: [num('#p-watch', 12) - 4 > 3 ? num('#p-watch', 12) - 4 : 3, num('#p-watch', 12)],
    ads: Math.max(0, Math.round(num('#p-ads', 3))),
    watchAd: num('#p-adwatch', 45),
    gap: num('#p-gap', 30),
    loop: $('#p-loop').checked,
  };
}

function defPref(d) {
  if (!perDev[d.serial]) perDev[d.serial] = { appKey: 'kuaishou', feats: { tasks: 1, chest: 1, ads: 0, feed: 1 } };
  const p = perDev[d.serial];
  if (!p.feats) p.feats = { tasks: 1, chest: 1, ads: 0, feed: 1 };
  return p;
}

// ── 渲染 ────────────────────────────────────────────────
function renderDevices(list) {
  const box = $('#devices');
  box.innerHTML = '';
  if (!list.length) {
    box.appendChild(el('p', 'tip', '没检测到手机。用数据线插上，手机上「开发者选项 → USB 调试」打开，然后点上面的「重新检测设备」。'));
    return;
  }
  for (const d of list) {
    const p = defPref(d);
    const app = (STATE.apps || []).find(a => a.key === p.appKey) || (STATE.apps || [])[0] || { key: 'kuaishou', name: '快手极速版', features: ['tasks', 'chest', 'ads', 'feed'] };
    const job = d.job || {};
    const running = !!job.running;
    const card = el('div', 'dev' + (running ? ' run' : ''));

    // 头
    const h = el('div', 'dev-h');
    h.appendChild(el('span', 'dev-name', d.model || d.serial));
    h.appendChild(el('span', 'dev-sn', d.serial));
    h.appendChild(el('span', 'tag ' + (d.wireless ? 'wifi' : 'usb'), d.wireless ? '无线' : 'USB'));
    if (d.state === 'unauthorized') h.appendChild(el('span', 'tag', '未授权（手机上点允许）'));
    if (running) h.appendChild(el('span', 'tag running', '运行中 · ' + (job.appName || '')));

    const acts = el('div', 'dev-actions');
    const bStart = el('button', 'btn primary small', '开始运行');
    const bStop = el('button', 'btn danger small', '停止');
    const bHelp = el('button', 'btn small', '急救');
    bStart.disabled = running || d.state !== 'device';
    bStop.disabled = !running;
    bStart.onclick = () => startDev(d, p);
    bStop.onclick = () => stopDev(d);
    bHelp.onclick = () => rescueDev(d, p);
    acts.append(bStart, bStop, bHelp);
    h.appendChild(acts);
    card.appendChild(h);

    // App 选择
    const rowApp = el('div', 'row');
    rowApp.appendChild(el('label', 'lb', '刷哪个 App'));
    const sel = document.createElement('select');
    for (const a of (STATE.apps || [])) {
      const o = document.createElement('option');
      o.value = a.key; o.textContent = a.name + '　' + (a.sub || '');
      if (a.key === app.key) o.selected = true;
      sel.appendChild(o);
    }
    sel.onchange = () => { p.appKey = sel.value; savePrefs(); renderDevices(STATE.devices); refreshInstalled(d.serial); };
    rowApp.appendChild(sel);
    card.appendChild(rowApp);

    // 功能
    const rowF = el('div', 'row');
    rowF.appendChild(el('label', 'lb', '要做什么'));
    const chips = el('div', 'chips');
    for (const f of Object.keys(FEAT)) {
      const supported = (app.features || []).includes(f);
      const on = !!p.feats[f] && supported;
      const c = el('label', 'chip' + (on ? ' on' : '') + (supported ? '' : ' off'));
      const cb = document.createElement('input');
      cb.type = 'checkbox'; cb.checked = on; cb.disabled = !supported;
      cb.onchange = () => { p.feats[f] = cb.checked ? 1 : 0; savePrefs(); renderDevices(STATE.devices); };
      c.appendChild(cb);
      c.appendChild(el('span', null, FEAT[f]));
      chips.appendChild(c);
    }
    rowF.appendChild(chips);
    card.appendChild(rowF);

    // 未安装提示
    if (p.installed && p.installed[app.key] === false) {
      card.appendChild(el('p', 'tip', '这台手机没装 ' + app.name + '，装了再选它。'));
    }
    box.appendChild(card);
  }
}

async function refreshInstalled(serial) {
  try {
    const r = await fetch('/api/packages?serial=' + encodeURIComponent(serial)).then(x => x.json());
    if (r.ok) { const p = defPref({ serial }); p.installed = r.installed; savePrefs(); renderDevices(STATE.devices); }
  } catch (e) {}
}

function renderSnaps(list) {
  const box = $('#snaps');
  box.innerHTML = '';
  if (!list || !list.length) { box.appendChild(el('p', 'tip', '还没有快照。点「现在存一份」会立刻存一份到 E 盘。')); return; }
  for (const s of list.slice(0, 8)) {
    const row = el('div', 'snap');
    row.appendChild(el('span', null, s.name));
    row.appendChild(el('span', 'm'));
    const b = el('button', 'btn small', '撤回这一份');
    b.onclick = async () => {
      if (!confirm('确定把项目撤回到这一份？\n' + s.name + '\n\n（撤回前会先把当前状态自动存一份，不会丢东西）')) return;
      const r = await fetch('/api/rollback', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ name: s.name }) }).then(x => x.json());
      alert(r.msg || (r.ok ? '已撤回' : '撤回失败'));
      refreshState();
    };
    row.appendChild(b);
    box.appendChild(row);
  }
}

// ── 日志 ────────────────────────────────────────────────
function appendLogs(lines) {
  const box = $('#log');
  const atBottom = box.scrollHeight - box.scrollTop - box.clientHeight < 60;
  for (const l of lines) {
    const sp = el('span', l.cls || null);
    sp.textContent = l.t + '\n';
    box.appendChild(sp);
  }
  while (box.childNodes.length > 1500) box.removeChild(box.firstChild);
  if (atBottom) box.scrollTop = box.scrollHeight;
}

async function pollLogs() {
  try {
    const r = await fetch('/api/logs?since=' + lastSeq).then(x => x.json());
    if (r.lines && r.lines.length) { appendLogs(r.lines); lastSeq = r.seq; }
  } catch (e) {}
}

// ── 状态 ────────────────────────────────────────────────
async function refreshState() {
  try {
    const r = await fetch('/api/state').then(x => x.json());
    STATE = r;
    document.querySelector('#hstate-t').textContent = r.devices.length
      ? `已连接 ${r.devices.length} 台手机${r.running ? ` · ${r.running} 台在跑` : ''}`
      : '没有检测到手机';
    renderDevices(r.devices);
    renderSnaps(r.snapshots);
    const last = r.backup && r.backup.name;
    if (last) $('#snap-tip').textContent = '最新快照：' + last + '　（位置 E:\\项目备份\\刷金币工具箱\\历史\\）';
  } catch (e) {}
}

// ── 动作 ────────────────────────────────────────────────
async function startDev(d, p) {
  const P = params();
  const feats = p.feats || {};
  const body = {
    device: d.serial, appKey: p.appKey,
    tasks: { tasks: !!feats.tasks, chest: !!feats.chest, ads: !!feats.ads, feed: !!feats.feed },
    swipes: feats.feed ? P.swipes : 0,
    watch: P.watch, ads: P.ads, watchAd: P.watchAd, gap: P.gap, loop: P.loop,
  };
  const r = await fetch('/api/run', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }).then(x => x.json());
  if (!r.ok) alert(r.msg || '启动失败');
  refreshState();
}
async function stopDev(d) {
  const r = await fetch('/api/stop', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ device: d.serial }) }).then(x => x.json());
  if (!r.ok) alert(r.msg || '停止失败');
  refreshState();
}
async function rescueDev(d, p) {
  const r = await fetch('/api/rescue', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ device: d.serial, appKey: p.appKey }) }).then(x => x.json());
  alert(r.ok ? ('已急救：' + (r.steps || []).join('\n')) : (r.msg || '急救失败'));
  refreshState();
}

$('#btn-scan').onclick = () => refreshState();
$('#btn-fixadb').onclick = async () => {
  const r = await fetch('/api/fix-adb', { method: 'POST' }).then(x => x.json());
  alert(r.msg || '已处理');
  refreshState();
};
$('#btn-wifi').onclick = async () => {
  const body = { ip: $('#w-ip').value.trim(), port: $('#w-port').value.trim(), code: $('#w-code').value.trim() };
  if (!body.ip) return alert('先填手机显示的 IP（手机 设置→开发者选项→无线调试 页面上有）');
  const r = await fetch('/api/wifi-connect', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }).then(x => x.json());
  alert((r.ok ? '✅ ' : '❌ ') + (r.msg || '') + (r.tried ? '\n\n' + r.tried.join('\n') : ''));
  refreshState();
};
$('#btn-clear').onclick = () => { $('#log').innerHTML = ''; };
$('#btn-stopall').onclick = async () => {
  const r = await fetch('/api/stop', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({}) }).then(x => x.json());
  alert(r.msg || '已停止');
  refreshState();
};
$('#btn-snap').onclick = async () => {
  const r = await fetch('/api/backup', { method: 'POST' }).then(x => x.json());
  alert(r.msg || '已保存');
  refreshState();
};
$('#btn-openfolder').onclick = () => fetch('/api/open-folder?which=backup');

// 无线那三个输入框记住上次填的
['#w-ip', '#w-port', '#w-code'].forEach(id => {
  const k = 'qlks' + id;
  const v = localStorage.getItem(k);
  if (v) $(id).value = v;
  $(id).addEventListener('input', () => localStorage.setItem(k, $(id).value));
});

// 启动
(function boot() {
  const logBox = $('#log');
  logBox.innerHTML = '';
  const ph = el('span', 'ph', [
    '这里会实时显示运行日志，每行前面带 [设备名]。',
    '',
    '第一步：右上角确认已经连上手机（USB 或无线）。',
    '第二步：在每台手机那张卡里选「刷哪个 App」+ 勾「要做什么」。',
    '第三步：点那台手机的「开始运行」。多台手机会各跑各的，互不影响。',
    '',
    '第一次用请先看「使用说明-面板版.md」。',
  ].join('\n'));
  logBox.appendChild(ph);
  refreshState();
  pollLogs();
  pollTimer = setInterval(() => { pollLogs(); }, 900);
  setInterval(refreshState, 3000);
})();