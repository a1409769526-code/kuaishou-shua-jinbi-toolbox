// meituan-auto.js —— 美团 视频频道 纯刷
// 用法:
//   node meituan-auto.js --rounds 2 --swipes 12           # 刷 2 轮，每轮 12 条
//   node meituan-auto.js --loop --gap 5                   # 一直挂着，每轮之间歇 5 分钟
//   node meituan-auto.js --device b49e8e20                # 指定 USB 设备
//   node meituan-auto.js --ip 192.168.137.238             # 无线（自动找 mDNS 端口）
//   node meituan-auto.js --dry                            # 干跑，不点屏幕
require('./boot')('meituan');
