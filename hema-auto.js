// hema-auto.js —— 河马剧场 看剧 + 福利中心领金币
// 用法:
//   node hema-auto.js --rounds 2 --swipes 12           # 刷 2 轮，每轮 12 条
//   node hema-auto.js --loop --gap 5                   # 一直挂着，每轮之间歇 5 分钟
//   node hema-auto.js --device b49e8e20                # 指定 USB 设备
//   node hema-auto.js --ip 192.168.137.238             # 无线（自动找 mDNS 端口）
//   node hema-auto.js --dry                            # 干跑，不点屏幕
require('./boot')('hema');
