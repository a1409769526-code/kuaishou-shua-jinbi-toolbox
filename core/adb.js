// core/adb.js —— 设备层：USB / 无线(mDNS + 配对) / 端口探测 三路自动连接
// 说明：adb 的无线端口在 Android 11+ 上是随机的，`adb connect IP:5555` 只有
//       在「adb tcpip 5555」过一次之后才存在，而且重启手机就失效 —— 这就是
//       「不插 USB 连不上」的根因。正确做法是先 `adb mdns services` 拿到
//       `_adb-tls-connect._tcp` 的真实端口，连不上再走 `_adb-tls-pairing._tcp` 配对。
'use strict';
const { execFileSync, spawnSync } = require('child_process');
const fs = require('fs');
const path = require('path');

const ROOT = path.resolve(__dirname, '..');
// adb 优先用包内自带的（发布给别人时整包复制就能跑），其次环境变量，最后本机安装路径
const ADB = (() => {
  const local = path.join(ROOT, 'platform-tools', 'adb.exe');
  if (fs.existsSync(local)) return local;
  if (process.env.ADB_PATH && fs.existsSync(process.env.ADB_PATH)) return process.env.ADB_PATH;
  return 'C:\\Android\\platform-tools\\adb.exe';
})();
const DATA = path.join(ROOT, 'data');
const WIFICFG = path.join(DATA, 'wifi.json');

const sleep = ms => new Promise(r => setTimeout(r, ms));

function raw(args, opt = {}) {
  try {
    const out = execFileSync(ADB, args, {
      encoding: 'utf8', timeout: opt.timeout || 30000,
      stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 64 * 1024 * 1024,
    });
    return { ok: true, out: String(out || ''), err: '' };
  } catch (e) {
    const err = String((e && e.stderr) || (e && e.message) || e);
    return { ok: false, out: String((e && e.stdout) || ''), err };
  }
}

function devices() {
  const r = raw(['devices']);
  const list = [];
  for (const line of r.out.split(/\r?\n/).slice(1)) {
    const t = line.trim();
    if (!t) continue;
    const m = t.split(/\s+/);
    if (m.length >= 2) list.push({ serial: m[0], state: m[1], wireless: m[0].includes(':') });
  }
  return list;
}

function readWifiCfg() { try { return JSON.parse(fs.readFileSync(WIFICFG, 'utf8')); } catch (e) { return {}; } }
function saveWifiCfg(o) { try { fs.mkdirSync(DATA, { recursive: true }); fs.writeFileSync(WIFICFG, JSON.stringify(o, null, 2)); } catch (e) {} }

// ── mDNS：拿到无线调试的真实端口 ─────────────────────────
function mdnsServices() {
  const r = raw(['mdns', 'services']);
  const out = { connect: [], pair: [], plain: [] };
  for (const line of r.out.split(/\r?\n/)) {
    const t = line.trim();
    if (!t || /^List of/i.test(t)) continue;
    // 形如: adb-XXXX\t_adb-tls-connect._tcp\t192.168.137.238:40099
    const m = /\t(_adb[^\t]*)\t([^\s:]+):(\d+)/.exec(line) || /^\S+\s+(_adb\S*)\s+(\S+):(\d+)/.exec(t);
    if (!m) continue;
    const item = { host: m[2], port: +m[3], ep: m[2] + ':' + m[3], name: t.split(/\s/)[0] };
    if (m[1].includes('pairing')) out.pair.push(item);
    else if (m[1].includes('tls-connect')) out.connect.push(item);
    else out.plain.push(item);
  }
  return out;
}

function isAlive(serial) {
  const r = raw(['-s', serial, 'shell', 'echo', 'ok'], { timeout: 15000 });
  return r.ok && /ok/.test(r.out);
}

function connectEp(ep) {
  raw(['disconnect', ep]);
  const r = raw(['connect', ep], { timeout: 20000 });
  return { ok: /connected to|already connected/i.test(r.out) && !/failed|cannot|refused|unable/i.test(r.out), msg: (r.out || r.err).trim() };
}

function phoneIp(serial) {
  const r = raw(['-s', serial, 'shell', 'ip', '-f', 'inet', 'addr', 'show', 'wlan0'], { timeout: 15000 });
  const m = /inet\s+(\d+\.\d+\.\d+\.\d+)/.exec(r.out || '');
  if (m) return m[1];
  const r2 = raw(['-s', serial, 'shell', 'ip', 'route'], { timeout: 15000 });
  const m2 = /src\s+(\d+\.\d+\.\d+\.\d+)/.exec(r2.out || '');
  return m2 ? m2[1] : '';
}

// 多台设备同时在线时选一台（交互模式弹菜单；非交互默认第一台并警告）
// —— 旧版悄悄用 all.find() 的第一台，导致「插两台 USB 只能刷一台、两个脚本挤同一台」。
async function pickDevice(list, log) {
  if (!process.stdin.isTTY) {
    log(`⚠ 检测到 ${list.length} 台设备，非交互模式默认用第一台：${list[0].serial}`);
    log('  想指定设备：加 --device <serial>，或设环境变量 QLKS_DEVICE');
    return list[0].serial;
  }
  const readline = require('readline');
  console.log('');
  console.log(`  检测到 ${list.length} 台设备，选哪台跑这个脚本：`);
  list.forEach((d, i) => console.log(`    ${i + 1}) ${d.serial}   ${d.wireless ? '（无线）' : '（USB）'}`));
  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  return await new Promise(res => {
    rl.question('  输入序号（直接回车 = 1）：', a => {
      rl.close();
      const n = parseInt(String(a).trim(), 10);
      res(list[(n >= 1 && n <= list.length) ? n - 1 : 0].serial);
    });
  });
}

/**
 * 找到一台可以用的设备。
 * @param {object} o { device, ip, port, code, verbose, allowPair, sniff }
 * @returns {Promise<{serial:string, mode:'usb'|'wifi', ip?:string, port?:number}>}
 */
async function ensureDevice(o = {}) {
  const log = o.verbose === false ? () => {} : (m) => console.log('[adb] ' + m);
  raw(['start-server']);

  // 1) 调用方点名了设备：直接验活
  if (o.device) {
    if (isAlive(o.device)) return { serial: o.device, mode: o.device.includes(':') ? 'wifi' : 'usb' };
    if (o.device.includes(':')) {
      const c = connectEp(o.device);
      log(`连接 ${o.device} → ${c.msg}`);
      if (isAlive(o.device)) return { serial: o.device, mode: 'wifi' };
    }
    throw new Error(`设备 ${o.device} 不可用`);
  }

  const cfg = readWifiCfg();
  let all = devices();
  let usb = all.find(d => d.state === 'device' && !d.wireless);
  const online = all.filter(d => d.state === 'device');
  // 用户点名走无线（无线启动.bat 里填了 IP / 给了配对码）：就算插着 USB 也走无线
  const wantWifi = !!o.ip || !!o.code || !!o.port;

  // 2) 有 USB 且用户没要求无线：先保证能跑；同时顺手 tcpip 5555（老安卓兼容）
  if (usb && !wantWifi) {
    // 多台同时在线（USB ≥2 台，或 USB+无线混着）：点名一台，别全挤到第一台
    if (online.length > 1 && !process.env.QLKS_DEVICE) {
      const pick = await pickDevice(online, log);
      if (pick.includes(':')) return { serial: pick, mode: 'wifi' };
      usb = online.find(d => d.serial === pick && !d.wireless) || usb;
    }
    if (process.env.QLKS_DEVICE) {
      const pick = online.find(d => d.serial === process.env.QLKS_DEVICE);
      if (pick) {
        if (pick.wireless) return { serial: pick.serial, mode: 'wifi' };
        usb = pick;
      }
    }
    log(`USB 已连接：${usb.serial}`);
    const ip = phoneIp(usb.serial);
    if (ip) {
      raw(['-s', usb.serial, 'tcpip', '5555']);
      await sleep(1500);
      raw(['-s', usb.serial, 'wait-for-device'], { timeout: 15000 });
      await sleep(2000);                      // adbd 重启后要给它一点时间，否则后面 pm list 会空
      const c = connectEp(`${ip}:5555`);
      log(`顺手打开无线：${ip}:5555 → ${c.msg}`);
      // 记下这台机器的信息，下次纯无线时先用它
      saveWifiCfg({ ...cfg, ip, port: 5555, usbSerial: usb.serial, lastUsb: Date.now() });
      if (isAlive(`${ip}:5555`)) {
        // 有线无线都通时优先有线（更稳）
        log(`有线+无线都可用，用有线 ${usb.serial}`);
        return { serial: usb.serial, mode: 'usb', ip };
      }
    }
    return { serial: usb.serial, mode: 'usb', ip: ip || cfg.ip };
  }

  // 3) 无线三连 —— 你给的 IP / 上次端点 / mDNS（Android 11+ 的随机端口就靠这条）
  const tries = [];
  if (o.ip) {
    const ports = [o.port, cfg.port, 5555, 40099].filter(Boolean);
    for (const p of [...new Set(ports)]) tries.push({ ep: `${o.ip}:${p}`, why: '你输入的 IP' });
  }
  if (cfg.ip && (!o.ip || cfg.ip !== o.ip)) tries.push({ ep: `${cfg.ip}:${cfg.port || 5555}`, why: '上次成功的端点' });

  const md = mdnsServices();
  for (const it of md.connect) tries.push({ ep: it.ep, why: 'mDNS 发现的无线调试端口' });
  for (const it of md.plain) tries.push({ ep: it.ep, why: 'mDNS 发现的 adb 端口' });

  for (const t of tries) {
    if (!t.ep || t.ep.endsWith(':')) continue;
    const c = connectEp(t.ep);
    if (c.ok && isAlive(t.ep)) {
      log(`无线连上：${t.ep}（${t.why}）`);
      const [ip, port] = t.ep.split(':');
      saveWifiCfg({ ...cfg, ip, port: +port, lastWifi: Date.now() });
      return { serial: t.ep, mode: 'wifi', ip, port: +port };
    }
    log(`试 ${t.ep}（${t.why}）失败：${c.msg || '无响应'}`);
  }

  // 4) 只有 pairing 服务 → 需要 6 位配对码（手机：开发者选项-无线调试-使用配对码配对设备）
  if (md.pair.length) {
    const p = md.pair[0];
    let code = o.code || process.env.ADB_PAIR_CODE || '';
    if (code) {
      const r = raw(['pair', p.ep, code], { timeout: 30000 });
      log(`配对 ${p.ep} → ${(r.out || r.err).trim()}`);
      if (/Successfully paired/i.test(r.out)) {
        await sleep(1200);
        const md2 = mdnsServices();
        for (const it of md2.connect) {
          if (connectEp(it.ep).ok && isAlive(it.ep)) {
            const [ip, port] = it.ep.split(':');
            saveWifiCfg({ ...cfg, ip, port: +port, lastWifi: Date.now() });
            log(`配对成功并连上：${it.ep}`);
            return { serial: it.ep, mode: 'wifi', ip, port: +port };
          }
        }
      }
    } else {
      log(`发现待配对端口 ${p.ep}（没有配对码，跳过）`);
    }
  }

  // 用户要求走无线但没连上，而 USB 恰好还插着 —— 说清楚，先用 USB 顶着跑
  if (usb) {
    log(`无线没连上，先退回 USB（${usb.serial}）继续跑`);
    return { serial: usb.serial, mode: 'usb', ip: phoneIp(usb.serial) || cfg.ip };
  }

  if (o.ip) {
    // 给出能立刻照做的排查路径：mDNS 看到的其它无线设备（IP 可能变了）+ 端口在手机哪里看
    const md2 = mdnsServices();
    const others = md2.connect.map(x => x.ep).filter(ep => !ep.startsWith(o.ip + ':'));
    const hint = others.length
      ? `\n  · mDNS 倒是发现了这些无线设备：${others.join('、')} —— 你的手机 IP 可能变了，试试改用它`
      : '';
    throw new Error(
      `连不上 ${o.ip}。\n` +
      `  · 手机必须在电脑同一个 Wi-Fi/热点下，且「开发者选项 → 无线调试」是开着的\n` +
      `  · 打开无线调试主页面，上面就有「IP 地址和端口」（如 192.168.137.6:40757，端口每次都变）：\n` +
      `       node wifi-connect.js --ip ${o.ip} --port 手机上显示的端口\n` +
      `  · 首次（从未配对过）要在手机点「使用配对码配对设备」，把 6 位码给电脑：\n` +
      `       node wifi-connect.js --ip ${o.ip} --code 123456\n` +
      `  · 配对过一次以后，本机就能靠 mDNS 自动找到端口，不用再插 USB${hint}`
    );
  }
  throw new Error('没找到可用设备：USB 没插，无线也没连上（跑 node wifi-connect.js --ip 手机IP）');
}

// 手机上装了这个包吗？
// 注意：`adb tcpip 5555` 会重启手机端的 adbd，之后一两秒里 `pm list` 可能直接
// 返回空（设备还没回到 device 状态）。旧版就是在这里误判"没装 App"，
// 所以现在：等设备回到 device 状态 + 最多重试 3 次，拿不到输出不算"没装"。
function hasPkg(serial, pkg) {
  const re = new RegExp('package:' + pkg.replace(/\./g, '\\.') + '\\b');
  for (let i = 0; i < 3; i++) {
    const ok = devices().some(d => d.serial === serial && d.state === 'device');
    if (!ok) { sleepSync(1200); continue; }
    const r = raw(['-s', serial, 'shell', 'pm', 'list', 'packages', pkg], { timeout: 20000 });
    if (r.ok && re.test(r.out)) return true;
    if (r.ok && r.out.trim() === '') { sleepSync(1500); continue; }   // adbd 刚重启，再等
    if (!r.ok) { sleepSync(1200); continue; }
    return false;                                                     // 有输出但没这个包 = 真没装
  }
  return false;
}

function sleepSync(ms) {
  try { Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, ms); }
  catch (e) { const t = Date.now(); while (Date.now() - t < ms); }
}

module.exports = { ADB, ROOT, raw, devices, mdnsServices, connectEp, isAlive, phoneIp, pickDevice, ensureDevice, hasPkg, sleep, readWifiCfg, saveWifiCfg };
