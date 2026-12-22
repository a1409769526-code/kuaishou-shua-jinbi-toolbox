// dump-replay.js —— 把真实 uiautomator dump(xml) 转成 {t,cx,cy} 行，喂 pages.classify 离线回放。
// 用法： node dump-replay.js <xml路径> [W H]
'use strict';
const fs = require('fs');
const PAGES = require('./core/pages');

const file = process.argv[2];
if (!file) { console.error('用法: node dump-replay.js <xml> [W H]'); process.exit(2); }
let W = +(process.argv[3] || 1080), H = +(process.argv[4] || 2310);
const xml = fs.readFileSync(file, 'utf8');

// bounds="[left,top][right,bottom]" 提节点
const nodeRe = /<node[^>]*?text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"[^>]*?>/g;
let m; const lines = [];
while ((m = nodeRe.exec(xml)) !== null) {
  const t = m[1];
  if (!t || !t.trim()) continue;
  const l = +m[2], tp = +m[3], r = +m[4], b = +m[5];
  lines.push({ t, cx: Math.round((l + r) / 2), cy: Math.round((tp + b) / 2), x: l, y: tp });
}
// 若节点里没 text，退而取 content-desc
if (lines.length < 4) {
  const descRe = /<node[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"[^>]*?>/g;
  while ((m = descRe.exec(xml)) !== null) {
    const t = m[1]; if (!t || !t.trim()) continue;
    const l = +m[2], tp = +m[3], r = +m[4], b = +m[5];
    lines.push({ t, cx: Math.round((l + r) / 2), cy: Math.round((tp + b) / 2) });
  }
}
// 屏幕尺寸从 bounds 最大值兜底推
const maxX = Math.max(0, ...lines.map(x => x.x || 0)), maxY = Math.max(0, ...lines.map(x => x.y || 0));
if (maxX > 0) W = Math.max(W, Math.min(1440, maxX + 200));
if (maxY > 0) H = Math.max(H, Math.min(3200, maxY + 200));

const s = { ok: true, lines, text: lines.map(l => l.t).join('|') };
const ex = PAGES.classify(s, { W, H });
console.log(`文件=${file} 节点文本行数=${lines.length} 推断=${W}x${H}`);
console.log(`state=${ex.state} conf=${(ex.confidence||0).toFixed(2)} actionable=${ex.actionable} needsUser=${ex.requiresUser} legacy=${PAGES.toLegacy(ex.state)}`);
console.log(`reason=${ex.reason}`);
console.log(`全部文本: ${lines.map(l => l.t.replace(/\s/g, '')).join('/').slice(0, 400)}`);
