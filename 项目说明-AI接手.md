# 项目说明 · AI 接手手册（自动刷金币）

> 给接手的 AI/工程师：先读这份，再读 `HANDOFF.md`（完整技术史）和 `交接单.md`（现状快照）。
> 本文回答三件事：**系统怎么运转、想改什么动哪个文件、怎么在真机上验证。**

## ⚠ 开工前必读：两条硬规则（用户 2026-11-27 明确要求，后续 AI 必须自觉执行）

**规则一：动项目之前先存快照，必须能撤回。**
- **已取消启动自动备份（用户嫌多余）**：只有手动 `POST /api/backup` / 面板第 ④ 卡「现在存一份」才写快照。**不要再把启动自动备份加回去。**
- 手动：`POST http://127.0.0.1:<port>/api/backup`，或面板第 ④ 张卡「立即备份」。
- 位置：`E:\项目备份\刷金币工具箱\历史\<yyyy-MM-dd_HHmmss>_<说明>\`，最新一份同时镜像到 `当前\`，保留 30 份。
- 回滚：`POST /api/rollback {name}`，回滚前自动存一份 `_撤回前自动保存`。
- 所以：**任何大改之前先跑一次 backup，改坏了用 rollback 退回**，不要靠手动复制文件夹。

**规则二：每次改完代码，必须同步改 md 文档。**
- 功能改了 → `使用说明-面板版.md` / `使用说明-手机版.md`；
- 架构改了、踩了新坑 → `交接单.md` 追加一段（日期 + 改了什么 + 为什么 + 怎么验证）；
- 目录改了 → `目录说明.md`；
- 这个项目**不允许代码是新的、文档是旧的**。

**目录入口（给用户看的部分）**：`01-电脑-无线USB一键启动\` · `02-电脑-界面面板启动\` · `03-手机APK免电脑\`，每个带 `说明.txt`。

---

## 1. 两套形态，一套业务逻辑

| 形态 | 位置 | 看屏方式 | 控制方式 |
|---|---|---|---|
| **电脑版**（主力） | `core/` + `apps/` + 入口 js | adb 截屏 + Windows OCR（`vision.js`+`ocr-server.ps1`） | 双击 bat / 命令行，adb 驱动手机 |
| **手机版**（免电脑） | `apk-app/`（原生 Java + AccessibilityService，`com.qlks.helper`） | 无障碍直接读控件树（**不 OCR，不认错字**），页面状态机在 App 内 | 手机悬浮窗：开始/暂停/停止 + App 切换 + 4 个功能开关 |

手机版已整合电脑版 7 个脚本的全部功能：
快手全功能（签到/任务/宝箱/看广告/刷视频）、快手看广告打卡 x/20、快手纯刷、
抖音、抖音火山版、美团视频频道、河马全功能（福利中心）、河马纯刷 —— **一个 APK 全包**。（随机点赞功能已按用户要求删除，不要再加回。）

## 2. 电脑版架构（想改行为先认这 5 个文件）

```
入口 js（每个 3 行，只 require('./boot')('key')）
  ks-auto.js   ① 快手全功能        ks-lite.js    ③ 快手纯刷
  ks-ad.js     ⑦ 快手看广告打卡     douyin-auto.js ② 抖音
  meituan-auto.js ④ 美团           hema-auto.js/hema-lite.js ⑤⑥ 河马
        │
boot.js ──→ apps/index.js（唯一写 App 差异的地方：包名/Activity/入口坐标/关键词/节奏）
        │
core/engine.js  主循环：连设备→查包→启动→(美团类进视频频道)→(任务)→刷视频→歇 30s 再来
core/adloop.js  看广告打卡循环（grindAds：打卡页路线=默认；grindRewardVideo=--video 激励视频）
core/ui.js      Bot（tap/dbltap/swipe/see）、classify（11 种页面）、escapeToFeed（三级脱困）、
                handleAd（广告状态机）、DO/BLOCK/PAY 词表
core/adb.js     设备层：USB/无线随机端口/mDNS/配对、pickDevice（多台在线选一台）、hasPkg
multi.js        多台设备并行调度（每台带 --device，互不串台）
```

**页面识别链**（最容易出问题的一层）：
`classify()` 看 OCR 文本特征判 feed/earn/ad/profile/detail/live/perm/danger/...
→ 不是 feed 就 `escapeToFeed()`：有底栏点「首页」→ 没底栏 BACK **一次**验屏 → `am start -f 0x10008000` 清栈。
→ `feedEntry` 类 App（美团）不走脱困，走 `engine.enterVideoChannel()`（全屏找 tab，底栏优先）。

## 3. 常见修改 → 对应位置

| 想改什么 | 动哪里 |
|---|---|
| 加一个新 App | `apps/index.js` 加配置 + 复制一个 3 行入口 js + bat（照 `start-usb-ks.bat` 抄）。引擎不用动 |
| 快手界面文案变了/按钮点不到 | `core/adloop.js` 的 `findCheckinRow/findAdRow/findGo/findPopupGo` 正则；通用按钮加 `core/ui.js` 的 `DO` 表 |
| 新增付费/下载陷阱（绝不能点） | `core/ui.js` 的 `BLOCK` + `core/adloop.js` 的 `PAY/DANGER`（两份都要加，电脑版和手机版同理） |
| 停留/点赞/广告个数/休息时长 | `apps/index.js` 里 `watch/likeRate/adGrind` + 命令行 `--swipes --like --ads --watch-ad --gap` |
| 双击点赞不生效/误暂停 | `core/ui.js` `Bot.dbltap`（必须是**一条 shell 连发两次 tap**，拆开两条会超 300ms 双击窗口 → 变暂停） |
| 页面识别错 | `core/ui.js` `classify()`：feed 判定必须「底栏 + 视频特征」两者都有；单独文案特征加进对应分支 |
| 连不上无线 | `core/adb.js` `ensureDevice()`；或跑 `node wifi-connect.js --ip <手机IP> [--port <端口>] [--code <6位码>]` |
| 多设备行为 | `multi.js`（交互式：脚本×设备配对并行）；单独脚本用 `--device`/环境变量 `QLKS_DEVICE` |
| 手机版行为/新增功能 | `apk-app/src/com/qlks/helper/AutoService.java`（原生 Java 无障碍引擎）；`Cfg.java` 配 App/词表；`MainActivity.java` 界面。**已弃用 AutoX.js**：不再走 autox/打包 APK 那条路 |
| 发成品包 | 更新 `dist/自动刷金币-v6/`（含 node+platform-tools）后压 zip；bat 内容**必须纯 ASCII**（中文 bat 在 GBK cmd 下会碎） |

## 4. 真机环境事实（全部实测，别推翻重测）

| 设备 | serial | 说明 |
|---|---|---|
| 小米13 | `b49e8e20`（USB）1080x2400；无线同机 `192.168.137.6:40757` 左右 | 四个 App 全装；Android 16/HyperOS |
| vivo V2453A | 无线 `192.168.137.189:5555` | 四个 App 全装（含美团）；旧 vivo `10CF981390001NP` 1260x2800 |

- **无线调试端口每次开都随机变**（就是手机「无线调试」页面显示的 `IP:端口`）；`IP:5555` 只有 `adb tcpip 5555` 后存在，重启即失效。
- `adb tcpip` 后 adbd 重启零点几秒，`pm list` 会返回空 → 必须 wait-for-device + sleep 再查包（已修，别回退）。
- Android 16 `uiautomator dump` 恒报 null root node —— 所以电脑版只能靠截图 OCR。
- OCR 会认错字：「已成功领取→已成珈领取」「去看广告→去0广告」「3↔5」「8↔7」→ **一律用模糊正则，别精确匹配**。
- 快手关键坐标（1080x2400）：底栏去赚钱 (745,2338)；红包宝箱 (108,487)；打卡页「去观看」(929,953)（上方 887 是付费「快速通」，绝不能碰）；弹窗绿按钮 (540,2147)。
- 美团真入口 Activity（`cmd package resolve-activity` 实测）：`com.meituan.android.pt.homepage.activity.MainActivity`（**不是** `.activity.MainActivity`，旧的连不上就是因为这个）；「视频」tab 在底栏 (378,2761)@V2453A。
- **广告计数机制（实测）**：打卡「观看广告 x/20」只有看到「已成功领取」的**完整广告**才 +1；15 秒快速弹窗广告和提前关掉的都**不计数**。所以 `adGrind.minWatch=45s`。
- 禁止：连按 BACK（会退出 App）、force-stop（丢广告结算）、点「领取奖励/再看1个」（无限串广告）、点「快速通/跳过今日任务」（付钱）。

## 5. 怎么验证改动（标准流程）

```bash
cd D:\dsh-workspace\ql-ks
C:/Android/platform-tools/adb.exe devices -l          # 确认设备在
node --check core/engine.js core/adloop.js ...         # 语法
node ks-ad.js --device <serial> --ads 2 > logs\verify.txt 2>&1   # 后台跑，读日志
node meituan-auto.js --device <vivo-serial> --swipes 3 ...
node multi.js ks-lite.js=<devA> douyin-auto.js=<devB>  # 多机并行
```

**合格标准（ks-ad 打卡）**：日志出现「走打卡页路线（观看广告 x/20，例片标准」、每个广告
有「去观看→去看看广告→奖励到账/退回打卡页」、进度净增长（完整广告才算）、全程无
「快速通/立即下载/点击下载」字样被点。

**美团合格**：出现「tap 视频频道『视频』」、连续 观看 n/n、60~90s 正常结束、无「脱困」刷屏。

**点赞合格**：出现「双击点赞」且后续无「画面静止」。

并行跑多脚本时注意：每台设备一个进程、`vision.js` 截图文件带 pid（已修），
**同一台手机不要同时跑两个脚本**（会互相抢前台）。

## 6. 已知待办 / 风险

1. ~~`autox/自动刷金币.js` 逻辑照电脑版移植，未实测~~ —— **已作废**：手机版改走原生 Java（`apk-app/`），已在真机连续实测通过（见交接单 v11.x）。
2. 河马「福利中心」的领取按钮可能要看完视频才发奖（推断，未证实）。
3. `ql.js`（青龙 cron 版）还停在 v5 逻辑，未对齐 v6 引擎。
4. 抖音任务中心没深挖（按用户要求设成纯刷）。
5. 长跑过夜稳定性只验证到「休息期保持亮屏」，没跑过整夜。

## 7. 文件地图（去哪找什么）

| 要什么 | 在哪 |
|---|---|
| 双击启动（USB/无线 ×7 App） | `start-usb-*.bat` / `start-wifi-*.bat`；桌面「自动刷金币」文件夹的 .lnk |
| 多台并行 | `多台设备.bat` 或 `node multi.js` |
| 无线配对助手 | `check-wifi.bat` / `node wifi-connect.js --list/--ip/--code` |
| 用户说明 | `使用说明.md` |
| 技术史/事故记录 | `HANDOFF.md`（§0.8 = v6.3）、`交接单.md` |
| 发朋友的成品 | `dist\刷金币工具箱-v9.zip`（含 01/02/03 + APK v11.38），做法见 `打包发给朋友.md` |
| 手机版 APK 工程 + 构建 | `apk-app\`（源码在 `src\com\qlks\helper\`），构建 `apk-app\build.ps1` |
| 运行日志 | `logs/<脚本key>-<时间>.log`；截图 `data/shots/` |

## v9.9 补充（2026-11-28）

- 面板**不再自动备份**：只有 `POST /api/backup`（界面第 4 卡「现在存一份」）才写快照。别再加回启动自动备份。
- 面板「停止」必须靠 `data\proc-<id>.json` 里的 pid + `killAllRuns()` 兜底；改 `startJob/stopJob` 时不要拆掉这两条，否则「停止无效」会复发。
- APK 里凡是"要不要弹权限"、凡是要读系统状态（无障碍/悬浮窗/包是否安装），一律先查再问、并放在后台线程（`probe()`），主线程只做 setText。
- APK 守卫遇到 `com.qlks.helper` 自己是前台时**必须让路**（`UI_FG` 冻结），不要抢回目标 App。

## v11.3 补充（2026-11-29）

- **`doFeed` 不许再有「连续 N 次认不出就 暂停+return」的硬停闸门**（v11.2 审计加的那道 `pauseStreak>=3 → Notifier「请您手动」+ return` 是用户「快手卡页面 / 滑到搜索框不动」的真根因）。认不出页面时的正确处理是：搜索页→点首页退回；自绘视频流读空→当视频停留+上滑；广告/系统/领奖→关窗重试；都退不回→重开 App 继续。**唯一允许停下交人工的情况**只剩「目标 App 彻底打不开」和「用户按停止」。
- 改 Java 端页面逻辑时，要和 Node 端（`core/engine.js` 的 search 软退）行为保持一致，别只改一边（v11.2 就是只改了 Node 没改 Java 才留了这个坑）。
- 版本约定：**APK 走 v11.x**（`apk-app\build.ps1` 出 `dist\qlks-signed.apk`，发布时手动改名 `刷金币助手-v11.38.apk` 并同步进 `03-手机APK免电脑\`）；**面板工具箱走 v9**（`dist\刷金币工具箱-v9.zip`，由 `make-dist.ps1` 重打，内含 03 的 v11.38）。两条版本号独立，文档里别混。

## v11.31 补充（2026-12-01）

- **读屏性能是快手「一开就没反应」的真根因**：vivo 任务页一次全树遍历 8~9 秒，超时后 `lastReadStale=true` 就什么都不点。`NodeUtil.prime()/collect()` 一次遍历缓存 text/rect/id/visible/pkg，屏外不可见子树剪枝，`txt/rect/onScreen/inPkg/id` 全走内存；`nodes()` 超时 12 秒、TTL/新鲜期按耗时自适应。改判页逻辑时不要绕开这些缓存去直接调 `getText()`，会把性能打回原形。
- **广告入口不是底栏「去赚钱」**，是视频流左上角红包 `tk_uge_red_packet` 打开的金币页（行「看广告得金币 / 领福利」）。结算节点：`video_countdown`（倒计时文案）+ `video_countdown_end_icon`（胶囊右端 ×，必须点它，**不能按返回**）；结算后「再看1个 最高领3000金币」点「领取奖励」继续看。直播形态广告（「再看N秒可得」）只等不点。
- **`openApp()` 在目标 App 已在前台时直接 return true**，所以「回首页」要用 `forceHome()`（`Intent` + `FLAG_ACTIVITY_CLEAR_TOP` 到 `com.yxcorp.gifshow.HomeActivity`），否则会卡在金币商城/详情页。
- **每日签到 / 睡前**：按钮不是「去XX」格式（「查看日历」「去睡觉」），必须走 `findExtraButton()` 的行内匹配；20:00 前「20:00后可睡觉」和已完成「已睡觉」都不能点。
- **误点过滤**：图片 base64（`XGc`/`AAAA`/`resource.`）、`点击切换`、`切换性别`、`去查看`、`去兑换` 一律不算任务按钮；「领福利/领金币/立即领取」只在广告阶段处理。
- **红果**：只要绿色「红果免费短剧」`com.phoenix.read`；红色「红果免费漫剧」是 `com.kylin.read`，不要接错。

## v11.4 补充（2026-11-30）

- `nodes()` 会合并所有窗口；`pageTextN()`、关窗与任务选择必须只使用 `NodeUtil.onScreen()` 节点。`lastReadStale=true` 时不得选任务或走坐标兜底，否则后台任务中心会盖住前台视频流。
- 快手“限时邀好友立得现金”遮罩会让背景按钮可读但点击无效，必须先关遮罩。打卡页同时有 40 分钟视频、每日签到、观看广告三行，广告入口必须按同行标题含“广告”选择，绝不点快速通。
- 广告完成要看真实奖励信号，不看 `accepted=true`；到账后显式回 `HomeActivity`，不要 force-stop、连续 BACK 或点“再看1个”。目标 App 的 x/20 可能数分钟后才刷新。
- 图片宝箱只在非 stale、含“任务中心 + 签到7天”且无视频流底栏时使用 `(0.88W,0.94H)`；到账后只关弹窗，不点追加广告。（**v11.32 已放宽**：金币页布局即可盲点，见下。）
- `Row.key` 保存完整行 `norm(row)`，`Row.title` 只用于截断显示；二者不能混用，否则 `done` 永远匹配不到，同一“签到7天”行会重复点击和虚增计数。
- 真机验收必须看外部结果：本次广告 0/20→1/20、签到 0/3→1/3、宝箱余额 1879→1915（+36）、抖音 30/30 且画面不同。抖音本轮未触发未知页/加载页/stale 恢复，不声称这些分支均真机覆盖。
- `adb shell am broadcast` 的内部接收类要写 `com.qlks.helper/.Notifier\$StopReceiver`，让手机 shell 收到字面量 `$`；漏掉反斜杠会变成 `.Notifier`，result=0 但任务未启动。

## v11.32 补充（2026-12-01）

- **购买页是硬禁区**：`Cfg.DANGER` 已含全部购买类词（立即购买/去购买/立即抢购/加入购物车/提交订单/立即支付/确认支付/收货地址/立即打开/立即查看…），`tapNode` 命中即拒（按钮级硬拦）。`Cfg.BUY_MARK` 是页面级强词，`classify()` 判 `P_BUY` 后**整页只按返回，任何按钮都不点**（doFeed/afterTask/fixPage 三处接入）。用户原话：有购买界面的绝对不能乱点。
- **`waitAd` 的 `counted` 标志**：「已成功领取」每条广告只计一次。旧版每轮循环都 `done++`，落到广告落地页（endcard）时虚增到 7 个且退不出去——「看完 7 个广告不动」的根因。结算后按「胶囊 × → 浮层关闭 → 按一次返回」退出。另加 `noAdReads` 暖机：连续 3 次读屏无广告信号才判这条没有广告。
- **任务选择两道闸**：`rewardOf(row)` 解析行内金币数，**< 100 跳过**（解析不到不跳过）；`SIMPLE_TASK` 白名单（喜番/搜索浏览/饭补/补贴/跳转）命中 ROW_SKIP 也放行。简单任务（`lastSimple`）点了之后 `afterTask` 轮询等「领取奖励/开心收下」最多约 100 秒（看喜番一分钟这类要看完才发奖）。
- **宝箱（v11.32 重写 doChest 快手分支）**：图片宝箱判定放宽为「金币页（任务中心/我的金币/看广告得金币）且无视频流底栏」即可盲点 `(0.88W,0.94H)`；到账弹窗走 `closeChestPopup()`（关闭控件→盲点右上×→返回，按返回安全）；冷却弹窗直接关闭跳过；宝箱开了视频走 `waitAd` 结算。
- **「此服务出现故障」= 系统把服务标 crashed**：根因是跑完撤 KeepAlive → vivo 杀进程 → binder 断开。v11.32 起 `stopRun`/`loop finally` **不再停 KeepAlive**（无障碍开着就常驻）；`SecureFix.repairDeep()` 深度重绑（只摘自己这条→等 2 秒→重挂）修复已标 crashed 的服务。实测有效组合：`am force-stop com.qlks.helper` → `settings delete secure enabled_accessibility_services` → 重挂条目 + `accessibility_enabled 1`。
- 参数：`Cfg.watchSec` 已拆成 `watchMin/watchMax`（每条随机）+ `gapSec`（循环休息）。界面④卡三个新输入框；`Notifier` 广播支持 `watchMin/watchMax/gap`（旧 `watch` 兼容为同时设上下界）。

## v11.33 补充（2026-12-02）

- **弹窗统一处理器 `closePopups()`**：`POPUP_CLOSE_MARK` 是弹窗独有结构词（邀好友得大额红包/邀请2个新用户/可提现至微信/明日签到可领/诚邀体验/请选择宝箱奖励/看视频领更多）；**绝不能收裸「立得现金」**（任务中心有「限时邀好友立得现金」任务行）。`POPUP_MARK_SHORT`（限时优惠券/优惠礼包）只在短文本页面生效。**宝箱二选一**勾了广告 → 点「看视频领更多」走 `waitAd()`，不直接返回。遮罩弹窗关法 `closeMaskedPopup()`：×控件 → 盲点实测位（0.92W/0.19H、0.90W/0.21H、0.96W/0.28H）→ 按一次返回；同弹窗磨 4 轮放弃。`doCheckin` 等所有任务子循环都要先走 `closePopups()`，否则按钮被弹窗挡住会重复点。
- **简单任务等待循环绝不按返回**：v11.32 在 `afterTask` 的 `lastSimple` 等待里调了 `dismissOverlay(c,false)`，它找不到关闭按钮就按返回——实测把喜番看剧1分钟的视频连按 4 次返回杀掉（错4 日志 11:07:22~11:07:59）。现改为：广告信号→`waitAd`，确认弹窗→`closePopups()`，其余只等；每轮 `mark("简单任务·等视频看完 k/33")`。
- **`waitAd` 必须刷心跳**：循环内每轮 `mark("看广告·等待结算/倒计时")`，`doAds` 循环顶 `mark("看广告·准备第 N 个")`。旧版等一个广告 45~90 秒不 `mark()`，看门狗 75 秒误判「卡住」重开 App，累计 4 次停掉整轮——「看广告看几个就停」的根因。连续失败容忍放宽到 4。
- **直播**：`LIVE_MARK`（直播中/在线观众/连麦/人气榜/小时榜/送礼物/为主播）命中 ≥2 或含「点击进入直播间」→ `doFeed` 不停留直接划走。
- **`Cfg.AD_STRONG` 删掉裸「再看」「继续观看」**：普通视频/直播字幕命中会判成广告页一直按返回；结算浮层「再看1个」由 `waitAd` 文字分支处理，不依赖此表。
- **装机坑**：手机停在通知面板等非安装页时 `adb install` 会挂住报 `INSTALL_FAILED_ABORTED`——先收通知面板再装；安装确认页「继续安装」在 (630,2621)。

## v11.34 补充（2026-12-02，双机实测）

- **快手版本差异巨大，金币页不是所有版本都有**：华为（Android 10，快手 14.10.x）的红包是 content-desc「领44元红包」，**点它什么都不开**，金币页不存在；广告入口在任务中心自带的「连续刷广告得金币 → 领福利」。新版快手（vivo/小米）的红包是 `tk_uge_red_packet`，点开进金币页。**改金币页/红包相关逻辑时必须双版本验证**。
- **`findRedPacket()` 两种红包都认**：`tk_uge_red_packet`（id/desc）或「红包 + 元/领」的 content-desc（限定左半屏防误配）。
- **`enterCoinPage()` 的 `rpFail`**：红包点了没开金币页最多试 2 次就放弃，`rpFail>=2 且在视频流（FEED_POS>=2）`直接返回 false。旧版连点 10 次空转。失败时会打印当前页文字（前 500 字）供排查。
- **`doAds()` 入口查找顺序**：① 当前页直接 `pickAdEntry()`（华为任务中心自带广告任务行）→ ② 金币页（`enterCoinPage`，只试一次 `triedCoinPage`）→ ③ 任务中心（`enterEarn` + `pickAdEntry`，只试一次 `triedTaskCenter`）。**不要再把「必须先到金币页」写回去**。
- **`ROW_SKIP` 补危险/游戏词**：绑卡 / 掼蛋 / 对局 / 麻将 / 斗地主（小米任务中心实测「绑卡立得」「掼蛋对局」漏网被点）。注意不要收单字「绑」。
- **`waitAd()` 暖机放宽**：5 轮、间隔 1.5 秒（约 15 秒）——小米（Android 16）广告页加载慢，3 轮约 6 秒会误判「没有广告」丢掉整条。
- **`doTasks()` 主循环必须刷 `mark()`**：`mark("做任务 已做 N 项")`——旧版做任务长时间不 mark，看门狗误判（华为实测触发过一次）。
- **`afterTask()` 关窗循环加去重**：同一个关闭按钮点一次没变化就不再点（华为「关闭补贴」被连点 3 次）。
- **双机装机要点**：装完无障碍被重置要重新接；`WRITE_SECURE_SETTINGS` 重装后要重新 `pm grant`；App 进程被杀后广播收不到——先 `am start com.qlks.helper/.MainActivity` 起进程、回桌面后再广播。

## v11.35 补充（2026-12-02）

- **任务白名单最终形态（用户指定，别再放宽）**：`SIMPLE_TASK = {喜番, 跳转}`——只做软件跳转和看喜番。饭补/补贴/搜索浏览已从白名单移除。`pickRow` 里**非白名单任务一律跳过**（日志「非简单任务（只做喜番/跳转），跳过」），不再有「非黑名单且金币≥100 就做」的旧逻辑。
- **金币门槛对所有任务生效**：`reward > 0 && reward < 100` 跳过（简单任务也不豁免）；解析不到金额（reward=0）不跳过。
- **`ROW_SKIP` 去掉了 App 名**（淘宝/支付宝/京东/美团/拼多多/抖音/微信/QQ/搜索）：软件跳转任务的行标题带目标 App 名，拦了就做不了跳转。危险词（邀请/分享/关注/下载/安装/借款/绑卡/游戏/抽奖/PK/对战/团购/带货等）保留。跳转任务的危险按钮由目标 App 内 DANGER 词表 + 守卫兜底。
- **`afterTask` 简单任务等待分两种**：跳转任务（`!onTarget()`）等 4 轮 16 秒让任务计时再 `openApp` 拉回；喜番任务（`onTarget()`）轮询「领取奖励/开心收下」最多约 100 秒。**跳转等待期间绝不按返回**。
- **参数永久保存（`MainActivity`）**：5 个参数 EditText 全加 `TextWatcher`，输入即 `Cfg.save`；`setEdit()` 改为**始终同步**已保存值（原来只填空框，杀进程/重进后参数回退）。实测：广播设 swipes=3 → force-stop → 不带参数重启 → 跑 3 条。
- **抖音直播（`doFeed` + `LIVE_MARK`）**：`LIVE_MARK` 加「直播间/说点什么/主播/人气」。深直播页（命中 ≥2 或含「直播间/说点什么」）→ `backOnce` 退出，`liveEsc` 3 次退不出重开 App；直播预览卡（含「直播中」或「点击进入直播间」）→ 不停留直接划走。华为抖音两轮 16 条零进直播间。
- **Skill 安装**：`E:\agent配置\skills-src` 的 5 个 skill（find-skills/handoff/operator-rules/video-inspect/web-delegate）已全部安装到 `C:\Users\51676\.zcode\skills\`，SKILL.md 与源一致，video-inspect 脚本同步到 E 盘最新版。项目用到时执行（video-inspect 拆视频、handoff 交接、operator-rules 交付自检等）。

## v11.36 补充（2026-12-03）

用户 USB 连小米 13（b49e8e20，1080×2400，Android 16）报「快手开宝箱弹窗卡页面、搜索/喜番/跳转任务做不了」。真机复现后修复，全部改动在 `apk-app/src/com/qlks/helper/AutoService.java`（版本号 78→79 / 11.35→11.36）。

- **任务白名单用户又改了口径**：v11.35 的 `{喜番, 跳转}` 是用户当时的指令，**2026-12-03 用户明确把「搜索」加回**（原话「识别任务做不了比如搜索，看喜番，跳转软件这些，我只需要他们做这些任务」）。现为 `SIMPLE_TASK = {喜番, 跳转, 搜索}`。**不要再擅自收紧或放宽，以用户最新指令为准。**
- **宝箱徽章是拆字节点**：这版快手金币页右下角宝箱是「点击 / 领 / N」三个独立文字节点，没有「点击领N」整词。新 `findChestBadge()` 认单独的「点击」词（限定右下角 + 目标包 + 危险词排除）。**换版本/换账号先 dump 控件树确认徽章结构，别盲改词表。**
- **宝箱导航金币页优先**：`doChest` 快手分支先确认 `earnStrict()`，不在就依次：点底栏「去赚钱」→ 点视频流红包（`tk_uge_red_packet`，这版有，时有时无）→ 全屏子页按一次返回、退不出 `forceHome` 清栈。**别再写回「必须先到视频流找红包」**（这版金币页就是「去赚钱」tab）。
- **宝箱二选一弹窗**：「看视频领更多」选项在这账号上**点不开视频**（实测点完无视频信号）。`closePopups` 点完后最多等 6 秒验证（弹窗消失/广告特征），点不开**自动改点「直接领」**。宝箱结果等待从固定 3 秒改**轮询最多 8 秒**（弹窗渲染要 4~5 秒，3 秒会误判「没信号」把弹窗当残窗关掉、奖励全丢）。
- **喜番任务 = 跳转喜番剧场 App**：「去看剧」打开的是 `com.kwai.theater`（**独立包名，不是快手**），任务看完自动完成、无领奖按钮。`afterTask` 的 `lastXifan` 分支：留在喜番 App 里等（**绝不按返回、绝不拉回快手**，拉回会打断看剧计时），最多约 4 分钟；领奖按钮按**坐标**点（喜番 App 节点不归快手包，`tapNode` 守卫会拒）；结束后 `openApp` 拉回。
- **搜索任务**：搜一次进度 +1（实测 0/100 → 1/100）。`doSearchOnce()`：往搜索框（id 含 `editor` 的 EditText）用 `ACTION_SET_TEXT` 写关键词「搞笑视频」→ 点「搜索」提交 → `forceHome` 清栈回主页（搜索页 BACK 键不稳）。找不到搜索框才退回点热搜词（排除「换一换/历史搜索/任务/进行中」等 UI 词）。
- **任务列表会被滚到底部**：签到/睡前阶段（`dailyExtrasStage`）的滚动会把列表滚到底，主循环从底部开始只能读到底部几行（实测 0 项）。主循环开始前先 `scrollUp()`×3 回顶部；找不到行时往下翻 3 次没进展自动改往上翻（`scrollDir`）。
- **睡前页不是任务页**：睡前页（`KwaiYodaWebViewActivity`）带「领福利/赚金币」会被 `earnStrict()` 误判成任务页 → 睡前页不退回、主循环空转。已用睡前页独有特征词（早睡早起/看广告领睡觉补贴/睡前听小说/无法播放媒体）排除。
- **`CUR`（前台包名）会被本包窗口事件污染**：助手悬浮小窗的「变为非活动」窗口状态事件带本包名，会把 `CUR` 覆盖成 `com.qlks.helper`，`onTarget()` 变假、`tapNode` 守卫连拒（实测搜索页刚打开时连拒 3 次）。`onAccessibilityEvent` 更新 `CUR` 时**排除本包自己的窗口**。
- **广告入口两遍扫描**：`pickAdEntry` 先只认行文字含「广告」的入口（这版金币页「6金币待领取 → 领金币」看视频行排在「看广告得金币 → 领福利」前面，旧版先点到它，开的是普通奖励视频、没有广告特征），找不到才放宽。
- **真机验收**：宝箱自动开、二选一「直接领」真实到账 +112（2437→2549）；任务连做 11 项（京东/闲鱼/菜鸟/淘宝跳转、搜索、签到/睡前）；视频 2/2；无卡顿。注意：**这账号此刻「领福利」打开的是普通照片详情页、没有真实广告**（waitAd 等不到结算信号会空转 4×90 秒），属账号侧广告库存问题，非本次修复范围。
- **MIUI 冻结进程**：助手空闲在后台时 MIUI 会把它冻进 cgroup（`cgroup.freeze=1`），**广播收不到**（系统显示「assuming delivered」但进程没处理）。从 App 界面点「开始运行」（界面在前台即解冻）不受影响；用 adb 广播前先 `am start com.qlks.helper/.MainActivity`。进程被「上滑清理」后无障碍服务会在新进程重启，但广播会丢——先起进程再广播。
## v11.37 补充（2026-12-04）

用户在**华为机**（GLK-AL00，Android 10，快手 14.10.x，1080×2310）上反馈：看喜番一分钟不返回快手、喜番弹窗卡住、签到弹窗被直接关、金币 80 的任务要做、搜索任务有时略过；并要求把「添加领钱助手到桌面」「打开刷视频」两个任务做上（领完删组件）。版本 versionCode 79→80 / 11.36→11.37。**注意：华为的金币页是 RN 页（KwaiRnActivity），页面滑动会跳走、uiautomator dump 常失败，验证靠 App 日志 + 截图。**

- **喜番等待收到 80 秒**：任务就是「看剧1分钟」，80 秒后 `openApp` 拉回快手。**别再改回长时间等待**（用户报的就是「看一分钟了还不回」）。
- **喜番 App 里的弹窗**：`closePopups` 开头有 `!onTarget 就返回` 的门，在喜番剧场 App（`com.kwai.theater`）里永远不动作 → 弹窗卡住。用 `closeXifanPopups()`（找关闭按钮点掉，不按返回、不拉回快手）。**在第三方 App 里处理弹窗都要走这种不带 onTarget 门的关闭函数。**
- **签到弹窗**：`closePopups` 里新增——短文本页面（弹窗）带「立即签到/去签到」按钮的先做签到再关。别在任务页长列表上触发（用 `page.length() < 400` 限定）。
- **金币门槛 80**：`reward > 0 && reward < 80` 跳过。
- **「去添加 / 去打开」放行**：这两个词在 BTN_BAD 里，导致「添加领钱助手到桌面→去添加」「打开刷视频→去打开」永远点不上。pickRow 里对这两词放行，但 `addOpen && !simple` 的行照旧拒。**别把整词从 BTN_BAD 删掉**（其它 App 里的「去打开」仍是危险动作）。
- **SIMPLE_TASK = {喜番, 跳转, 搜索, 刷视频, 领钱助手}**：刷视频=「打开刷视频」行（留在视频流观看，每 3 轮上滑一次，最多约 3 分钟，出现领奖就领）；领钱助手=「添加领钱助手到桌面」行（`doAddLingqianShortcut` → `claimFromLingqianIcon` → `deleteLingqianIcon`）。
- **领钱助手流程**：「去添加」打开桌面 AddItemActivity → 点「添加到桌面」→ 确认框（「添加到主屏幕」）点「添加」→ `performGlobalAction(HOME)` 回桌面 → 找文字含「领钱助手」的图标（多页扫描，`swipeTo(-1)`）→ 点开 → 找「领取/收下」按钮（不按包过滤）→ 领完 → 长按图标（`longPressAt`，零距离长笔画 900ms）→ 找「删除/卸载」按钮点，找不到就拖到顶部（0.05H）删除区。**桌面/launcher 的节点不归目标包，`tapNode` 守卫会拒，一律用 `tapAt` 坐标点。**
- **华为搜索页**：搜索框 id 不叫 editor（RN 页）——识别放宽为「顶部 18% 区域内带文字的节点」。热搜词过滤必须排除 关闭/弹窗/取消/确定/返回 等 UI 词（华为搜索页上混着「关闭弹窗」）。
- **华为金币页导航**：签到/睡前阶段的滚动会把金币页带走（华为上滚一下就跳走）——每滚一次验 `earnStrict`，被带走就停。「去赚钱」点击后轮询 `earnStrict` 最多 8 秒（金币页渲染要 4 秒以上，单等 3 秒会误判「没进去」连按返回把金币页退出去）——三处「去赚钱」点击（`enterCoinPage` / `enterEarn` / `doChest`）都已改。
- **华为悬浮窗权限**：没给的话日志会打「[悬浮窗] 没给悬浮窗权限」，后台拉不起目标 App。`adb shell appops set com.qlks.helper SYSTEM_ALERT_WINDOW allow` 可代给。
- **真机验证（华为）**：任务 9 项全过（全为搜索任务，搜索框写入→提交正常）、宝箱自动开奖励到账并关弹窗。喜番/刷视频/领钱助手三类修复已就位，当前华为任务列表未轮转到这三类行，未做端到端真机验证（逻辑与搜索任务同构，搜索已全链路验证）。

## v11.38 补充（2026-12-04）

用户要求：① 新增「看视频打卡」（和看广告打卡类似：打卡签到→选去观看→滑视频→看完自动结束打卡），加到「要做什么」；② 选其他 App 时，它没有的功能勾选框置灰选不了。版本 versionCode 80→81 / 11.37→11.38。

- **看视频打卡（`Cfg.videoCheckin`，默认关）**：界面「要做什么」新增一行。流程（华为真机探明）：任务中心「连续打卡」行 → 点「去领取」进 365 天打卡页（`KwaiYodaWebViewActivity`，页面有「观看精彩视频（N/6）」+「去观看」+「快速通」）→ 循环点「去观看」看视频，进度 +1，**看完 6 个视频「去观看」按钮消失=打卡完成**，自动收工。主循环接入：`if (running && c.videoCheckin) { doVideoCheckin(c); }`（任务之后、宝箱之前）。
- **打卡行查找要轮询**：任务列表异步渲染，earnStrict 通过时「连续打卡」行可能还没上屏——`doVideoCheckin` 里 `findCheckinEntry()` 带 4 轮轮询。
- **打卡流程的点按用 `tapAt` 坐标，不用 `tapNode`**：`tapNode` 的守卫 `!onTarget()` 在同 Activity 的 fragment 切换（金币页=HomeActivity 的 tab）时 CUR 不更新会误拒（实测「[守卫] 前台已变，先不点」）。doTasks 点任务行本来就是 `tapAt`，这里保持一致。
- **只认精确「去观看」**：打卡页的「快速通」是付费按钮（要付钱跳过），`findInTargetExact({"去观看"})` 精确匹配，绝不碰「快速通/跳过」。
- **置灰（`MainActivity.paintFeatureRow`）**：`Cfg.SUPPORT` 扩为 5 列（tasks/chest/ads/feed/videoCheckin，只有快手支持 videoCheckin）。paintCfg 里对每个功能行：`supported=false` 时 `setEnabled(false)+setClickable(false)+setAlpha(0.4f)`（半透明置灰、点不动），`supported=true` 时按勾选状态正常显示。**改 SUPPORT 矩阵时同步检查置灰逻辑的下标。**
- **顺带修正 `normalizeFeatures()`**：原来对支持的 App 会强制把 tasks/feed 打开（覆盖用户勾选），已删除这两行，只保留「不支持的强制去掉」。
- **Notifier 广播**：`bk` 数组加了 `videoCheckin`，adb 测试可带 `--ez videoCheckin true`。
- **真机验证（华为）**：单独跑视频打卡——进打卡页→点去观看（4/6）→再看一个→按钮消失自动完成 ✓；任务+视频打卡组合——任务 3 项 + 视频打卡完整走完 ✓；置灰界面目视 ✓（抖音：任务/广告/视频打卡置灰，宝箱/刷视频正常）。

## v11.39 补充（2026-12-05，小米13 真机全功能回归）

- **宝箱徽章是图片、无文字节点**：`uiautomator dump` 确认金币页右下「点击领N」徽章不在无障碍节点树里（`text`/`content-desc` 都空），`findChestBadge`/`pickChest` 匹配不到属正常，靠 `doChest` 里 `earnStrict` 确认金币页后盲点 `(0.88W, 0.92H)` 兜底。**别再给盲点兜底加「不含首页/朋友」的条件**——金币页底栏本来就有这俩标签，加了等于永远不兜底（v11.38 及以前就是这么把宝箱搞废的）。
- **跳转任务的购买页硬拦要放行**：`afterTask` 里 `jumpOut = lastSimple && !onTarget()`；购买页 `P_BUY` 硬拦截只在 `!jumpOut` 时生效。跳转任务（打开京东/淘宝等）的目标首页天然有「立即购买」，硬拦会立刻弹回、16 秒跳转计时走不到、奖励丢。`lastSimple` 必须从 `Row.simple` 取，**不能用截断标题重算**（旧 bug 就在这）。
- **看门狗别在正常进展时累 `recovered`**：加 `if (idle < 75) recovered = 0;`；`nap()` 休息期每 5 秒刷一次 `STEP_AT`（只刷时间戳不改步骤文案），否则 `gapSec≥75` 的正常休息会被判成卡死重开 App，4 次停整轮（过夜必现）。
- **`Cfg.load()` 末尾按 SUPPORT 矩阵清零不支持的功能**：旧配置/广播可能塞进不支持的勾选项（界面置灰但实际会跑）。UI 加载、`doStart`、`AutoService.loop` 三条路径都要归一化。
- **MIUI「启动应用」拉起确认弹窗**：属 `com.miui.securitycenter`，跨包，`closePopups`/`tapNode` 的 `onTarget` 门卫都拒处理，且无「取消」按钮。`handleSystemDialog()` 用 `curPkg()` 预筛（前台是目标/助手时不读屏），命中「想要打开」就找「始终允许」（退而求其次「本次允许」）坐标直接 `tapAt()`。注入点：`closePopups` 顶、`afterTask` 顶、跳转计时循环内。
- **ADB 调试备忘**：广播收不到先 `am start -n com.qlks.helper/.MainActivity` 起进程（MIUI 冻后台）；中文日志拉本地用 `Get-Content -Encoding UTF8`；干净测某功能别先拉 MainActivity 占前台，直接发广播让 loop 的 `openApp` 拉起目标。

## v11.40–v11.45 补充（2026-12-05，宝箱看视频领更多到账）

- **宝箱视频两种形态**（`waitAd` 的 `chestVideo` 分支）：①独立激励视频——页文字含「免流量观看中」，倒计时自己走，播完出「领取奖励/开心收下」按钮，只等不点；②视频流刷视频——页文字有 `00:XX` 但无「免流量观看中」，**必须定期 `swipeUp()` 才计时**（每 4 次循环约 6 秒滑一次），到 0 后 `enterEarn()` 回金币页，自动弹「看视频奖励已到账 66 金币」。
- **倒计时正则必须是 `00:\d{2}`**：宝箱视频倒计时分钟恒为 00（00:29→00:00）。用 `\d{1,2}:\d{2}` 会误匹配侧边栏「12:34」、冷却「07:18」等，导致 `sawAd` 恒真、死循环到 deadline。
- **到账弹窗有延迟**：回金币页后不要立刻判失败，原地等几秒（v11.45 最多 ~18s）；`enterEarn` 只调一次，反复调会空转。
- **「做任务一直滑动」是正确行为**：白名单 `SIMPLE_TASK` 只放行喜番/跳转/搜索/刷视频/领钱助手，<80 金币跳过（v11.37 设定）。当前账号任务列表多被过滤，日志里「非简单任务，跳过」「跳过低金币任务」是预期。不要擅自放宽。
- **调试纪律**：验证宝箱视频时**不要密集 `uiautomator dump`**——会和无障碍服务抢资源，干扰视频播放导致倒计时卡住。靠 App 自己的日志「页文字」判断即可。

## v11.46 补充（2026-12-06，小米13 / 快手极速版真机）

用户 USB 连小米 13 报：①做任务慢、有时一直滑；②添加组件任务出现两个弹窗不点就返回；③开宝箱看完视频要回任务点宝箱打开。版本 88→89 / 11.45→11.46。

- **添加组件任务的两个弹窗**：快手自己的「添加到主屏幕」确认框是 `com.kuaishou.nebula` 的节点，按钮 `text="添加"`、`id=btn_add_widget`、bounds `[88,2171][992,2295]`；另一个「恭喜成功添加桌面组件 / 点我再领100金币」是独立底部 sheet。`doAddLingqianShortcut` 现在 7 轮轮询，三种界面都接住，`findAddConfirmBtn` 精确匹配「添加」并限定 y>0.35H，读不到时盲点 `(0.5W,0.93H)` + `(0.76W,0.63H)`。**别再只等 3 秒就 return**——快手极速版的添加页/弹窗加载 4~6 秒，读屏单次 2~5 秒。
- **桌面组件本体不显示「领钱助手」**：组件上写的是「点击领取」，`claimFromLingqianIcon` / `deleteLingqianIcon` 必须同时认「领钱助手 / 点击领取 / 点击领」，否则回桌面永远找不到。
- **宝箱看完视频回点**：`reopenChestAfterVideo()` 是新增入口——`waitAd(c,true)` 返回 0 时回金币页重新点一次宝箱（图片徽章盲点 `0.87W/0.91H`），再等到账。`chestWait` 从 12（~18s）降到 6（~9s），别干等；`handleChestResult` 的视频分支也必须用 `waitAd(c,true)`，否则没有 `00:XX` 识别和上滑计时。
- **做任务空滑检测**：用 `scrollSig()` 去掉数字后做页面签名 + `seenPage` 集合，翻回看过的页立即结束。**不能再只比较原始 `pageTextN()`**：金币数/倒计时一变签名就不同，旧版因此会空翻 8 次再反向 8 次。开局回顶仍要 3 次 `scrollUp`（每次 400ms），少于 3 次会漏掉顶部「添加组件/喜番」行。
- **搜索任务加载等待**：点「去搜索」后搜索页 2~5 秒才出来，`doSearchOnce` 现在等 4 轮（每轮 1.2s），并优先 `isEditable()` 输入框；提交按钮用 `findSearchSubmit()` 选顶部可点击的「搜索」。
- **调试坑（复现）**：MIUI `ProcessSceneCleaner / SwipeUpClean` 会直接杀助手进程（logcat 可见 `Killing ... com.qlks.helper (adj 50): SwipeUpClean`），日志停在启动行、手机在别的 App 上漂。调试前先 `input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard`，`am start com.qlks.helper/.MainActivity` 后再发广播。
- **真机验证**：chest 只跑宝箱：二选一看视频→上滑 4 次→倒计时结束→回金币页→没等到→回点宝箱→到账弹窗出现并关闭 ✓；tasks：搜索写入/提交/完成 ✓，跳转计时拉回 ✓；添加组件弹窗已用 `AddWidgetGuideActivity` 手动复现校准（当日任务行已不在列表，端到端待任务刷新）。
