// live-search-recovery.js —— 真机端到端验证「进搜索页不再冻结，能 BACK 恢复继续」
// 安全：只做 see / classify / back / 一次搜索入口点击复现，绝不 tap 任何领取/广告/下载按钮。
'use strict';
const { spawnSync } = require('child_process');
const u = require('./core/ui');
const A = process.env.KS_ADB || 'C:\\Android\\platform-tools\\adb.exe';
const SERIAL = process.env.KS_SERIAL || 'PWH4C19717000230';
const PKG = 'com.ss.android.ugc.aweme.lite';
const sh = (s) => spawnSync(A, ['-s', SERIAL, 'shell'].concat(s), { encoding: 'utf8' }).stdout || '';

function focus() {
  const o = sh(['dumpsys', 'window']);
  const m = o.match(/mCurrentFocus=Window\{[^}]*\s+([^\s/]+)\/([^\s}]+)/);
  return m ? m[1] + '/' + m[2] : '(unknown)';
}

(async () => {
  // 确保在 feed：回到桌面→拉起抖音→等一下
  sh(['shell', 'input', 'keyevent', 'KEYCODE_HOME']);
  await new Promise(r => setTimeout(r, 800));
  sh(['shell', 'monkey', '-p', PKG, '-c', 'android.intent.category.LAUNCHER', '1']);
  await new Promise(r => setTimeout(r, 4000));

  const bot = new u.Bot({ serial: SERIAL, pkg: PKG, log: (m) => console.log(m), pauseForUser: true, dry: false });
  const W = bot.W, H = bot.H;
  console.log('屏幕 ' + W + 'x' + H + '  前台=' + focus());

  // 1) feed 基线
  let r = await bot.seeEx('基线');
  console.log('基线 state=' + r.ex.state + ' conf=' + r.ex.confidence + ' actionable=' + r.ex.actionable + ' needsUser=' + r.ex.requiresUser);
  if (r.ex.state !== 'feed') { console.log('（基线不在 feed，先返回一次）'); bot.back(); await new Promise(r => setTimeout(r, 1500)); r = await bot.seeEx('基线2'); console.log('基线2 state=' + r.ex.state); }

  // 2) 进搜索页：点 feed 顶栏「搜索」入口（顶栏右侧），找不到则点顶部中间
  console.log('\n>>> 复现：进入搜索页');
  sh(['shell', 'input', 'tap', String(Math.round(W * 0.93)), String(Math.round(H * 0.072))]);
  await new Promise(r => setTimeout(r, 2500));
  r = await bot.seeEx('搜索页');
  console.log('搜索页 state=' + r.ex.state + ' conf=' + r.ex.confidence + ' actionable=' + r.ex.actionable + ' needsUser=' + r.ex.requiresUser + ' legacy=' + u.PAGES.toLegacy(r.ex.state));
  const isSearch = (r.ex.state === 'search');

  // 3) 验证恢复：BACK 后应回到 feed（watchFeed 静止分支对 search 正是这么做的）
  console.log('\n>>> 验证恢复：BACK 退出搜索页');
  bot.back('退出搜索页');
  await new Promise(r => setTimeout(r, 2200));
  r = await bot.seeEx('恢复后');
  console.log('恢复后 state=' + r.ex.state + ' conf=' + r.ex.confidence + '（期望 feed）');
  const recovered = (r.ex.state === 'feed');

  console.log('\n================ 结论 ================');
  console.log('搜索页被判 search ：' + (isSearch ? 'PASS' : 'CHECK（可能点偏，见上方 state）'));
  console.log('BACK 后回到 feed   ：' + (recovered ? 'PASS（不会冻结）' : 'CHECK'));
  console.log('诊断 diag.sees=' + bot.diag.sees + ' uncertain=' + bot.diag.uncertain + ' byState=' + JSON.stringify(bot.diag.byState));
  process.exit(0);
})().catch(e => { console.error('ERR', e); process.exit(2); });
