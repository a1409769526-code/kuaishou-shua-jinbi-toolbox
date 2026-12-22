// vision.js —— 屏幕「看」的能力：adb 截图 + Windows OCR（常驻服务）
'use strict';
const { spawn, execFileSync } = require('child_process');
const fs = require('fs');
const path = require('path');

const ADB = (() => {
  const local = path.join(__dirname, 'platform-tools', 'adb.exe');
  if (require('fs').existsSync(local)) return local;
  if (process.env.ADB_PATH && require('fs').existsSync(process.env.ADB_PATH)) return process.env.ADB_PATH;
  return 'C:\\Android\\platform-tools\\adb.exe';
})();
const PS = 'C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe';
const TMPDIR = path.join(process.env.TEMP || 'C:\\Windows\\Temp', 'ks-vision');
try { fs.mkdirSync(TMPDIR, { recursive: true }); } catch (e) {}

// ── 设备选择：不写死串号，谁插着 USB 就用谁 ──────────────
function listDevices() {
  let out = '';
  try { out = execFileSync(ADB, ['devices'], { encoding: 'utf8', timeout: 20000 }); } catch (e) { return []; }
  const list = [];
  for (const line of out.split(/\r?\n/).slice(1)) {
    const m = line.trim().split(/\s+/);
    if (m.length >= 2 && m[0]) list.push({ serial: m[0], state: m[1] });
  }
  return list;
}
function pickDevice() {
  if (process.env.ADB_SERIAL) return process.env.ADB_SERIAL;
  const devs = listDevices().filter(d => d.state === 'device');
  if (devs.length) return devs[0].serial;          // 有线优先，取第一台
  const any = listDevices().find(d => d.state === 'unauthorized');
  if (any) throw new Error('设备已连接但未授权：请在手机上点「允许 USB 调试」');
  throw new Error('没找到已连接的手机（adb devices 为空）');
}
const SERIAL = (() => { try { return pickDevice(); } catch (e) { return ''; } })();

class Vision {
  constructor(scriptsDir, serial) {
    this.proc = null;
    this.buf = '';
    this.ready = false;
    this.waiters = [];
    this.script = path.join(scriptsDir || __dirname, 'ocr-server.ps1');
    this._seq = 0;
    this.serial = serial || SERIAL;
  }

  start() {
    if (this.proc) return Promise.resolve();
    return new Promise((resolve, reject) => {
      const p = spawn(PS, ['-NoLogo', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', this.script], {
        stdio: ['pipe', 'pipe', 'pipe'],
      });
      this.proc = p;
      p.stdout.setEncoding('utf8');
      p.stdout.on('data', d => this._onData(d));
      p.stderr.setEncoding('utf8');
      p.stderr.on('data', () => {});
      p.on('exit', () => { this.proc = null; this.ready = false; });
      const t = setTimeout(() => { if (!this.ready) reject(new Error('OCR service start timeout')); }, 30000);
      this._onReady = () => { clearTimeout(t); resolve(); };
    });
  }

  _onData(d) {
    this.buf += d;
    let i;
    while ((i = this.buf.indexOf('\n')) >= 0) {
      const line = this.buf.slice(0, i).trim();
      this.buf = this.buf.slice(i + 1);
      if (!line) continue;
      let obj;
      try { obj = JSON.parse(line); } catch (e) { continue; }
      if (obj.ready) {
        this.ready = true;
        if (this._onReady) { this._onReady(); this._onReady = null; }
        continue;
      }
      const w = this.waiters.shift();
      if (w) w(obj);
    }
  }

  ocrFile(file) {
    return new Promise((resolve) => {
      if (!this.proc) { resolve({ ok: false, error: 'ocr not started', lines: [] }); return; }
      const timer = setTimeout(() => {
        const idx = this.waiters.indexOf(cb);
        if (idx >= 0) this.waiters.splice(idx, 1);
        resolve({ ok: false, error: 'ocr timeout', lines: [] });
      }, 20000);
      const cb = (obj) => { clearTimeout(timer); resolve(obj); };
      this.waiters.push(cb);
      try { this.proc.stdin.write(file + '\n'); } catch (e) { clearTimeout(timer); resolve({ ok: false, lines: [] }); }
    });
  }

  // 截当前屏幕并识别；每张换文件名（PowerShell 文件句柄释放有延迟，同名覆盖会 UNKNOWN error）
  // 文件名带进程号：多个脚本并行时（multi.js）各自的截图绝不互踩 ——
  // 旧版共享 v0~v7.png，两台设备同时跑会出现「A 的 OCR 认成 B 的屏幕」的串台。
  async see() {
    if (process.env.KS_DRY === '1') return { ok: true, lines: [], text: '', shot: '' };
    this._seq += 1;
    const file = path.join(TMPDIR, `p${process.pid}-v${this._seq % 8}.png`);
    let buf;
    try {
      buf = execFileSync(ADB, ['-s', this.serial, 'exec-out', 'screencap', '-p'], { maxBuffer: 32 * 1024 * 1024, timeout: 60000 });
    } catch (e) {
      return { ok: false, lines: [], text: '', shot: '', error: 'screencap failed' };
    }
    try { fs.writeFileSync(file, buf); } catch (e) { return { ok: false, lines: [], text: '', shot: '', error: 'write failed' }; }
    const r = await this.ocrFile(file);
    const lines = r.lines || [];
    return { ok: !!r.ok, lines, text: lines.map(l => l.t).join('|'), shot: file, error: r.error };
  }

  stop() {
    if (this.proc) { try { this.proc.stdin.write('QUIT\n'); } catch (e) {} try { this.proc.kill(); } catch (e) {} this.proc = null; }
  }
}

// 按关键词找一行（返回第一个命中的）
function find(lines, ...kws) {
  for (const l of lines || []) for (const k of kws) if (l.t.includes(k)) return l;
  return null;
}
function findAll(lines, ...kws) {
  const out = [];
  for (const l of lines || []) {
    for (const k of kws) if (l.t.includes(k)) { out.push(l); break; }
  }
  return out;
}
// 只由一个 × 组成的行 = 弹窗右上角的关闭按钮（不是领取条里的那个 ×）
function soloClose(lines) {
  for (const l of lines || []) {
    const t = l.t.replace(/\s/g, '');
    if (t === '×' || t === '✕' || t === 'x' || t === 'X' || t === 'Ⅹ') return l;
  }
  return null;
}

module.exports = { Vision, find, findAll, soloClose, listDevices, pickDevice, TMPDIR, ADB, SERIAL };
