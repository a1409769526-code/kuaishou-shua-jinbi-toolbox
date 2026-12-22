#!/usr/bin/env node
/**
 * ql.js —— 青龙（Qinglong）兼容的本地脚本运行环境
 * 目录结构：
 *   data/env.txt        环境变量（每行 KEY=VALUE；同名多行 = 多账号，运行时用换行拼接）
 *   data/crontab.txt    定时任务（每行：cron表达式 任务名 脚本文件）
 *   scripts/            脚本目录（如 jd_ksjs.js、sendNotify.js）
 *   logs/               运行日志
 *
 * 用法：
 *   node ql.js env list | set KEY VALUE | del KEY
 *   node ql.js task list | add "5 * * * * 快手 jd_ksjs.js" | del 任务名
 *   node ql.js run 快手           立即执行一次
 *   node ql.js log 快手 [行数]     查看日志
 *   node ql.js daemon             常驻调度（Ctrl+C 退出）
 *   node ql.js once               按 crontab 判断“当前分钟”该跑哪些任务，跑完退出（给 Windows 计划任务用）
 */
'use strict';
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');

const ROOT = __dirname;
const DATA = path.join(ROOT, 'data');
const SCRIPTS = path.join(ROOT, 'scripts');
const LOGS = path.join(ROOT, 'logs');
const ENV_FILE = path.join(DATA, 'env.txt');
const CRON_FILE = path.join(DATA, 'crontab.txt');

[DATA, SCRIPTS, LOGS].forEach(d => fs.mkdirSync(d, { recursive: true }));

/* ---------------- 环境变量 ---------------- */
function readEnvFile() {
  if (!fs.existsSync(ENV_FILE)) return [];
  return fs.readFileSync(ENV_FILE, 'utf8')
    .split(/\r?\n/)
    .map(l => l.trim())
    .filter(l => l && !l.startsWith('#') && l.includes('='))
    .map(l => {
      const i = l.indexOf('=');
      return { key: l.slice(0, i).trim(), value: l.slice(i + 1).trim() };
    });
}

function writeEnvFile(rows) {
  fs.writeFileSync(ENV_FILE, rows.map(r => `${r.key}=${r.value}`).join('\n') + '\n', 'utf8');
}

/** 合并同名变量：多个同名变量按行拼接（脚本内用换行/& 分隔多账号） */
function buildProcessEnv() {
  const env = Object.assign({}, process.env);
  const map = new Map();
  for (const { key, value } of readEnvFile()) {
    if (!map.has(key)) map.set(key, []);
    map.get(key).push(value);
  }
  for (const [k, vals] of map) env[k] = vals.join('\n');
  return env;
}

/* ---------------- cron ---------------- */
function parseField(field, min, max) {
  const out = new Set();
  for (const part of field.split(',')) {
    let [range, stepStr] = part.split('/');
    const step = stepStr ? parseInt(stepStr, 10) : 1;
    let lo, hi;
    if (range === '*') { lo = min; hi = max; }
    else if (range.includes('-')) {
      const [a, b] = range.split('-').map(Number);
      lo = a; hi = b;
    } else { lo = hi = parseInt(range, 10); }
    if (Number.isNaN(lo) || Number.isNaN(hi)) continue;
    for (let v = lo; v <= hi; v += step) out.add(v);
  }
  return out;
}

function cronMatches(expr, d) {
  const f = expr.trim().split(/\s+/);
  if (f.length < 5) return false;
  const [mi, ho, dom, mon, dow] = f;
  const m = parseField(mi, 0, 59), h = parseField(ho, 0, 23);
  const dd = parseField(dom, 1, 31), mo = parseField(mon, 1, 12);
  const w = parseField(dow, 0, 7);
  if (!m.has(d.getMinutes()) || !h.has(d.getHours())) return false;
  if (!dd.has(d.getDate()) || !mo.has(d.getMonth() + 1)) return false;
  const day = d.getDay();
  if (!(w.has(day) || (day === 0 && w.has(7)))) return false;
  return true;
}

function readCrontab() {
  if (!fs.existsSync(CRON_FILE)) return [];
  return fs.readFileSync(CRON_FILE, 'utf8')
    .split(/\r?\n/)
    .map(l => l.trim())
    .filter(l => l && !l.startsWith('#'))
    .map(l => {
      const parts = l.split(/\s+/);
      const cron = parts.slice(0, 5).join(' ');
      const name = parts[5] || 'task';
      const rest = parts.slice(6);
      const file = rest[0] || '';
      const args = rest.slice(1);
      return { cron, name, file, args, raw: l };
    })
    .filter(t => t.file);
}

/* ---------------- 执行 ---------------- */
function runTask(task, tag = '') {
  const script = path.join(SCRIPTS, task.file);
  const stamp = new Date().toISOString().replace(/[:.]/g, '-');
  const logFile = path.join(LOGS, `${task.name}-${stamp}${tag}.log`);
  const fd = fs.openSync(logFile, 'a');
  const head = `[${new Date().toLocaleString('zh-CN')}] start ${task.name} -> ${task.file}${(task.args && task.args.length) ? ' ' + task.args.join(' ') : ''}\n`;
  fs.writeSync(fd, head);
  process.stdout.write(head);

  return new Promise(resolve => {
    const child = spawn(process.execPath, [script, ...(task.args || [])], {
      cwd: SCRIPTS,
      env: buildProcessEnv(),
      stdio: ['ignore', fd, fd],
    });
    child.on('exit', code => {
      const tail = `[${new Date().toLocaleString('zh-CN')}] exit ${code} (log: ${path.relative(ROOT, logFile)})\n`;
      fs.writeSync(fd, tail);
      fs.closeSync(fd);
      process.stdout.write(tail);
      resolve(code);
    });
    child.on('error', err => {
      fs.writeSync(fd, `spawn error: ${err.message}\n`);
      fs.closeSync(fd);
      process.stdout.write(`spawn error: ${err.message}\n`);
      resolve(-1);
    });
  });
}

function newestLog(taskName) {
  if (!fs.existsSync(LOGS)) return null;
  const files = fs.readdirSync(LOGS)
    .filter(f => f.startsWith(taskName + '-'))
    .map(f => ({ f, t: fs.statSync(path.join(LOGS, f)).mtimeMs }))
    .sort((a, b) => b.t - a.t);
  return files.length ? path.join(LOGS, files[0].f) : null;
}

/* ---------------- CLI ---------------- */
const [cmd, ...args] = process.argv.slice(2);

function usage() {
  console.log(`青龙兼容运行环境 (ql.js)

  env list               列出环境变量
  env set KEY VALUE      新增/覆盖变量（追加一行；同名多行即多账号）
  env del KEY            删除该 KEY 的所有行
  task list              列出定时任务
  task add "cron 名字 文件"   例：task add "5 * * * * 快手 jd_ksjs.js"
  task del 名字          删除任务
  run <名字>             立即运行该任务的脚本
  log <名字> [行数]       查看最近一次日志（默认 60 行）
  daemon                 常驻调度（前台）
  once                   只跑“当前分钟”命中的任务后退出
`);
}

(async () => {
  switch (cmd) {
    case 'env': {
      const sub = args[0];
      const rows = readEnvFile();
      if (sub === 'list') {
        if (!rows.length) return console.log('(空) 先执行: node ql.js env set KSJS_COOKIE "kwpsec=..."');
        const grouped = new Map();
        rows.forEach(r => { if (!grouped.has(r.key)) grouped.set(r.key, []); grouped.get(r.key).push(r.value); });
        for (const [k, vals] of grouped) {
          console.log(`${k}  (${vals.length} 条)`);
          vals.forEach((v, i) => {
            const masked = v.length > 24 ? v.slice(0, 12) + '…' + v.slice(-8) : v;
            console.log(`   ${i + 1}. ${masked}`);
          });
        }
        return;
      }
      if (sub === 'set') {
        const key = args[1], value = args.slice(2).join(' ');
        if (!key || !value) return console.error('用法: env set KEY VALUE');
        rows.push({ key, value });
        writeEnvFile(rows);
        return console.log(`已写入 ${key}`);
      }
      if (sub === 'del') {
        const key = args[1];
        writeEnvFile(rows.filter(r => r.key !== key));
        return console.log(`已删除 ${key}`);
      }
      return usage();
    }
    case 'task': {
      const sub = args[0];
      const lines = fs.existsSync(CRON_FILE) ? fs.readFileSync(CRON_FILE, 'utf8').split(/\r?\n/).filter(Boolean) : [];
      if (sub === 'list') {
        const tasks = readCrontab();
        if (!tasks.length) return console.log('(空)');
        tasks.forEach((t, i) => console.log(`${i + 1}. ${t.name}  [${t.cron}]  -> ${t.file}`));
        return;
      }
      if (sub === 'add') {
        const line = args.slice(1).join(' ');
        if (line.split(/\s+/).length < 7) return console.error('用法: task add "5 * * * * 快手 jd_ksjs.js"');
        lines.push(line);
        fs.writeFileSync(CRON_FILE, lines.join('\n') + '\n', 'utf8');
        return console.log('已添加任务: ' + line);
      }
      if (sub === 'del') {
        const name = args[1];
        fs.writeFileSync(CRON_FILE, lines.filter(l => l.split(/\s+/)[5] !== name).join('\n') + '\n', 'utf8');
        return console.log('已删除任务: ' + name);
      }
      return usage();
    }
    case 'run': {
      const tasks = readCrontab();
      const t = tasks.find(x => x.name === args[0]) || { name: args[0], file: args[0] };
      const code = await runTask(t, '-manual');
      process.exit(code === 0 ? 0 : 0);
      return;
    }
    case 'log': {
      const f = newestLog(args[0]);
      if (!f) return console.log('没有日志');
      const n = parseInt(args[1] || '60', 10);
      const content = fs.readFileSync(f, 'utf8').split(/\r?\n/);
      return console.log(content.slice(-n).join('\n'));
    }
    case 'once': {
      const now = new Date();
      const tasks = readCrontab().filter(t => cronMatches(t.cron, now));
      if (!tasks.length) return console.log(`${now.toLocaleString('zh-CN')} 无任务命中`);
      for (const t of tasks) await runTask(t);
      return;
    }
    case 'daemon': {
      console.log(`青龙兼容调度已启动 pid=${process.pid}  任务 ${readCrontab().length} 个`);
      let lastMinute = '';
      const tick = async () => {
        const now = new Date();
        const key = `${now.getFullYear()}-${now.getMonth()}-${now.getDate()}-${now.getHours()}-${now.getMinutes()}`;
        if (key === lastMinute) return;
        lastMinute = key;
        for (const t of readCrontab()) {
          if (cronMatches(t.cron, now)) {
            console.log(`[${now.toLocaleString('zh-CN')}] 命中 ${t.name}`);
            runTask(t).catch(() => {});
          }
        }
      };
      tick();
      setInterval(tick, 10 * 1000);
      return;
    }
    default:
      return usage();
  }
})().catch(e => { console.error(e); process.exit(1); });
