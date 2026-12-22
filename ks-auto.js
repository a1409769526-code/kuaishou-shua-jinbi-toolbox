// ks-auto.js —— 快手极速版 全功能（签到/打卡/宝箱/看广告/任务 刷视频）
// 用法:
//   node ks-auto.js --rounds 2 --swipes 12           # 刷 2 轮，每轮 12 条
//   node ks-auto.js --loop --gap 5                   # 一直挂着，每轮之间歇 5 分钟
//   node ks-auto.js --device b49e8e20                # 指定 USB 设备
//   node ks-auto.js --ip 192.168.137.238             # 无线（自动找 mDNS 端口）
//   node ks-auto.js --dry                            # 干跑，不点屏幕
require('./boot')('kuaishou');
