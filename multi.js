#!/usr/bin/env node
// multi.js —— 多台设备并行刷：每台手机跑自己的脚本，互不干扰
//
// 用法：
//   交互式（双击 多台设备.bat 就是这个）：
//     node multi.js
//     → 列出所有在线设备（USB + 无线 + mDNS 能发现的），
//       然后让你一条条配：「脚本 + 设备」，配完一起并行跑。
//
//   命令行一行配好（不问话）：
//     node multi.js ks-ad.js=b49e8e20 douyin-auto.js=192.168.137.6:40757
//     （等号左边是脚本文件名，右边是 adb serial；无线写 IP:端口）
//
//   每个子进程日志 → logs\multi-<脚本>-<serial>-<时间>.log，控制台也同步打印（带前缀）。
//   Ctrl+C 一次全部停掉。
//
// 为什么要这个：旧脚本在「多台设备在线」时都悄悄抢第一台 —— 现在每个子进程
// 都拿 --device 点名自己的设备，adb 所有命令本来就带 -s，互不冲突。
'use strict';
const { spawn } = require('child_process');
const readline = require('readline');
const fs = require('fs');
const path = require('path');
const { devices, mdnsServices, connectEp, isAlive } = require('./core/adb');

const ROOT = __dirname;
const SCRIPTS = [
  ['ks-auto.js', '快手极速版(全功能)'],
  ['ks-lite.js', '快手极速版(纯刷)'],
  ['ks-ad.js', '快手极速版(看广告打卡)'],
  ['douyin-auto.js', '抖音极速版(纯刷)'],
  ['meituan-auto.js', '美团(视频)'],
  ['hema-auto.js', '河马剧场(全功能)'],
  ['hema-lite.js', '河马剧场(纯刷)'],
];

const NODE = process.execPath;

// ── 收集所有可用设备：已连的（USB/无线）+ mDNS 发现但还没连的无线设备 ──
async function gatherDevices() {
  const list = devices().filter(d => d.state === 'device')
    .map(d => ({ serial: d.serial, wireless: d.wireless }));
  const md = mdnsServices();
  for (const it of md.connect) {
    if (list.some(d => d.serial === it.ep)) continue;
    if (connectEp(it.ep).ok && isAlive(it.ep)) list.push({ serial: it.ep, wireless: true });
  }
  return list;
}

function ask(rl, q) { return new Promise(res => rl.question(q, a => res(String(a).trim()))); }

async function interactive() {
  console.log('====== 多台设备并行刷 ======');
  console.log('正在扫描设备（USB + 无线）……');
  const devs = await gatherDevices();
  if (!devs.length) {
    console.log('没找到任何设备：USB 插好并开 USB 调试，无线先跑 node wifi-connect.js --ip 手机IP');
    process.exit(1);
  }
  console.log('');
  console.log('在线设备：');
  devs.forEach((d, i) => console.log(`  ${i + 1}) ${d.serial}   ${d.wireless ? '（无线）' : '（USB）'}`));
  console.log('');

  const rl = readline.createInterface({ input: process.stdin, output: process.stdout });
  const plan = [];
  for (;;) {
    console.log('—— 配置第 ' + (plan.length + 1) + ' 个任务（同一台设备可以跑多个脚本，但建议一台一个）——');
    console.log('  跑什么脚本：');
    SCRIPTS.forEach((s, i) => console.log(`    ${i + 1}) ${s[1]}  (${s[0]})`));
    const a1 = await ask(rl, '  序号（q=配完开跑，回车=结束）: ');
    if (/^(q|Q)$/.test(a1)) break;
    if (!a1) { if (plan.length) break; continue; }
    const sc = SCRIPTS[parseInt(a1, 10) - 1];
    if (!sc) { console.log('  序号不对，重来'); continue; }
    const a2 = await ask(rl, `  用哪台设备（1-${devs.length}，回车=1）: `);
    const dv = devs[parseInt(a2, 10) - 1] || devs[0];
    const extra = await ask(rl, '  附加参数（直接回车=默认 --loop --gap 30，例：--ads 20）: ');
    plan.push({ script: sc[0], name: sc[1], serial: dv.serial, extra: extra.trim() });
    console.log(`  ✓ 已配：${sc[1]} @ ${dv.serial}`);
    console.log('');
  }
  rl.close();
  if (!plan.length) { console.log('没配任何任务，退出。'); process.exit(0); }
  return plan;
}

function fromArgs(argv) {
  const plan = [];
  for (const a of argv) {
    const m = /^([^=]+)=(.+)$/.exec(a);
    if (!m) { console.log('参数看不懂：' + a + '（格式 脚本.js=serial）'); process.exit(2); }
    plan.push({ script: m[1], name: m[1], serial: m[2], extra: '' });
  }
  return plan;
}

// ── 并行跑 ─────────────────────────────────────────────
function runAll(plan) {
  fs.mkdirSync(path.join(ROOT, 'logs'), { recursive: true });
  const tag = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19);
  const kids = [];
  console.log('');
  console.log(`====== 开跑：${plan.length} 个任务并行 ======`);
  plan.forEach((p, i) => {
    const args = [path.join(ROOT, p.script), '--device', p.serial, '--loop', '--gap', '30'];
    if (p.extra) args.push(...p.extra.split(/\s+/));
    const logFile = path.join(ROOT, 'logs', `multi-${p.script.replace(/\.js$/, '')}-${p.serial.replace(/[:.]/g, '_')}-${tag}.log`);
    const out = fs.openSync(logFile, 'a');
    const prefix = `[${p.name}@${p.serial}] `;
    const kid = spawn(NODE, args, { cwd: ROOT, stdio: ['ignore', 'pipe', 'pipe'] });
    const wire = (stream, isErr) => {
      let buf = '';
      stream.setEncoding('utf8');
      stream.on('data', ch => {
        buf += ch;
        let idx;
        while ((idx = buf.indexOf('\n')) >= 0) {
          const line = buf.slice(0, idx); buf = buf.slice(idx + 1);
          if (line.trim()) {
            process.stdout.write(prefix + line + '\n');
            fs.writeSync(out, line + '\n');
          }
        }
      });
    };
    wire(kid.stdout); wire(kid.stderr, true);
    kid.on('exit', code => {
      const m = prefix + `已退出（${code}），日志: logs\\${path.basename(logFile)}`;
      console.log(m);
      try { fs.writeSync(out, m + '\n'); fs.closeSync(out); } catch (e) {}
    });
    kids.push(kid);
    console.log(prefix + `启动: node ${p.script} --device ${p.serial} ${p.extra}`.trim());
  });

  // Ctrl+C：全部停掉（不 force-stop 手机，子进程自己收尾）
  const killAll = () => { for (const k of kids) { try { k.kill(); } catch (e) {} } };
  process.on('SIGINT', () => { console.log('\n收到 Ctrl+C，正在停掉全部任务……'); killAll(); setTimeout(() => process.exit(0), 1500); });
  process.on('SIGTERM', killAll);

  // 全部跑完自己退出
  let alive = kids.length;
  kids.forEach(k => k.on('exit', () => { if (--alive === 0) { console.log('全部任务结束。'); process.exit(0); } }));
}

(async () => {
  const argv = process.argv.slice(2);
  const plan = argv.length ? fromArgs(argv) : await interactive();
  if (plan.length) runAll(plan);
})();
