// live-one.js —— 实机看一眼当前页（OCR 路径，等同运行时），分类打印。不滑不点。
'use strict';
const { Vision, ADB, pickDevice } = require('./vision');
const PAGES = require('./core/pages');
const { execFileSync } = require('child_process');
const SERIAL = process.argv[2] || pickDevice();
let W = 1080, H = 2310;
try { const m = /(\d+)x(\d+)/.exec(execFileSync(ADB,['-s',SERIAL,'shell','wm','size'],{encoding:'utf8'})); if(m){W=+m[1];H=+m[2];} } catch(e){}
const v = new Vision(__dirname, SERIAL);
(async () => {
  await v.start();
  const s = await v.see();
  const ex = PAGES.classify(s, { W, H });
  console.log(`OK=${s.ok} err=${s.error||'-'} 行数=${(s.lines||[]).length}  ${W}x${H}`);
  console.log(`state=${ex.state} conf=${(ex.confidence||0).toFixed(2)} actionable=${ex.actionable} needsUser=${ex.requiresUser} legacy=${PAGES.toLegacy(ex.state)}`);
  console.log(`reason=${ex.reason}`);
  console.log('OCR行: ' + (s.lines||[]).map(l=>`[${l.cx},${l.cy}]${l.t.replace(/\s/g,'')}`).join(' / ').slice(0,500));
  v.stop();
})().catch(e=>{console.error('ERR',e);v.stop();process.exit(1);});
