#!/usr/bin/env node
/**
 * clip-ingest.js —— 把一个纯文本文件（剪贴板转储）里的快手 cookie 归一化后写进 data/env.txt，
 * 然后立刻跑一次任务。由 watch-clipboard.ps1 调用。
 * 用法：node clip-ingest.js <dumpFile>
 */
'use strict';
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');

const ROOT = __dirname;
const ENV_FILE = path.join(ROOT, 'data', 'env.txt');
const LOGS = path.join(ROOT, 'logs');
fs.mkdirSync(LOGS, { recursive: true });

const dump = process.argv[2];
if (!dump || !fs.existsSync(dump)) { console.error('no dump file'); process.exit(2); }

let raw = fs.readFileSync(dump, 'utf8').replace(/^\uFEFF/, '');
raw = raw.replace(/^\s*Cookie\s*:\s*/i, '').trim();

// 支持一次粘多个账号：按换行 / 明显分隔符拆，再各自校验必须含 kwpsec=
let parts = raw.split(/\r?\n/).map(s => s.trim()).filter(Boolean);
if (parts.length === 1 && parts[0].includes('kwpsec=')) {
  // 单行里塞了多个账号（用 & 或重复的 kwpsec= 区分）
  const m = parts[0].split(/(?=kwpsec=)/g).map(s => s.trim()).filter(Boolean);
  if (m.length > 1) parts = m;
}
const cookies = parts.filter(p => /kwpsec=/.test(p)).map(p => p.replace(/[;\s]+$/, ''));
if (!cookies.length) { console.error('dump 里没有 kwpsec=，跳过'); process.exit(3); }

// 备份 + 重写 env.txt（保留其它变量行）
let others = [];
if (fs.existsSync(ENV_FILE)) {
  const old = fs.readFileSync(ENV_FILE, 'utf8').replace(/^\uFEFF/, '').split(/\r?\n/);
  others = old.filter(l => l.trim() && !/^\s*KSJS_COOKIE\s*=/.test(l) && !/^#\s*环境变量/.test(l));
} else {
  others = ['# 环境变量：每行 KEY=VALUE；同名多行 = 多账号'];
}
fs.writeFileSync(
  ENV_FILE,
  ['# 环境变量：每行 KEY=VALUE；同名多行 = 多账号', ...others.filter(l => !l.startsWith('# 环境变量')),
   ...cookies.map(c => `KSJS_COOKIE=${c}`)].join('\n') + '\n',
  'utf8'
);

const logLine = `[${new Date().toLocaleString('zh-CN')}] 导入 ${cookies.length} 个账号，cookie 长度 ${cookies.map(c => c.length).join('/')}`;
fs.appendFileSync(path.join(LOGS, 'clip-watch.log'), logLine + '\n', 'utf8');
console.log(logLine);

// 跑一次任务
const child = spawn(process.execPath, [path.join(ROOT, 'ql.js'), 'run', '快手极速版'], {
  cwd: ROOT, stdio: ['ignore', 'pipe', 'pipe'],
});
let out = '';
child.stdout.on('data', d => (out += d));
child.stderr.on('data', d => (out += d));
child.on('exit', code => {
  const tail = out.trim().split(/\r?\n/).slice(-6).join('\n');
  fs.appendFileSync(path.join(LOGS, 'clip-watch.log'), `[${new Date().toLocaleString('zh-CN')}] 任务退出码 ${code}\n${tail}\n`, 'utf8');
  console.log(`exit ${code}`);
});
