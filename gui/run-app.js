// gui/run-app.js —— 面板唯一的工作进程入口
// 收到一份 JSON（面板根据你勾的选项生成），把勾选项翻译成 App 配置 + 命令行参数，交给通用引擎跑。
// 这样「面板上勾了什么」和「脚本实际做什么」是同一份东西，不会各说一套。
'use strict';
const fs = require('fs');
const path = require('path');
const apps = require('../apps');
const { run } = require('../core/engine');

const specFile = process.argv[2];
if (!specFile) { console.error('缺参数：spec 文件路径'); process.exit(2); }
let spec;
try { spec = JSON.parse(fs.readFileSync(specFile, 'utf8')); }
catch (e) { console.error('读不到任务配置：' + e.message); process.exit(2); }

// 快手有「看广告打卡」专属配置（底栏去赚钱 + 广告计数），勾了广告就用它
const useAd = !!spec.adGrind && spec.appKey === 'kuaishou' && !!apps.kuaishouAd;
const base = useAd ? apps.kuaishouAd : apps[spec.appKey];
if (!base) { console.error('未知 App: ' + spec.appKey); process.exit(2); }

const cfg = Object.assign({}, base);

// ① 做金币任务：只有配置里写了 tasks:true 的 App 才有任务页
cfg.tasks = !!(spec.tasks && base.tasks);
if (cfg.tasks) cfg.taskSteps = base.taskSteps || 24;

// ② 开红包宝箱：没有宝箱入口的 App 直接关掉
if (!spec.chest || !base.chestEntry) delete cfg.chestEntry;

// ③ 看广告打卡：只有上面选了 kuaishouAd 才有
if (!useAd) delete cfg.adGrind;

// ④ 单条视频观看时长（面板可调）
if (spec.watch && spec.watch.length === 2) cfg.watch = spec.watch;

const swipes = parseInt(spec.swipes, 10) || 0;
const argv = [];
if (spec.device) argv.push('--device', spec.device);
argv.push('--swipes', String(swipes));
argv.push('--gap', String(parseFloat(spec.gap) || 30));
if (spec.loop) argv.push('--loop');
argv.push('--box', cfg.chestEntry ? 'on' : 'off');
if (cfg.adGrind) {
  if (spec.ads > 0) argv.push('--ads', String(spec.ads));
  if (spec.watchAd > 0) argv.push('--watch-ad', String(spec.watchAd));
  // 广告 + 任务/刷视频 一起勾：广告跑完接着做后面的，不停下
  if (cfg.tasks || swipes > 0 || cfg.chestEntry) argv.push('--mix');
}

const yn = b => (b ? '开' : '关');
console.log(`[面板] App=${spec.appName}｜设备=${spec.device}｜任务=${yn(cfg.tasks)}｜宝箱=${yn(!!cfg.chestEntry)}`
  + `｜看广告=${yn(!!cfg.adGrind)}${cfg.adGrind ? (spec.ads > 0 ? '(' + spec.ads + '个)' : '(做到满)') : ''}`
  + `｜刷视频=${swipes}条${spec.loop ? '｜循环' : ''}`);

run(cfg, argv).catch(e => {
  console.error('FATAL ' + ((e && e.stack) || e));
  process.exit(1);
});