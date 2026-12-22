// douyin-auto.js —— 抖音极速版 刷视频 + 顺手领金币
// 用法:
//   node douyin-auto.js --rounds 2 --swipes 12           # 刷 2 轮，每轮 12 条
//   node douyin-auto.js --loop --gap 5                   # 一直挂着，每轮之间歇 5 分钟
//   node douyin-auto.js --device b49e8e20                # 指定 USB 设备
//   node douyin-auto.js --ip 192.168.137.238             # 无线（自动找 mDNS 端口）
//   node douyin-auto.js --dry                            # 干跑，不点屏幕
require('./boot')('douyin');
