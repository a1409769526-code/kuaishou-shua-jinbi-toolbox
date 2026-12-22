/**
 * 自动刷金币 · 手机版 v2（整合版）—— 一个脚本 = 电脑端 7 个脚本的全部功能
 * 运行环境：AutoX.js（开源无障碍自动化，见 打包成APK步骤.md）
 *
 * 整合的功能：
 *   ① 快手极速版 全功能：签到打卡 + 任务中心 + 开宝箱 + 看广告 + 刷视频
 *   ② 快手极速版 看广告打卡（例片标准）：连续打卡→去领取→观看广告 x/20→去观看→
 *      弹窗去看看广告→看完整条（出现「已成功领取」才算数）→退回→再点，直到 20/20
 *   ③ 快手极速版 纯刷视频
 *   ④ 抖音极速版 刷视频 + 红包
 *   ⑤ 美团 视频频道刷视频
 *   ⑥ 河马剧场 刷短剧 + 福利中心领金币
 *   ⑦ 河马剧场 纯刷
 * 悬浮面板：开始/暂停/继续 + 换App + 三个功能开关（任务/看广告/刷视频），随时可停。
 *
 * 铁律（写死在代码里，开关关不掉）：
 *   1. 绝不点「快速通 / 跳过今日任务」—— 那是付 0.54~0.72 元 + 9900 金币的付费陷阱；
 *   2. 绝不点任何「下载 / 安装 / 打开第三方应用 / 我要更快拿奖」；
 *   3. 结算弹窗「领取奖励 / 再看1个」不点（点了会无限串下一条广告）；
 *   4. 退回只按一次 BACK，按完必须重新看屏。
 *
 * 兼容说明：AutoX.js 用 Rhino 引擎，不支持 async/await、箭头函数、模板字符串 ——
 * 全文件用同步写法（findOne/sleep 本身就是阻塞的），可直接打包 APK。
 */

// ═══════════════════════ 通知权限（Android 13+ 的 toast 必须要） ═══════════════════════
// 没给通知权限时，AutoX/打包APK 会弹「需要通知权限，高版本系统需要通知权Toast才能正常显示」
// 并卡住。这里自己先申请一次，并把 toast 换成本地安全版：拿不到权限就只写日志，绝不打断流程。
var PERM_NOTIFY = 'android.permission.POST_NOTIFICATIONS';
function notifyAllowed() {
  try { return context.checkSelfPermission(PERM_NOTIFY) == 0; } catch (e) {}
  try { return context.getPackageManager().checkPermission(PERM_NOTIFY, context.getPackageName()) == 0; } catch (e2) {}
  return true;   // 老系统/取不到状态，当已授权
}
function askNotify() {
  if (notifyAllowed()) return;
  try {
    runtime.requestPermissions([PERM_NOTIFY], function (res) {
      console.log('通知权限结果: ' + JSON.stringify(res));
    });
    sleep(1200);
  } catch (e) { console.log('申请通知权限失败: ' + e); }
}
// 统一出口：有权限才调系统 toast（避免 AutoX 那个权限弹窗），否则只落 console
function say(msg) {
  console.log(msg);
  if (!notifyAllowed()) return;
  try { toast(msg); } catch (e) {}
}

// ═══════════════════════ 配置（想改节奏改这里） ═══════════════════════
var APPS = {
  ks: { name: '快手极速版', pkg: 'com.kuaishou.nebula', tasks: true, adGrind: true, chest: true,
        earnWords: ['去赚钱'], homeTab: '首页', videosPerRound: 12 },
  dy: { name: '抖音极速版', pkg: 'com.ss.android.ugc.aweme.lite', tasks: false, adGrind: false, chest: true,
        homeTab: '首页', videosPerRound: 12 },
  mt: { name: '美团视频', pkg: 'com.sankuai.meituan', tasks: false, adGrind: false, chest: false,
        videoTab: '视频', homeTab: '首页', videosPerRound: 12 },
  hm: { name: '河马剧场', pkg: 'com.dz.hmjc', tasks: true, adGrind: false, chest: false,
        earnWords: ['福利'], homeTab: '首页', videosPerRound: 8 },
};
var APP_ORDER = ['ks', 'dy', 'mt', 'hm'];

var CFG = {
  watchSec: [6, 13],       // 每条视频随机停留秒
  hmWatchSec: [8, 16],     // 河马短剧看久一点
  adsMax: 20,              // 看广告打卡：最多做几个
  adFullSec: 95,           // 一条广告最多等多久（完整看完才计数）
  restSec: 30,             // 每轮之间歇多少秒
  taskSteps: 18,           // 任务中心最多点几步
};

// 付费陷阱（出现绝不点）
var PAY = ['快速通', '跳过今日', '去支付', '立即支付', '查看额度', '借到银行卡'];
// 下载/串广告陷阱（绝不点）
var DANGER = ['立即下载', '点击下载', '安装', '打开第三方应用', '第三方应用', '我要更快拿奖',
              '更快拿奖', '领取奖励', '再看1个', '去微信', '粘贴给好友', '分享', '邀请'];
// 能加金币的字，按优先级（同电脑版 core/ui.js 的 DO 表）
var DO = ['立即打卡', '去打卡', '立即签到', '去签到', '开宝箱得金币', '开宝箱', '领取宝箱',
          '一键领取', '立即领取', '点击领取', '确认领取', '开心收下', '领取',
          '继续观看', '继续看', '去观看', '点击观看', '去看广告', '去完成', '去领取', '领福利',
          '每日签到', '签到', '知道了', '我知道了'];
// 广告完成的字（看到它这条才算计数）
var REWARDED_TXT = ['已成功领取', '领取成功', '奖励已发放', '奖励到账', '金币已到账'];

// ═══════════════════════ 全局状态 ═══════════════════════
var running = false, stopAll = false;
var appKey = 'ks', app = APPS['ks'];
var mod = { task: true, ad: true, feed: true };   // 悬浮面板三个开关（随机点赞已删除）
var stats = { round: 0, videos: 0, ads: 0, adsDone: 0 };

function W() { return device.width; }
function H() { return device.height; }
function rnd(a, b) { return a + Math.random() * (b - a); }
function flatText() { return ''; }

// 暂停时等在这，直到「继续」或「停止」
function gate() {
  while (!running && !stopAll) sleep(300);
  return !stopAll;
}

// ═══════════════════════ 找按钮 / 点按钮 ═══════════════════════
function unsafe(t) {
  t = String(t || '');
  for (var i = 0; i < PAY.length; i++) if (t.indexOf(PAY[i]) >= 0) return true;
  for (i = 0; i < DANGER.length; i++) if (t.indexOf(DANGER[i]) >= 0) return true;
  return false;
}

function clickNode(n, note) {
  var b = n.bounds();
  console.log('tap ' + (note || '') + ' (' + b.centerX() + ',' + b.centerY() + ')');
  if (!n.click()) click(b.centerX(), b.centerY());
}

// words: 字符串数组（精确/包含都行）；timeout 毫秒。返回点掉与否。
function tapTexts(words, timeout, maxLen) {
  for (var i = 0; i < words.length; i++) {
    var n = (typeof words[i] === 'string')
      ? textContains(words[i]).findOnce() || text(words[i]).findOnce()
      : textMatches(words[i]).findOnce();
    if (n && !unsafe(n.text())) {
      var t = String(n.text());
      if (maxLen && t.length > maxLen) continue;
      clickNode(n, t);
      return true;
    }
  }
  // 等 timeout 再来一轮（控件懒加载）
  if (timeout) {
    var end = Date.now() + timeout;
    while (Date.now() < end) {
      sleep(800);
      for (i = 0; i < words.length; i++) {
        var m = (typeof words[i] === 'string')
          ? textContains(words[i]).findOnce()
          : textMatches(words[i]).findOnce();
        if (m && !unsafe(m.text())) {
          var s = String(m.text());
          if (maxLen && s.length > maxLen) continue;
          clickNode(m, s);
          return true;
        }
      }
    }
  }
  return false;
}

// 点「包含 rowWords 的那一行」同排右侧的 btnWords 按钮
function tapRowButton(rowWords, btnWords) {
  for (var i = 0; i < rowWords.length; i++) {
    var row = textContains(rowWords[i]).findOnce();
    if (!row) continue;
    var p = row.parent();
    for (var j = 0; j < btnWords.length; j++) {
      var btn = p && p.findOne(textContains(btnWords[j]));
      if (btn && !unsafe(btn.text())) { clickNode(btn, String(btn.text())); return true; }
    }
    var b = row.bounds();
    click(b.centerX() + b.width() * 0.3, b.centerY());   // 整行可点
    return true;
  }
  return false;
}

// ═══════════════════════ 广告处理（通用） ═══════════════════════
// 当前已经处在广告里：等到出现「已成功领取」或它自己退，绝不提前点掉。
function watchAdUntilDone() {
  var t0 = Date.now();
  while (Date.now() - t0 < CFG.adFullSec * 1000) {
    if (!gate()) return 'stopped';
    sleep(4000);
    // ① 奖励到账 → 这条真的计数了
    for (var i = 0; i < REWARDED_TXT.length; i++) {
      if (textContains(REWARDED_TXT[i]).findOnce()) { console.log('  广告奖励已到账'); return 'reward'; }
    }
    // ② 广告自己退回打卡页（看到「观看广告（x/20）」）
    if (readProgress()) return 'auto';
    // ③ 中途弹窗「今日广告任务」：点绿色 去看看广告（绝不点快速通）
    tapTexts(['去看看广告', '去看广告'], 0);
    // ④ 提前退出确认
    tapTexts(['继续观看', '继续看'], 0);
    if (textContains('确认要离开').findOnce() || textContains('放弃奖励离开').findOnce()) {
      tapTexts(['放弃奖励离开'], 0);
      return 'giveup';
    }
    // ⑤ 到点可跳过
    if (Date.now() - t0 > 30000 && tapTexts(['跳过广告'], 0)) return 'skip';
  }
  return 'timeout';
}

// 退广告回到该回的页：一次 BACK，验屏
function backOnce() {
  back();
  sleep(1600);
}

// ═══════════════════════ 快手「看广告打卡」（例片标准） ═══════════════════════
function readProgress() {
  var n = textMatches(/观看广告[（(]?\s*\d+\s*\/\s*\d+/).findOnce();
  if (!n) return null;
  var m = /(\d+)\s*\/\s*(\d+)/.exec(String(n.text()));
  return m ? { cur: +m[1], total: +m[2] } : null;
}

function openCheckinPage() {
  if (readProgress()) return true;
  // ① 任务中心里的「连续打卡」行
  if (tapRowButton(['连续打卡', '打卡任务', '白拿'], ['去领取', '领取', '去完成'])) {
    sleep(4000);
    if (readProgress()) return true;
  }
  // ② 底栏「去赚钱」→ 再找打卡行
  tapTexts(['去赚钱'], 4000, 6);
  sleep(4500);
  if (tapRowButton(['连续打卡', '打卡任务', '白拿'], ['去领取', '领取', '去完成'])) {
    sleep(4000);
    if (readProgress()) return true;
  }
  // ③ 回首页点左上角红包宝箱（0.10W, 0.20H）
  toHome();
  click(Math.round(W() * 0.10), Math.round(H() * 0.20));
  sleep(4500);
  if (tapRowButton(['连续打卡', '打卡任务', '白拿'], ['去领取', '领取', '去完成'])) {
    sleep(4000);
    if (readProgress()) return true;
  }
  return !!readProgress();
}

function toHome() {
  for (var i = 0; i < 3; i++) {
    if (textContains(app.homeTab).findOnce()) { tapTexts([app.homeTab], 1500, 4); sleep(1800); return; }
    backOnce();
  }
  launchPackage(app.pkg);
  sleep(4000);
}

function adGrindLoop() {
  if (!openCheckinPage()) { console.log('没找到打卡页（可能已做完/入口变了）'); return; }
  var done = 0, noGain = 0, lastCur = null;
  while (!stopAll && done < CFG.adsMax) {
    if (!gate()) break;
    var p = readProgress();
    if (!p) { if (!openCheckinPage()) break; continue; }
    if (p.cur >= p.total) { say('打卡完成 ' + p.cur + '/' + p.total + '！'); break; }
    setInfo('看广告打卡 ' + p.cur + '/' + p.total);
    // 点「去观看」；弹窗已开着就直接点弹窗的 去看看广告
    if (!tapTexts(['去观看', '立即观看'], 3000, 8)) {
      if (textContains('今日广告任务').findOnce() || textContains('任选').findOnce()) {
        tapTexts(['去看看广告', '去看广告'], 3000);
      } else if (!openCheckinPage()) break;
      continue;
    }
    sleep(2800);
    if (textContains('今日广告任务').findOnce() || textContains('任选').findOnce()) {
      tapTexts(['去看看广告', '去看广告'], 3000);
    }
    var r = watchAdUntilDone();
    if (r === 'stopped') break;
    stats.ads++;
    // 退回打卡页（最多 4 次 BACK，每次都验屏）
    for (var k = 0; k < 4; k++) {
      if (readProgress()) break;
      if (textContains('放弃奖励离开').findOnce()) { tapTexts(['放弃奖励离开'], 0); sleep(1500); continue; }
      backOnce();
    }
    var p2 = readProgress();
    if (p2 && p2.cur != null) {
      if (lastCur == null || p2.cur >= lastCur) { noGain = 0; if (p2.cur > lastCur) stats.adsDone++; }
      else noGain++;
      lastCur = p2.cur;
    }
    if (noGain >= 4) { console.log('连续 4 个进度没动，收工'); break; }
    done++;
  }
}

// ═══════════════════════ 任务中心 / 福利中心（签到领币） ═══════════════════════
function runTasks() {
  if (app.earnWords) tapTexts(app.earnWords, 5000, 6);
  sleep(4500);
  for (var i = 0; i < CFG.taskSteps; i++) {
    if (!gate()) break;
    // 广告页先处理广告
    if (textContains('后可领取').findOnce() || textContains('跳过广告').findOnce() ||
        textContains('确认要离开').findOnce()) {
      var r = watchAdUntilDone();
      if (r === 'reward' || r === 'auto') { backOnce(); }
      continue;
    }
    var clicked = false;
    for (var j = 0; j < DO.length; j++) {
      if (tapTexts([DO[j]], 0, 10)) { clicked = true; stats.ads += 0; sleep(2600); break; }
    }
    if (!clicked) {
      // 没可点的就关弹窗（×），再往下翻
      if (!tapTexts(['关闭', '以后再说', '暂不', '取消'], 0, 8)) {
        swipe(W() / 2, H() * 0.78, W() / 2, H() * 0.34, 240);
        sleep(1500);
      }
    } else if (textContains('后可领取').findOnce() || textContains('跳过广告').findOnce()) {
      var rr = watchAdUntilDone();
      if (rr) { backOnce(); sleep(1500); }
    }
  }
  toHome();
}

// ═══════════════════════ 刷视频（不点赞）═══════════════════════
function feedLoop(n) {
  var range = appKey === 'hm' ? CFG.hmWatchSec : CFG.watchSec;
  for (var i = 0; i < n; i++) {
    if (!gate()) break;
    swipe(W() / 2, H() * 0.72, W() / 2, H() * 0.28, 240);
    stats.videos++;
    setInfo('刷视频 ' + (i + 1) + '/' + n + ' 广告' + stats.adsDone);
    // 看够时间（期间保持暂停可控）
    var until = Date.now() + rnd(range[0], range[1]) * 1000;
    while (Date.now() < until) { if (!gate()) break; sleep(500); }
    if (!running || stopAll) break;
    // 广告卡片：看到「跳过广告」等就处理掉
    if (textContains('跳过广告').findOnce() || textContains('后可领取').findOnce()) {
      var r = watchAdUntilDone();
      if (r) backOnce();
    }
    if (!gate()) break;
  }
}

// ═══════════════════════ 悬浮控制面板 ═══════════════════════
var win = null;
function buildFloaty() {
  win = floaty.window(
    <frame>
      <vertical bg="#cc1f1f1f" padding="10">
        <text id="title" textColor="#ffffff" textSize="13sp" text="自动刷金币 · 手机版"/>
        <text id="info" textColor="#ffcc00" textSize="11sp" text="按「开始」开跑"/>
        <horizontal>
          <button id="btnGo" text="开始" textSize="12sp" marginRight="4"/>
          <button id="btnApp" text="换App" textSize="12sp" marginRight="4"/>
          <button id="btnStop" text="停止" textSize="12sp"/>
        </horizontal>
        <horizontal>
          <checkbox id="cbTask" text="任务签到" textColor="#eeeeee" textSize="11sp"/>
          <checkbox id="cbAd" text="看广告" textColor="#eeeeee" textSize="11sp"/>
        </horizontal>
        <horizontal>
          <checkbox id="cbFeed" text="刷视频" textColor="#eeeeee" textSize="11sp"/>
        </horizontal>
      </vertical>
    </frame>
  );
  win.setPosition(16, 160);
  // 拖标题移动
  var lastX = 0, lastY = 0;
  win.title.setOnTouchListener(function (v, e) {
    var a = e.getAction();
    if (a == 0) { lastX = e.getRawX(); lastY = e.getRawY(); }
    else if (a == 2) {
      win.setPosition(win.getX() + e.getRawX() - lastX, win.getY() + e.getRawY() - lastY);
      lastX = e.getRawX(); lastY = e.getRawY();
      return true;
    }
    return false;
  });
  win.btnGo.on('click', function () {
    running = !running;
    try { win.btnGo.setText(running ? '暂停' : '继续'); } catch (err) {}
  });
  win.btnApp.on('click', function () {
    var idx = APP_ORDER.indexOf(appKey);
    appKey = APP_ORDER[(idx + 1) % APP_ORDER.length];
    app = APPS[appKey];
    setInfo('已切到：' + app.name);
  });
  win.btnStop.on('click', function () { stopAll = true; running = false; });
  win.cbTask.setChecked(mod.task); win.cbAd.setChecked(mod.ad);
  win.cbFeed.setChecked(mod.feed);
  win.cbTask.on('check', function (c) { mod.task = c; });
  win.cbAd.on('check', function (c) { mod.ad = c; });
  win.cbFeed.on('check', function (c) { mod.feed = c; });
  }

function setInfo(s) { try { win.info.setText(s); } catch (e) {} }

// ═══════════════════════ 主流程 ═══════════════════════
function launchApp() {
  for (var i = 0; i < 3; i++) {
    if (currentPackage() == app.pkg) return true;
    launchPackage(app.pkg);
    sleep(4500);
  }
  return currentPackage() == app.pkg;
}

function oneRound() {
  stats.round++;
  if (!launchApp()) { say('打不开 ' + app.name); return; }
  // 美团：先点进「视频」频道
  if (app.videoTab) { tapTexts([app.videoTab], 5000, 6); sleep(3000); }
  // 快手看广告打卡（例片标准，先做）
  if (mod.ad && app.adGrind) { try { adGrindLoop(); } catch (e) { console.log('adGrind: ' + e); } toHome(); }
  // 任务中心/福利中心
  if (mod.task && app.tasks) { try { runTasks(); } catch (e) { console.log('tasks: ' + e); } toHome(); }
  // 刷视频
  if (mod.feed) feedLoop(app.videosPerRound);
}

function main() {
  askNotify();                          // 先要通知权限（Android 13+ toast 用）
  auto.waitFor();                       // 等无障碍服务
  device.keepScreenOn(24 * 3600000);    // 全程亮屏
  buildFloaty();
  setInfo('当前：' + app.name + ' · 按「开始」');
  while (!stopAll) {
    if (!gate()) continue;
    oneRound();
    if (stopAll || !running) continue;
    // 轮间休息（保持亮屏，暂停也停表）
    setInfo('本轮完成，歇 ' + CFG.restSec + 's');
    var until = Date.now() + CFG.restSec * 1000;
    while (Date.now() < until) { if (!gate()) break; sleep(500); }
  }
  setInfo('已停止');
  say('停止：视频' + stats.videos + ' 广告' + stats.ads + '（计数涨' + stats.adsDone + '）');
}

main();
