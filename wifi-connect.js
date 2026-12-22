// wifi-connect.js —— 无线启动的核心：不插 USB 也能连上手机
//
// 为什么以前连不上（实测结论）：
//   Android 11+ 的「无线调试」端口是随机的（本机实测是 40099，不是 5555），
//   而 5555 只有在电脑执行过 `adb tcpip 5555` 之后才存在，手机一重启就没了。
//   所以光填 IP 永远连不上 —— 除非上一秒刚插着 USB 敲过 tcpip。
//
// 正确顺序：
//   1. 手机开着「开发者选项 → 无线调试」（小米还要求「USB 调试(安全设置)」打开）
//   2. 首次：手机点「使用配对码配对设备」，把 6 位码给电脑（--code 123456）
//   3. 之后：电脑直接 `adb mdns services` 就能看到 _adb-tls-connect._tcp 的随机端口，
//      自动连上。不用再插 USB，不用记端口。
//
// 用法:
//   node wifi-connect.js --list                    看现在有什么设备 / mDNS 发现了什么
//   node wifi-connect.js --ip 192.168.137.238      自动找端口并连接
//   node wifi-connect.js --ip 192.168.137.238 --code 123456   首次配对
//   node wifi-connect.js --ip 1.2.3.4 --port 40099 指定端口
'use strict';
const { ensureDevice, devices, mdnsServices, readWifiCfg, connectEp, isAlive, raw } = require('./core/adb');

function argOf(argv, name, def) {
  const i = argv.indexOf('--' + name);
  return i >= 0 && i + 1 < argv.length ? argv[i + 1] : def;
}

(async () => {
  const argv = process.argv.slice(2);

  if (argv.includes('--list') || argv.length === 0) {
    raw(['start-server']);
    console.log('── adb devices ──');
    for (const d of devices()) console.log(`  ${d.serial}  ${d.state}${d.wireless ? '  [无线]' : '  [USB]'}`);
    const md = mdnsServices();
    console.log('── mDNS ──');
    for (const it of md.connect) console.log(`  无线调试端口  ${it.ep}`);
    for (const it of md.pair) console.log(`  待配对        ${it.ep}  （手机上的 6 位码：--code XXXXXX）`);
    for (const it of md.plain) console.log(`  adb 端口      ${it.ep}`);
    const cfg = readWifiCfg();
    if (cfg.ip) console.log(`── 上次成功 ──\n  ${cfg.ip}:${cfg.port}`);
    if (!md.connect.length && !md.pair.length) {
      console.log('\n  mDNS 什么都没发现：手机没开「无线调试」，或者不在同一个 Wi-Fi。');
    }
    process.exit(0);
  }

  const ip = argOf(argv, 'ip', '');
  const port = parseInt(argOf(argv, 'port', '0'), 10) || undefined;
  const code = argOf(argv, 'code', '');
  const waitSec = parseInt(argOf(argv, 'wait', '0'), 10);

  const t0 = Date.now();
  let lastErr = null;
  while (true) {
    try {
      const dev = await ensureDevice({ ip: ip || undefined, port, code: code || undefined });
      console.log('SERIAL=' + dev.serial);
      console.log(`连上了：${dev.serial}（${dev.mode}）`);
      break;
    } catch (e) {
      lastErr = e;
      if (!waitSec || Date.now() - t0 > waitSec * 1000) break;
      console.log('暂时没连上，5 秒后重试…（' + String(e.message).split('\n')[0] + '）');
      await new Promise(r => setTimeout(r, 5000));
    }
  }
  if (lastErr && !isAlive(readWifiCfg().ip ? `${readWifiCfg().ip}:${readWifiCfg().port || 5555}` : '')) {
    if (lastErr) { console.error('\n' + lastErr.message); process.exit(1); }
  }
  process.exit(0);
})().catch(e => { console.error(e.message); process.exit(1); });
