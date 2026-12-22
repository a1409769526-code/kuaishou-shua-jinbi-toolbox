# 交接单 — 快手极速版自动刷金币

> **状态截至 2026-11-21（v5），本文只作历史依据，不代表当前行为。**
> 当前主线是手机 APK **v11.31（2026-12-01）**，最新交接、根因与真机结论请看 `交接单.md` 的「v11.31 交接」一节和 `README.md`。

> **2026-11-23 v6 重写：先看 §0，再看 `使用说明.md`。下面 v5 部分留作历史依据。**

---

## 0. v6（2026-11-23）：多 App 引擎重写

### 0.1 架构（App 差异全部下沉到配置，引擎不认识任何具体 App）

| 文件 | 作用 |
|---|---|
| `D:\dsh-workspace\ql-ks\core\adb.js` | 设备层。`ensureDevice()` 三路连接：USB / 用户 IP / **mDNS 随机端口**；`hasPkg()` 查包；`readWifiCfg/saveWifiCfg` 记 `data\wifi.json` |
| `D:\dsh-workspace\ql-ks\core\ui.js` | 认页 `classify()` 共 11 类：`feed/earn/ad/profile/detail/live/perm/danger/exitPrompt/blank`；`escapeToFeed()` 三级脱困；`handleAd()` 广告状态机；`pickDo/pickClose/closeX` 按钮选择；`Bot` 点/滑/截图/OCR |
| `D:\dsh-workspace\ql-ks\core\engine.js` | `run(cfg)` 主循环：连接 → 查包 → 启动 → 脱困到 feed → （可选）任务 → 刷视频（含宝箱/点赞）→ 计轮 |
| `D:\dsh-workspace\ql-ks\apps\index.js` | 6 份 App 配置：`kuaishou / kuaishouLite / douyin / meituan / hema / hemaLite` |
| 入口 | `ks-auto.js`(①全功能) `douyin-auto.js`(②) `ks-lite.js`(③) `meituan-auto.js`(④) `hema-auto.js`(⑤) `hema-lite.js`(⑥)，每个 3 行，只 `require('./boot')(key)` |
| 启动器 | `_run.bat`（共享，纯 ASCII）+ `start-{usb,wifi}-{ks,ks-lite,douyin,meituan,hema,hema-lite}.bat`；旧 `start-usb.bat` / `start-wifi.bat` 已改为调用 `_run.bat ks-auto.js` |
| 无线工具 | `wifi-connect.js --list / --ip / --port / --code / --wait`；`check-wifi.bat`（双击版，含配对引导） |
| 桌面入口 | `C:\Users\51676\Desktop\自动刷金币\` 下 14 个快捷方式（6 App × USB/无线 + 无线助手 + 日志文件夹） |
| 说明书 | `D:\dsh-workspace\ql-ks\使用说明.md` |

### 0.2 三件用户报的问题，根因与修法（都有实测）

1. **点进视频退不出来**（「脚本问题.mp4」p29~p40 卡在「烦恼不悃」用户主页 40 秒）：那页**没有底部导航栏**，旧脚本只有"点返回/点首页"两招、又禁 BACK → 死锁。
   修法：`classify()` 把这类页认成 `profile`；脱困三级阶梯 = 有底栏才点「首页」（OCR 底部 12% ≥2 短文本行，否则用 `homeTabRel` 坐标兜底）→ 没底栏才 BACK **且只按一次、按完必须验屏**（画面没变就不再按）→ 最后 `am start` 拉主 Activity。实测 `node test-escape.js`：进用户主页 4.6 秒回到 feed。
2. **无线不插 USB 起不来**：Android 11+ 无线调试是**随机端口**（本机实测 `192.168.137.238:40099`），`IP:5555` 只在 `adb tcpip 5555` 之后存在、重启即失效。修法：`ensureDevice()` 依次试 用户 IP×(port/5555/上次/40099) → 上次端点 → `adb mdns services` 的 `_adb-tls-connect._tcp` → `_adb._tcp` → 只有 pairing 服务时用 `--code` 走 `adb pair`。另外 `--ip` 点名无线时**不再偷偷回落 USB**（真连不上才回落，日志写明）。实测 `node douyin-auto.js --ip 192.168.137.238` 全程无线刷完一轮 33 秒。
3. **按正常流程补齐**：滑动（6~13s/条，河马 8~16s）+ 随机双击点赞（`likeRate`）+ 开宝箱（`openChest`，每 4~7 条触发）+ 看广告（`handleAd` 状态机）+ 签到打卡（`立即打卡/每日签到/一键领取`）+ 任务入口（底栏「去赚钱」或「福利/福利中心」）。

### 0.3 广告规则（用户底线 + 实测补充）

- 「再看1个…最高领N金币」中途弹窗 → 点弹窗自己的 ×（屏幕中上部）。
- 结算完成：顶部「已成功领取N金币」那一行右端 ×（OCR 会认成「已成珈领取」，故用"含 领取+金币 且不含 后可/再看"匹配）。
- 「确认要离开吗？/放弃奖励离开/抓住奖励机会」→ 点**放弃奖励离开**（点"抓住"回到冻住的广告，白等 40 秒）。
- **河马剧场那类「奖励将于15秒后发放 + 我要更快拿奖 + 直接点击并浏览广告详情15秒即可获得奖励」：读秒是死的**（等 18/38 秒文本不变），要拿奖必须点进广告详情 = 下载别人的 App → 按底线点右上 × + 放弃离开。判定：倒计时文本连续 2 次完全相同（`adFrozen>=2`）或 `adRounds>24`。
- `BLOCK` 黑名单含：下载/安装/打开应用/立即打开/充值/购买/开通/借款/申请/绑定/支付/分享/邀请/私信/关注/**更快拿奖/点击下载/第三方应用**。

### 0.4 v6 实测记录（真机 Xiaomi13 `b49e8e20` 1080x2400）

| 场景 | 结果 |
|---|---|
| 抖音极速版纯刷 | logs\test-douyin.txt：3 条 50s，feed 认对，静止帧重试，随机点赞正常 |
| 抖音无线 | logs\test-wifi2.txt：`192.168.137.238:5555`（wifi），2 条 33s |
| 快手全功能 | logs\test-ks6.txt：任务中心 54 行 → 点「领福利」(946,1770) → 子页点「去观看」(929,954) → 回任务中心无可做 → 回首页 → 3 条 + 2 次点赞，84s，结束=feed |
| 河马看剧领币 | logs\test-hema3.txt：赚钱入口(540,2297) → 福利中心 → 提现弹窗(540,1500) → 广告 `ad-giveup` 两步脱身 → 回福利中心 → 收工 → 底栏首页(119,2316) → 3 条，84s |
| 用户主页脱困 | `node test-escape.js`：profile 40 行 → 4.6s 回 feed |
| 美团未安装 | 退出码 3 + 中文提示"手机上没找到美团(视频)（com.sankuai.meituan）" |

### 0.5 v6 已知限制（别当 bug 反复调）

- 河马「福利中心」的「领取」按钮点 2 次没反应会被拉黑 → 该页提前收工（河马要真看视频才发奖，可接受）。
- 快手任务中心里点完「领福利→去观看」后，子页只有 18~35 行且没有可领按钮 → 本轮任务收工回 feed，不会硬耗。
- 美团包名是官方 `com.sankuai.meituan`、`act=.activity.MainActivity`，**未在真机验证**（本机没装）。
- `ql.js`（青龙 cron）仍是 v5 逻辑，未跟 v6 引擎对齐。

---

### 0.6 v6.1 补丁（2026-11-23 晚）

**bug：插上 USB 后第一次跑，所有脚本都误报「手机上没找到 xxx」，退出码 3。**
根因：`ensureDevice()` 在 USB 分支里为了顺手开无线会执行 `adb tcpip 5555`，这会重启手机端 adbd，紧接着 `pm list packages` 拿到空输出 → `hasPkg()` 判成"没装"。
修法（`core\adb.js`）：`tcpip` 后加 `adb wait-for-device` + `sleep 2000`；`hasPkg()` 改成「先确认 devices() 里该 serial 是 device 状态 → `pm list` 空输出/命令失败都重试，最多 3 次 → 只有命令成功且确实没这个包才判 false」。
验证：`start-usb-ks-lite.bat` 走 bat 全链路，连刷 12 条、3 次随机点赞正常；`一键运行.bat 3 a` 同样正常。

**可移植性**：`core\adb.js` 与 `vision.js` 的 ADB 路径改为「本目录 `platform-tools\adb.exe` 优先 → `%ADB_PATH%` → `C:\Android\platform-tools\adb.exe`」，这样整包复制到别人电脑也能跑。

**发布包**：`D:\dsh-workspace\ql-ks\dist\自动刷金币-v6\`（91.9 MB，含 `node\node.exe` 83MB、`platform-tools\`、`node_modules\pngjs`、`core/apps/六个入口/vision.js/ocr-server.ps1/wifi-connect.js`），打包成 `dist\自动刷金币-v6.zip`（35.8 MB）发给别人，解压即用。
- `一键运行.bat`：GBK 编码 + CRLF（写成 LF 会整片报 "is not recognized"）；菜单 1~6 选 App、a/b/c 选 USB/无线/首次配对；内部用 `:RUNJS` 子程序在调 node 前 `chcp 65001`、返回后 `chcp 936`，这样中文菜单和 node 的 UTF-8 输出都不乱码。
- `首次配置.bat`：引导开发者选项/ USB 调试 + `adb devices` 自检。
- `使用前必读.txt`：给对方的三步说明。
- 说明文档：`D:\dsh-workspace\ql-ks\打包发给朋友.md`。

**轮间休息 5 分钟改 30 秒 + 不熄屏**（2026-11-23）：用户实测 5 分钟太长、手机在这段没人操作的时间里会熄屏。
- `core\engine.js`：`parseArgs` 的 `gap` 默认值 `5`（分钟）→ `30`（**秒**，`--gap` 语义随之变成秒）；`_run.bat` 与 `一键运行.bat` 里的 `--loop --gap 5` 全部改成 `--gap 30`。
- 新增 `idleAwake(bot, ms, log)`：分片睡（每片 ≤10s），每片都 `svc power stayon true` + `input keyevent 224`（只唤醒不锁屏），日志打印「下轮还有 Ns（已保持亮屏）」。
- 实测（dist 包，`ks-lite.js --loop --gap 30 --swipes 1`）：一轮 17s → 「歇 30 秒」→ 休息期间按 10s 节奏打唤醒 → 30s 后 `am start` 下一轮；休息中途 `dumpsys power` 取到 `mWakefulness=Awake`。

### 0.7 v6.2（2026-11-24）：第 7 个脚本 `ks-ad.js`「看完广告→退回→再点，直到 20/20」

依据用户给的 `D:\脚本\完成看广告进度的快手脚本案例.mp4`（174s，576x1280）。新文件 `core\adloop.js`（约 520 行）+ 入口 `ks-ad.js` + 配置 `apps\index.js` 里的 `kuaishouAd`。

**例片流程（判读结果）**：打卡页「观看广告（x/20）」→ 点「去观看」→ 弹「今日广告任务 可任选一种方式」→ 点绿色「去看看广告」→ 广告（直播间/游戏下载页/支付宝小程序/激励视频）→ 看完关掉 → 回打卡页进度 +1 → 再点，直到 17/20（例片拍到 17）。

**真机探明的三条路**（B49E8E20，1080x2400）：
1. **激励视频**（最稳）：任务中心「看广告得金币 领福利」(946,1296) → `com.kuaishou.nebula/com.yxcorp.gifshow.ad.neo.video.award.AwardVideoPlayActivity`，「4s后可领取582金币」→ 归零后变「已成功领取582金币」，金币真到账。倒计时没走完点 × 无效、BACK 也无效。
2. **打卡页**：任务中心「连续打卡白拿新款手机 / 去领取」(946,1754) → `com.yxcorp.gifshow.webview.KwaiYodaWebViewActivity`，页面「观看广告（4/20）」+「去观看」(929,953)（它上面叠着付费 badge「快速通」(925,887)，绝不能碰）。
3. **AB 变体**：底栏「去赚钱」(745,2338) 有时打开的是随机列表，**没有**广告/打卡行（只有 萌宠PK/金币翻倍/邀好友/抓鸭/签到7天）。从 feed 点左上角红包宝箱 (108,487) 打开的是 `com.yxcorp.gifshow.growth.activity.GrowthRnActivity`（真·任务中心，52 行），这份稳定含三条任务行。→ `openCenter()` 先用底栏、失败再走宝箱，且**先确认真的在 feed 上**（否则宝箱坐标落在视频区，会点出「金币明细」页，那页顶部写着「金币兑换方式」）。

**本轮修掉的三个真 bug**（都不是"调参"，是逻辑错）：
1. **`flat()` 用错对象**：`core\ui.js` 的 `flat = s => s.text...` 只吃快照，`core\adloop.js` 里却拿它取单行文本（`flat(l)`，行对象字段是 `.t`）→ 全部返回空串，于是**任务行永远找不到**、日志里标签永远是空的。修法：adloop.js 新增 `lf(o)`（`.t` / `.text` / 字符串都吃），把所有行级 `flat(...)` 换成 `lf(...)`。
2. **`am start` 拉不回主页**：`Bot.launch()` 原来只 `am start -n pkg/act`。快手 `HomeActivity` 是单实例，会**把那个深层页原样还给你**（日志表现：`Warning: Activity not started, intent has been delivered to currently running top-most instance`），所以「广告页怎么拉都拉不回来」。修法：`launch()` 与 `adloop.leaveAds()` 都加 `-f 0x10008000`（NEW_TASK|CLEAR_TASK），整个返回栈清掉回主页，不杀进程、奖励不丢。
3. **盲点会点进系统面板**：脱困时盲点底栏坐标，落到系统界面（实测点出「移动数据 中国广电 / 更多设置」面板）后 OCR 只剩 9~14 行、怎么点都没反应。修法：`escapeToFeed()` 每轮开头用 `fgPkg(bot)`（`dumpsys window` 的 mCurrentFocus）确认前台是本 App，不是就先 BACK 关面板 + `launch()` 拉回来。

**另外两处体验修法**：
- `Bot.see()`：OCR 行数 < 8 时先 `input keyevent 224` + `svc power stayon true` 再读一次 —— 长跑时"假卡死"多半是熄屏/黑屏。
- 广告结算弹窗（「再看1个 最高领3000金币 / 领取奖励」）没有可点的 ×，`escapeToFeed` 现在是「同一种 ad 处理两次没变化 → 直接 am start」，不再原地打转。**「领取奖励」绝不能点**（点了直接串下一条广告，无限链）。

**打卡进度 OCR 不稳**（3 认成 5、4 认成 5）：`grindAds` 只在「连续 4 次进度完全没有上涨」时才收工，涨 1 就算过。

**实测**（`logs\test-ksadK.txt`）：`node ks-ad.js --device b49e8e20 --ads 5` 连做 5 个，每次都是 去观看 → 弹窗 → 去看看广告 → 激励视频「已成功领取」→ am start 回主页 → 任务中心 → 打卡页 → 再点；254s 收工，停止原因=跑满 5 个。

**入口**：`start-usb-ks-ad.bat` / `start-wifi-ks-ad.bat`（工作区与 dist 各一份）、桌面 `⑦ 快手-看广告打卡【USB/无线】.lnk`；命令行 `node ks-ad.js --ads 20 [--device SERIAL] [--ip IP]`。

### 0.8 v6.3（2026-11-24 晚）：五项用户反馈的修复（**本轮改的，未经真机验证**）

用户 2026-11-24 的五条反馈与对应改动（全部只改了代码，因为该会话 shell 执行层故障跑不了 adb/node —— 语法靠人工复查，**接手后第一件事就是真机跑一遍**）：

1. **`ks-ad.js` 默认路线改成例片标准（打卡页）**：用户反馈「一直点看广告任务这一栏，不是打卡那个」。根因在 `grindAds()` 的路线选择逻辑：默认优先「看广告得金币」激励视频。改为：默认走打卡页路线（「连续打卡」→ 去领取 → 观看广告 x/20 → 去观看 → 去看看广告 → 退回 → 再点）；`--video` 才强制激励视频；任务列表没有打卡行时自动切激励视频。`--checkin` 参数保留（与默认等价）。
2. **美团卡死**（logs\meituan-auto-2026-11-24T07-4*.log）：美团首页/「我的」页 `classify` 恒判 `detail`（feed 特征是快手/抖音专属），被丢给 `escapeToFeed` 无限打转；且「视频」频道只找顶部 25%。新增 `engine.enterVideoChannel(bot,cfg,log)`：fgPkg 拉回本 App → 全屏找短文本 tab（视频/小视频/短视频，底栏优先）→ 没有就点底栏「首页」重扫，3 轮后明说找不到。`watchFeed` 静止分支对 `cfg.feedEntry` 的 App 改走 `enterVideoChannel` 而不是 `escapeToFeed`；启动落点不对时 `cfg.feedEntry` 的 App 也不走 `escapeToFeed`。meituan 配置补 `homeTabRel: [0.11, 0.96]`。
3. **多设备**：`ensureDevice` 旧版多台在线悄悄 `all.find()` 第一台 → 「插两台 USB 只能刷一台、两个脚本挤同一台」。现在多台在线且没 `--device`/`QLKS_DEVICE` 时弹序号菜单（`core/adb.js` 的 `pickDevice`，TTY 才问，非交互默认第一台并警告）。新文件 `multi.js`：交互式把「脚本 × 设备」配成计划后并行 spawn 子进程（各带 `--device`），日志 `logs\multi-<脚本>-<serial>-<时间>.log`，Ctrl+C 全停；命令行版 `node multi.js ks-ad.js=SERIAL douyin-auto.js=IP:PORT`。入口 `多台设备.bat`（内容纯 ASCII）。无线连不上时的报错增加了「手机无线调试主页面就有 IP:端口」「mDNS 发现了别的设备=IP 变了」两条提示。
4. **点赞双击修复**：`Bot.dbltap` 旧版两条独立 `adb shell input tap`，adb 往返常超 300ms 双击窗口 → 被认成两次单击（快手=暂停、误碰其它 UI，即用户说的「要么暂停要么点到搜索上滑」）。改为单条 shell 命令 `input tap X Y; input tap X Y`（间隔几毫秒）。`engine.watchFeed` 点赞落点从 x 0.25~0.70W/y 0.32~0.60H 收窄到 x 0.30~0.58W/y 0.34~0.55H。
5. **手机免电脑 APK 方案**：新目录 `autox\`：`自动刷金币.js`（AutoX.js 脚本，无障碍读控件而非 OCR；悬浮窗 开始/暂停/继续/停止；快手看广告打卡按例片流程；PAY/DANGER 文字黑名单硬拦）+ `打包成APK步骤.md`（装 AutoX.js → 导入 → 授权无障碍/悬浮窗 → 长按脚本「打包应用」生成独立 APK）。**未验证**：AutoX.js 在 Android 16 (HyperOS) 上无障碍可用性、打包流程版本差异。

**v6.3 真机验证结果（2026-11-24 13:16~13:22，小米13 b49e8e20 + vivo V2453A 无线 192.168.137.189:5555）**：
- ✅ `ks-ad.js` 默认走打卡页路线（日志「走打卡页路线（观看广告 x/20，例片标准」），例片流程全链路通：连续打卡→去领取→打卡页→去观看→弹窗→去看看广告→看完→回打卡页。**进度机制实测**：看到「已成功领取」的完整广告 +1（7→8 实证）；15 秒快速广告（rewardVideo 返回 `inters`）**不计数**——所以 `adGrind.minWatch` 提到 45s、watchAd 增加自动退回检测。
- ✅ 美团（V2453A）：启动 → **找到底栏「视频」tab (378,2761) 并点进**（enterVideoChannel 全屏找 tab 生效）→ 刷 4 条 → 61s 收尾，零死循环。顺手修了两个新发现的 bug：① 美团真入口 Activity 是 `com.meituan.android.pt.homepage.activity.MainActivity`（不是 `.activity.MainActivity`，用 `cmd package resolve-activity` 查的）；② `vision.js` 截图临时文件加进程号前缀（`p<pid>-v*.png`）——旧版多脚本并行时互相覆盖截图，A 的 OCR 会认成 B 的屏幕（串台）。
- ✅ 双机并行已实证（ks-ad USB + meituan 无线同时跑，各自 OCR 正确）。
- ✅ 双击点赞（`ks-lite.js --like 1` 强制点赞 4 条）：4 次「双击点赞」全触发、**零「画面静止」**（旧行为是双击变两次单击 → 视频被点暂停），结束页=feed。
- ⏳ AutoX.js 手机版仍待装机验证。**v2 整合版**（2026-11-24 21:40 重写）：一个脚本=电脑 7 个脚本全部功能
  （快手全功能/打卡x20/纯刷、抖音、美团视频频道、河马全功能/纯刷），悬浮面板=开始暂停+换App+停止+
  4 个功能勾选；**改成了纯同步写法**（旧版用了 async/await —— Rhino 不支持，装机必报错，这个坑记牢）。
  新增 `项目说明-AI接手.md`（接手必读：改什么动哪个文件+真机事实+验证标准）。

---

> 写给接手的新对话。状态截至 2026-11-21 15:02（v5）。
> 只记录有依据的内容。**推测一律标注"【推测】"，没有实测过的不要当事实用。**
> 冲突项集中在 §7。

---

## 1. 现在要做什么 / 最后交什么

**要做什么**

在 Windows 电脑上用 adb 驱动一台安卓手机，自动完成快手极速版（`com.kuaishou.nebula`）的刷金币任务：
开宝箱 → 看广告领奖励 → 一键领取 → 刷视频，循环跑。

**最后交什么**

| 产物 | 路径 | 状态 |
|---|---|---|
| 主脚本（OCR 驱动） | `D:\dsh-workspace\ql-ks\ks-auto.js` | 可用，26034 B |
| 视觉模块 | `D:\dsh-workspace\ql-ks\vision.js` | 可用 |
| 常驻 OCR 服务 | `D:\dsh-workspace\ql-ks\ocr-server.ps1` | 可用 |
| USB 启动器（纯 ASCII bat） | `D:\dsh-workspace\ql-ks\start-usb.bat` | 可用 |
| 无线启动器 | `D:\dsh-workspace\ql-ks\start-wifi.bat` | 可用 |
| 桌面快捷方式 | `C:\Users\51676\Desktop\快手刷金币-USB.lnk`、`快手刷金币-无线.lnk` | 已重建 |
| 说明书 | `D:\dsh-workspace\ql-ks\README.md` | 26759 B，含 v5.3 章节 |
| 青龙同构调度器 | `D:\dsh-workspace\ql-ks\ql.js` | 可用（cron 调度） |
| 调试工具 | `D:\dsh-workspace\ql-ks\dump-lines.js` | 打印当前屏 OCR 全部行 |

**验收标准**：双击桌面快捷方式 → 手机自动开刷 → 一轮内视频全部刷完、金币数字上涨、不下载任何软件、不把 App 退到桌面。

---

## 2. 最新要求 / 已作废的旧要求

### 仍然有效（按优先级）

1. **广告必须走完整流程才领得到金币**（用户原话，m01928）：
   "有个弹窗出来把 × 点了，然后等时间到，然后点左上角领取金币的 × 才可以领取完整金币，不然刷了半天金币不涨"
2. **禁止 force-stop 正在结算的广告**（同上推断 + 用户明确反对杀 App）。
3. **禁止自动下载软件**（m02357）："我发现你还会自动下载软件这个要禁止不能这样"。
4. **任何手机的 USB 连接都要能用**（m01928）：不能写死 serial，不能写死坐标。
5. **跳转页面不许停顿，要能自己识别弹窗并处理**（m02294）："我要智能一点可以识别这些问题然后正常刷视频做任务"。
6. **要自动签到 / 打卡**（承接例1 视频里的「今日打卡待完成」「去签到」）。
7. **刷视频要"像人一样"，最大程度拿金币、不浪费时间**（m01621）。
8. **要有能双击启动的桌面入口**（m01421）。
9. **回答"能不能离开 USB 让手机自己跑"**（m01928，已给方案，未实施）。

### 已作废 / 已放弃

| 旧要求或旧做法 | 作废原因 |
|---|---|
| 跑作者原版 `jd_ksjs.js` 做打卡领奖 | 作者的签名服务器已下线，见 §3 |
| 用青龙面板 Docker 跑 | 本机 Hyper-V 未启用，引擎起不来 |
| 用固定坐标盲点（v2 / v3 那一套 `[902,2133]`、`[580,1617]` 常量） | 换机型全错；还会误点「去看内容」「安装」 |
| 脱困时连按 BACK | 第二下会把 App 退到桌面（实测） |
| 用 `force-stop` 脱困 | 丢广告奖励，用户明确禁止 |
| 依赖精确文案「已成功领取」 | OCR 会认成「已成珈领取」（实测） |
| 在手机上装 mitmproxy 用户 CA 抓包拿 cookie | HyperOS/Android 16 装不上，见 §5 |
| 用 MuMu 模拟器跑快手 | 崩溃，见 §5 |

---

## 3. 已确认的事实（附依据）

### 环境

| 事实 | 依据 |
|---|---|
| 工作目录 `D:\dsh-workspace\ql-ks\` | 产物都在这里 |
| Node 在 `C:\Users\51676\AppData\Local\hermes\node\node.exe` | 实测可执行 |
| adb 在 `C:\Android\platform-tools\adb.exe` | 实测可执行 |
| ffmpeg 在 `C:\Users\51676\AppData\Local\Microsoft\WinGet\Links\ffmpeg.exe` | 实测可执行 |
| shell 是 Windows PowerShell 5.1，`pwsh` 不存在 | 实测 |
| **`.bat` 由 cmd 按 GBK 解析**，写中文会崩 | 实测报错 `'Auto' is not recognized...`；`chcp 65001` 只改输出编码改不了解析 |
| 两个启动器当前非 ASCII 字节数 = 0 | 实测统计 |

### 设备

| 设备 | serial | 状态 |
|---|---|---|
| vivo | `10CF981390001NP` | USB，分辨率 **1260x2800**，缩放比 1.167 |
| Xiaomi 13（fuxi） | `b49e8e20` | USB，分辨率 1080x2400 |
| 无线 | `192.168.137.189:5555` | 已 `adb connect` 成功 |

**两台同时在列表里 → 所有 adb 命令必须带 `-s`，脚本必须带 `--device`，否则报 `more than one device/emulator`。**

### 技术判定（都是实测跑出来的）

| 事实 | 依据 |
|---|---|
| **Windows OCR 可用**，语言含 `zh-Hans-CN`，`MaxImageDimension=10000` | `[Windows.Media.Ocr.OcrEngine]` 加载成功 |
| 每次 `see()`（截屏+OCR）耗时 **780~870ms**，稳定出 23~25 行 | 实测计时 |
| OCR 会给中文插空格（`倒 计 时 结 束`） | dump 输出 |
| OCR 把 `已成功领取290金币` 认成 **`已成珈领取2％金币`** | `dump-lines.js` 实测 |
| 同一临时文件名覆盖写会报 `UNKNOWN: unknown error, open ...`，必须每次换文件名 | 实测 |
| **`am start -n com.kuaishou.nebula/com.yxcorp.gifshow.HomeActivity` 能从应用商店/桌面拉回快手** | 实测：从 vivo 应用商店拉起后看到 `@已成功领取616金币×` |
| **连按两次 BACK 会把 App 退到桌面** | 实测 |
| 按一次 BACK 在应用商店里也会退到桌面 | 实测 |
| `dumpsys activity topResumedActivity` 全程都是 `HomeActivity`，广告/任务中心/首页区分不了 | 实测 |
| 广告页顶部状态条 `已成功领取N金币 ×`，**× 在 OCR 框右边界内约 45~58px 处** | 截图实测：文字框 73~646，× 实际在 586 |
| 广告播放中的「再看N秒可得N金币 + 继续观看」= 提前退出确认，**必须点继续观看**，否则倒计时不动 | 实测：不点的话等 114 秒还是「再看20秒」 |
| 「换一个广告〉」点了当前奖励清零 | 实测 |
| 诱导弹窗「再看1个 最高领3000金币」+「领取奖励」→ 只能点 × | 视频 g06/v5a 实拍 |
| 应用商店落地页 `安装`(576,2317) 与 `取消`(576,2520) 上下只差 200px | dump 实测 |
| 京东落地页命中 `下载/版本/权限/隐私/功能` 5 个危险词；任务中心/广告页/首页命中 0 | 用真实文案验证 |

### 快手 App

| 事实 | 依据 |
|---|---|
| 包名 `com.kuaishou.nebula`，versionName 14.10.20.12063，targetSdk 30 | `dumpsys package` |
| 只有 `arm64-v8a`，无 x86 | APK 解包 |
| `r/b1/at.xml` 的 network_security_config 含 `<certificates src="user"/>` | androguard 解析 AXML |
| 账号 userId `2063694497`，快手号 2063694497，昵称「小浅」 | 网页登录 cookie + 手机 App 一致 |

### 原版脚本（已废弃）

| 事实 | 依据 |
|---|---|
| 首个请求 `GET http://8.141.174.247:2100/ksinvite` → `connect ETIMEDOUT` | `_probe.js` 抓到的 |
| `curl -m 8 http://8.141.174.247:2100/ksinvite` 超时 exit 28 | 实测 |
| 报错 `TypeError: Qutamur is not iterable` 的**根因是签名服务器挂了，不是 cookie 失效** | mock 成 `[]` 后脚本恢复正常 |
| cookie 本身有效：`nebula.kuaishou.com` 三个接口都返回 200 | mock 后实测 |
| 打卡领奖要 sig3 签名，是 JSVMP，本地补不上 | 分析结论 |

### v5.3 实测结果

```
vivo 10CF981390001NP，1260x2800
一轮 206 秒，刷 5/5 视频，零死循环、零自动下载、零退出 App
金币 714 → 898（+184）
```

日志末尾 `本轮耗时 193s` / `=== 结束（206s）`，`v54.err` 为空。

---

## 4. 还没验证的推测

**以下全部【推测】，没有实测支撑，不要当结论用：**

1. 【推测】把脚本迁到 **AutoX.js**（手机端无障碍读控件树）精度会显著高于现在的截图+OCR —— 逻辑上成立，没写过、没测过。
2. 【推测】无线 adb（`tcpip 5555`）能连续跑几小时不自己断 —— 只验证过能连上，没验证过长时间稳定性。
3. 【推测】Termux + Node 方案可行 —— OCR 要换 Tesseract/ML Kit，精度会掉，纯属推断。
4. 【推测】「今日打卡待完成」和「翻倍任务开启」这两类弹窗现在已被正确处理 —— **只从视频里看出它们是卡点，没有在 v5.3 上实测过修复效果**。
5. 【推测】装上用户 CA 后快手会信任它（APK 里 NSC 写了 user，但证书一次都没装上过，所以"装上后能解密"未经证实）。
6. 【推测】其他品牌手机（小米/华为/OPPO）上 `Danger_PAGE` 关键词表够用 —— 只在 vivo 和京东落地页上验证过。
7. 【推测】`领取条×` 用 `框右边界 - 框高×0.75` 在所有分辨率下都对 —— 只在 1260x2800 上验证过。

---

## 5. 试过不行的路 + 原因

| 路线 | 结果 | 原因 |
|---|---|---|
| 跑作者原版 `jd_ksjs.js` 打卡领奖 | 放弃 | 签名服务器 `8.141.174.247:2100` 已下线 |
| 青龙面板 Docker | 放弃 | `HCS_E_HYPERV_NOT_INSTALLED`，「虚拟机平台/WSL2」未启用，启用要管理员 + 重启 |
| 手机装 mitmproxy 用户 CA 抓 cookie | 放弃 | HyperOS/Android 16 把 CA 安装分流到「VPN 和应用用户证书」分支，报「无法将此文件用作 VPN 和应用用户证书」；`InstallCaCertificateWarning` 未 exported；`certinstaller` 无 sdcard 读权限 |
| MuMu 模拟器跑快手 | 放弃 | `houdini: lib/arm64/libshadowhook.so` → `signal 11 (Segmentation fault)`，加固的 inline-hook 在 ARM 转译下必崩 |
| `uiautomator dump` 读控件树 | 放弃 | Android 16 上恒返回 `ERROR: null root node returned by UiTestAutomationBridge` |
| 电脑浏览器登录 nebula.kuaishou.com 拿 cookie | 放弃 | 该域是纯 API 域，`Invoke-WebRequest` 返回 405，没有可登录网页 |
| 用 `force-stop` 脱困 | 禁止 | 丢广告奖励（用户明确反对） |
| 连按 BACK 脱困 | 禁止 | 第二次直接把 App 退到桌面 |
| 点「换一个广告」 | 禁止 | 当前奖励清零 |
| 固定坐标盲点（v2/v3） | 废弃 | 换机型全错；误点「去看内容」「安装」 |
| 用「已成功领取」精确匹配 | 废弃 | OCR 认成「已成珈领取」 |
| `am start` 拉回广告覆盖层 | 无效 | 广告在同 Activity 的 WebView 覆盖层，`am start` 是复用栈顶，拉不出来（**但对应用商店这类独立 Activity 有效**，见 §7 冲突项） |

---

## 6. 下一步最小的一件事

**目标**：在 vivo 那台机器上，确认 v5.3 对「今日打卡待完成」和「翻倍任务开启」这两个弹窗的处理是否真的生效。

**怎么做（最小动作）**

1. 手动把任务中心滚到最上面，触发一次「今日打卡待完成」。
2. 跑 `node dump-lines.js`，把这一屏的 OCR 行记下来。
3. 跑 `node ks-auto.js --rounds 1 --swipes 1`，看日志里这两个弹窗被哪个分支接住。
4. 如果接不住，就往 `DO_RULES` 里补 `立即打卡`/`去签到`/`去看内容`（注意「去看内容」y≈1586，容易和广告按钮撞车，要加 `cy` 约束）。

**合格标准**

- 日志里出现 `tap 「立即打卡」` 或 `tap 「去签到」`，并能正常返回任务中心；
- 整轮结束不出现 `认不出的页面，点「首页」回去` 连续 3 次以上；
- 金币数字上涨。

做到这三条就算这一步合格，再考虑 AutoX.js 迁移。

---

## 7. 冲突项（单独列，别急着下结论）

**冲突 1：`am start` 到底有没有用**

- 一边：实测把快手从 vivo 应用商店 / 桌面拉回前台成功（看到 `@已成功领取616金币×`）。
- 另一边：广告播放页（同 Activity 的 WebView 覆盖层）上 `am start` 只是复用栈顶，拉不出来。
- **现状判断**：对**独立 Activity**（应用商店、桌面）有效，对**同 Activity 内的覆盖层**无效。不是矛盾，是两种情况。但**没有系统验证过哪些页面属于哪一种**。

**冲突 2：`waitRounds` 计数被 danger 分支重置**

- 设计上 `escapeFullScreen(n)` 要 `n>=3` 才 `am start`。
- 实际 danger 分支每次 return 都把 `stuck` 归零，所以永远到不了 `n>=3`，早期版本因此死循环。
- **现状**：已改成 danger 分支 `k=0` 就先 `am start`，绕过了这个计数。计数逻辑没删，残留但不再影响主路径。

**冲突 3：用户在两台手机间来回**

- 早期全部在 Xiaomi 13（1080x2400，serial `b49e8e20`）上调。
- 现在实测在 vivo（1260x2800，serial `10CF981390001NP`）上。
- 老手机上的行为（尤其应用商店页面）和 vivo 不一样。**任何"已验证"都要注明是哪台机器。**

**冲突 4："自动下载软件"是不是本脚本造成的**

- 现象确凿：出现过「应用商店签到」「vivo 应用商店」落地页，`安装`按钮就在 `取消` 上方 200px。
- 但**没有查到脚本下载成功过任何软件的日志**。
- **现状判断**：脚本误点进了应用商店落地页（事实），是否真的点到了「安装」并完成安装（未证实）。当前做法是整页禁点，无论哪种都堵住了。
