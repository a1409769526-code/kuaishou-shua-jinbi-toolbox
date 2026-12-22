// live-probe.js —— 实机纯识别诊断：see → classify → 上滑 → 重复。只看不点任何领奖/广告按钮。
// 用途：拿真实抖音/快手页面的 pages.classify 结果，校准词表与 feed 检测。
'use strict';
const { Vision, ADB, pickDevice } = require('./vision');
const PAGES = require('./core/pages');
const { execFileSync } = require('child_process');

const SERIAL = process.argv[2] || pickDevice();
let W = 1080, H = 2310;
try {
  const sz = execFileSync(ADB, ['-s', SERIAL, 'shell', 'wm', 'size'], { encoding: 'utf8' });
  const m = /(\d+)x(\d+)/.exec(sz); if (m) { W = +m[1]; H = +m[2]; }
} catch (e) {}
const PKG = process.argv[3] || (execFileSync(ADB, ['-s', SERIAL, 'shell', 'dumpsys', 'window'], { encoding: 'utf8' }).match(/mCurrentFocus=Window\{\S+\s(\S+)\//) || [])[1] || '';
console.log(`设备=${SERIAL} 分辨率=${W}x${H} 前台=${PKG}`);

const v = new Vision(__dirname, SERIAL);
function sleep(ms) { return new Promise(r => setTimeout(r, ms)); }
function sw(r1, c1, r2, c2) {
  execFileSync(ADB, ['-s', SERIAL, 'shell', 'input', 'swipe',
    String(Math.round(W * c1)), String(Math.round(H * r1)),
    String(Math.round(W * c2)), String(Math.round(H * r2)), '240']);
}
function swipeUp() { sw(0.72, 0.5, 0.28, 0.5); }

(async () => {
  await v.start();
  const rounds = +(process.argv[4] || 8);
  for (let i = 0; i < rounds; i++) {
    const s = await v.see();
    const ex = PAGES.classify(s, { W, H });
    const texts = (s.lines || []).slice(0, 14).map(l => l.t.replace(/\s/g, '')).join('/');
    console.log(`\n[${i}] ok=${s.ok} err=${s.error || '-'} 行数=${(s.lines || []).length}`);
    console.log(`    state=${ex.state} conf=${(ex.confidence||0).toFixed(2)} actionable=${ex.actionable} needsUser=${ex.requiresUser} legacy=${PAGES.toLegacy(ex.state)}`);
    console.log(`    reason=${ex.reason}`);
    console.log(`    文本: ${texts.slice(0, 160)}`);
    if (i < rounds - 1) { swipeUp(); await sleep(2600); }
  }
  v.stop();
  console.log('\n完成');
})().catch(e => { console.error('ERR', e); v.stop(); process.exit(1); });
