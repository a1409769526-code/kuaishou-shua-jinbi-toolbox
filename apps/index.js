// apps/*.js —— App 差异全部写在这里：包名、入口坐标、关键词、节奏
// 引擎（core/engine.js）不认识任何具体 App。
'use strict';

module.exports = {
  // ── 快手极速版（全功能：签到/打卡/宝箱/看广告/任务 + 刷视频）─────────
  kuaishou: {
    key: 'ks-auto-v6', version: 'v6',
    name: '快手极速版',
    pkg: 'com.kuaishou.nebula',
    act: 'com.yxcorp.gifshow.HomeActivity',
    tasks: true,
    taskSteps: 26,
    earnEntry: [
      { kind: 'word', words: ['去赚钱', '赚钱'] },        // 底栏第三格
      { kind: 'rel', x: 0.69, y: 0.965 },
    ],
    chestEntry: [0.10, 0.203],                     // 左上角红宝箱
    homeTabRel: [0.098, 0.976],                    // 底栏「首页」兜底坐标
    adCloseRel: [0.86, 0.083],                     // 快手广告右上角 ×
    watch: [6, 13],
  },

  // ── 快手极速版（纯刷视频：不碰任务页，只滑动、不点赞）──────────
  kuaishouLite: {
    key: 'ks-lite', version: 'v6-lite',
    name: '快手极速版(纯刷)',
    pkg: 'com.kuaishou.nebula',
    act: 'com.yxcorp.gifshow.HomeActivity',
    tasks: false,
    earnEntry: [],
    watch: [6, 13],
  },

  // ── 快手极速版（看广告打卡：看完 → 退回 → 再点，直到 20 个广告做完）──
  // 依据 D:\脚本\完成看广告进度的快手脚本案例.mp4
  // 刻意不点「快速通 / 跳过今日任务」（那是要付钱的），也不点任何「下载」。
  kuaishouAd: {
    key: 'ks-ad', version: 'v6-ad',
    name: '快手极速版(看广告打卡)',
    pkg: 'com.kuaishou.nebula',
    act: 'com.yxcorp.gifshow.HomeActivity',
    tasks: false,
    earnEntry: [],
    earnRel: [0.69, 0.974],              // 底栏「去赚钱」
    homeTabRel: [0.098, 0.976],
    chestEntry: [0.10, 0.203],           // 左上角红包宝箱（任务中心备选入口）
    adGrind: { max: 20, minWatch: 45, maxWait: 95 },   // 45s：例片里广告约 50s/条，看太短不记进度（实测 35s 关掉=白看）
    watch: [6, 12],
  },

  // ── 抖音极速版 ────────────────────────────────────────────────
  douyin: {
    key: 'douyin-auto', version: 'v6',
    name: '抖音极速版',
    pkg: 'com.ss.android.ugc.aweme.lite',
    act: 'com.ss.android.ugc.aweme.splash.SplashActivity',
    tasks: false,                                         // 纯刷；要顺手领金币用 --box on
    taskSteps: 20,
    earnEntry: [
      { kind: 'rel', x: 0.68, y: 0.067 },                 // 顶部红色「赚钱」图标
      { kind: 'rel', x: 0.71, y: 0.13 },                  // 右侧浮动红包兜底
    ],
    chestEntry: [0.71, 0.13],                     // 右侧浮动红包
    homeTabRel: [0.11, 0.962],
    adCloseRel: [0.90, 0.075],
    watch: [6, 12],
  },

  // ── 抖音火山版（原火山小视频）──────────────────────────────────
  // 包名 com.ss.android.ugc.live，入口 SplashActivity（真机实测 resolve-activity 拿到的）
  volcano: {
    key: 'volcano-auto', version: 'v7',
    name: '抖音火山版',
    pkg: 'com.ss.android.ugc.live',
    act: 'com.ss.android.ugc.aweme.splash.SplashActivity',
    tasks: false,                                        // 火山版没有成体系的金币任务页，主打刷视频
    earnEntry: [
      { kind: 'word', words: ['赚钱', '来赚钱', '赚金币'] },   // 底栏/顶部「赚钱」
    ],
    chestEntry: [0.94, 0.13],                            // 右侧浮动红包兜底
    homeTabRel: [0.11, 0.962],
    adCloseRel: [0.90, 0.075],
    watch: [6, 12],
  },

  // ── 美团：视频频道纯刷 ────────────────────────────────────────
  // 注意：本机没装美团，包名按官方 com.sankuai.meituan 写；如果实际入口不在
  // 底栏，脚本会自己找带「视频」字样的标签，找不到就停在首页滑动 —— 不会瞎跳。
  meituan: {
    key: 'meituan-auto', version: 'v6.3',
    name: '美团(视频)',
    pkg: 'com.sankuai.meituan',
    // 真入口（实测 V2453A dumpsys）：com.meituan.android.pt.homepage.activity.MainActivity
    act: 'com.meituan.android.pt.homepage.activity.MainActivity',
    tasks: false,
    earnEntry: [],
    feedEntry: { words: ['视频', '小视频', '短视频'] },     // 全屏找视频频道（底栏 tab 优先）
    homeTabRel: [0.11, 0.96],                              // 底栏「首页」兜底坐标
    watch: [5, 10],
  },

  // ── 河马剧场（短剧：推荐/剧场/福利/我的）───────────────────────
  hema: {
    key: 'hema-auto', version: 'v6',
    name: '河马剧场',
    pkg: 'com.dz.hmjc',
    act: 'com.dz.business.splash.refactor.ColdSplashActivity',
    tasks: true,                                          // 福利中心：看小视频领金币/看剧领金币/吃饭领金币
    taskSteps: 16,
    earnEntry: [{ kind: 'word', words: ['福利', '福利中心'] }, { kind: 'rel', x: 0.5, y: 0.957 }],
    homeTabRel: [0.115, 0.967],
    adCloseRel: [0.913, 0.088],
    watch: [8, 16],                                       // 短剧一集看得久一点
  },

  // ── 河马剧场（纯刷）──────────────────────────────────────────
  hemaLite: {
    key: 'hema-lite', version: 'v6-lite',
    name: '河马剧场(纯刷)',
    pkg: 'com.dz.hmjc',
    act: 'com.dz.business.splash.refactor.ColdSplashActivity',
    tasks: false,
    earnEntry: [],
    watch: [8, 16],
  },
};
