// core/pages.js —— 纯页面识别器（零外部依赖，可离线回放测试）
//
// 这是「认页」的唯一真相源。被 core/ui.js 的 classify/classifyEx 调用。
// 设计原则（对着 GLM-5.3 页面识别审计报告 H 节）：
//   1. 返回结构化结果 {state, reason, hits, confidence, stale, actionable, requiresUser}，
//      而不是一个裸字符串——调用方必须知道「为什么是这个判断」和「能不能动」。
//   2. 识别不出来 = 'unknown'，绝不默认 'feed'，也绝不默认 'detail'。
//      （旧版兜底要么当视频刷、要么乱按返回，都是「证据不足仍执行」。）
//   3. 视频流必须有**正向结构信号**才算 feed（底栏 tab + 全屏观看/点击重播/@作者），
//      光靠「读空了」或「有一个词」不能判定 feed。
//   4. 把「读屏失败 / OCR 失败 / 加载中 / 系统弹窗」从 blank/feed 里拆出来，
//      让上层能区分「页面真的长这样」和「我没看清」，前者可操作、后者必须停下重看。
//   5. 广告(AD_HARD)与奖励浮层(REWARD_SOFT)分表：领奖浮层不应当成广告去盲点。
//
// 本模块只负责「这一屏是什么」，不碰任何手势/点击——执行决策在 ui.js/engine.js。
'use strict';

// ── 识别用词表（仅用于「认页」，与 ui.js 的点击词表 DANGER/BLOCK/DO 分离）──────
// FEED_POS：视频流底栏/顶栏那一排结构性 tab，命中越多越像 feed。
const FEED_POS = ['首页', '朋友', '推荐', '精选', '关注', '同城', '发现', '热门', '视频'];
// 视频流独有按钮：这些只出现在全屏视频上。
const FEED_UNIQUE = ['全屏观看', '点击重播', '看下一条', '上滑查看更多'];
// AD_HARD：真正的「插播广告页/盖在视频上的广告浮层」硬特征，正常视频流不会出现。
// 注意：绝不收裸「广告」——视频流角标、以及「浏览广告详情」(领奖陷阱) 都会误命中，
// 这正是审计 D4「广告/奖励混表」的错误。只收明确属于广告关闭/倒计时的词。
const AD_HARD = ['跳过广告', '关闭广告', '跳过此广告', '秒后可关闭', '后可关闭', '换一个广告'];
// REWARD_SOFT：领奖/任务浮层（「再看X秒得金币」之类）。与广告分表，避免把领奖页当广告盲点。
const REWARD_SOFT = [
  '后可领取', '后可领', 's后可领取', '秒后可领取',
  '领晚饭', '领午饭', '领早饭', '领夜宵', '夜宵补贴', '补贴啦', '限时补贴', '领取补贴', '饭补',
  '我要更快拿奖', '更快拿奖', '直接点击并浏览广告详情',
];
// 倒计时类（「再看15秒」「奖励将于15秒后发放」）走正则，见 classify。
const DETAIL_STRONG = [
  '加入购物车', '立即购买', '立即预订', '点击免费看短剧', '店铺首页',
  '提交订单', '立即抢', '商品总价', '支付方式', '找人代付', '加速理赔', '团购优惠',
];
const DETAIL_MARK = ['已选', '规格', '用户评价', '图文详情', '选集', '倍速', '清屏', '全部评论', '条评论', '已售', '月售', '起送'];
// HOME_MARK：「打开就是首页、要自己点进视频」的 App（美团）才用。
const HOME_MARK = ['外卖', '买菜', '超市', '酒店', '民宿', '门票', '看病买药', '我的订单', '全部服务', '扫一扫', '骑行', '火车票', '限时秒杀'];
const LIVE = ['小时榜', '成就馆', 'PK段位', '人气榜排名', '为主播', '直播间公告'];
// DANGER：下载/安装/付费落地页特征。
const DANGER = ['下载', '安装', '版本', '权限', '隐私', '科技有限公司', '应用', '评分', '介绍', '功能', '更新', 'MB'];
// TASK/earn：金币任务页特征词（识别用，不代表要自动做任务）。
const TASK = ['任务中心', '日常任务', '福利中心', '金币余额', '赚金币', '去赚钱', '签到'];
// 系统级弹窗（非 App 内容，应当交人工 / 仅可点「拒绝」，不应当在里面找「领取」按钮）。
const SYS_DIALOG = ['确定要退出', '是否退出', '应用信息', '开发者选项', 'USB 调试', '无线调试', '锁屏', '正在充电', '无 SIM', '关机', '重启'];
// SEARCH_MARK / SEARCH_BOARD：搜索页（落地页/结果页）独有结构词。
// 实机校准（抖音极速版 com.ss.android.ugc.aweme.lite，logs/search1.xml）：搜索落地页含
//   「搜索」框 + 「历史记录」「猜你想搜」+「语音搜索」+「抖音热榜」+「兰州榜/直播榜/团购榜/品牌榜」一排榜。
// 关键：feed 视频里带「相关搜索·xxx」chip，绝不能用子串「搜索」或「相关搜索」判搜索页，
// 必须靠这些落地页独有的整词；单独一个「热榜/榜」也只在搜索页成排出现。
const SEARCH_MARK = ['语音搜索', '猜你想搜', '搜索历史', '历史记录', '清空历史', '抖音热榜', '快手热榜', '热搜榜', '搜索发现', '大家都在搜'];
const SEARCH_BOARD = ['直播榜', '团购榜', '品牌榜', '社会榜', '小说榜', '明星榜', '娱乐榜', '城市榜', '同城榜', '热榜'];

const flat = (s) => ((s && s.text) || (s && s.lines ? s.lines.map(l => l.t).join(' ') : '') || '').replace(/\s/g, '');
const linesOf = (s) => (s && Array.isArray(s.lines)) ? s.lines : [];
const countWords = (f, arr) => { let n = 0; for (const w of arr) if (w && f.indexOf(w) >= 0) n++; return n; };
const firstWord = (f, arr) => { for (const w of arr) if (w && f.indexOf(w) >= 0) return w; return null; };

// 构造一个结构化结果
function R(state, opt) {
  opt = opt || {};
  return {
    state,
    reason: opt.reason || '',
    hits: opt.hits || 0,
    confidence: (typeof opt.confidence === 'number') ? opt.confidence : 0,
    stale: !!opt.stale,
    // actionable: 这一屏的证据是否足以安全地执行页面操作（点/滑）。
    actionable: opt.actionable !== undefined ? !!opt.actionable : true,
    // requiresUser: 需要暂停并把屏幕交给用户手动处理（未知/系统弹窗/失败/广告/任务/领奖）。
    requiresUser: !!opt.requiresUser,
  };
}

/**
 * 识别一屏。
 * @param s        vision.see() 的结果：{ok, lines, text, error, shot}
 * @param opts     { H, W, homeApp(是否「打开是首页」型 App，美团=true),
 *                   prev(上一屏 state), prevAgeMs(距上次判定毫秒), stale(是否复用了旧画面) }
 * @returns 结构化结果
 */
function classify(s, opts) {
  opts = opts || {};
  const H = opts.H || 2400;
  const stale = !!opts.stale;
  const lines = linesOf(s);
  const f = flat(s);
  const ok = s && s.ok !== false;

  // ── 读屏/识别失败：与「页面真的是空白」严格区分 ────────────────
  // vision.see() 已经带了 error 字段，旧 classify 丢掉了它，这里消费。
  if (!ok && s && s.error) {
    if (/ocr/i.test(s.error)) return R('ocr_fail', { reason: 'OCR 失败:' + s.error, actionable: false, requiresUser: true, confidence: 0, stale });
    return R('net_error', { reason: '截图/读屏失败:' + s.error, actionable: false, requiresUser: true, confidence: 0, stale });
  }

  // ── 空屏：读不到任何文字 ──────────────────────────────────────
  // 旧版：上屏是 feed 就维持 feed（误判活动页/过渡帧），否则 blank。
  // 新版：绝不维持 feed。空屏 = loading（画面切换中，应等待重看）；
  //       loading 太久（>阈值仍空）= unknown（交给重读/暂停），永不落到 feed。
  if (!lines.length) {
    if (stale) return R('unknown', { reason: '读屏超时且复用了旧画面', actionable: false, requiresUser: true, stale: true });
    return R('loading', { reason: '读屏为空（加载中/切换中），不判定为视频流', actionable: false, confidence: 0.2 });
  }

  // ── 退出确认提示（「再按一次返回键退出」）────────────────────
  if (/再按一次返回键退出|再按一次.*退出/.test(f)) return R('exitPrompt', { reason: '命中「再按一次退出」', confidence: 0.9 });

  // ── 系统权限框 ────────────────────────────────────────────────
  const isBtnLine = (l) => /^(拒绝|允许|始终允许|仅在使用中允许)$/.test(String(l.t || '').replace(/\s/g, ''));
  if (/是否允许|允许.*发送通知|要允许.*吗/.test(f) && /拒绝|允许|始终允许/.test(f) && lines.some(isBtnLine))
    return R('perm', { reason: '系统权限框', confidence: 0.85 });

  // ── 系统级弹窗 / 桌面 / 非本 App 画面（应当交人工，不应当在里面找按钮）──
  const sysHit = firstWord(f, SYS_DIALOG);
  if (sysHit) return R('system_dialog', { reason: '系统弹窗「' + sysHit + '」', hits: 1, confidence: 0.6, requiresUser: true });

  // ── 直播间 ────────────────────────────────────────────────────
  const liveHits = countWords(f, LIVE);
  if (liveHits >= 1) return R('live', { reason: '直播词×' + liveHits, hits: liveHits, confidence: 0.7 });

  // ── 倒计时领奖/广告（正则优先，结构强）──────────────────────────
  const countdown = /(再看|继续观看)\s*\d+\s*秒|后可领取|后可领|\d+\s*[sS]\s*后可|广告\s*\d+\/\d+|奖励将于\d+秒|观看满\d+秒/.test(f);
  const leaveConfirm = /确认要离开吗|放弃奖励离开|我要更快拿奖|直接点击并浏览广告详情/.test(f);

  // ── 下载/安装落地页（危险）──────────────────────────────────────
  const dangerHits = countWords(f, DANGER);
  if (dangerHits >= 3) return R('danger', { reason: '危险落地词×' + dangerHits, hits: dangerHits, confidence: 0.7, requiresUser: true });

  // ── 金币任务页 / 活动页 ────────────────────────────────────────
  // 必须在广告之前判（任务页满是「领取/广告」词，否则会误判成广告页来回点）。
  const taskHits = countWords(f, TASK);
  const isTaskPage = taskHits >= 2 || (f.includes('任务中心') ) || (f.includes('赚金币') && f.includes('任务')) ||
    (f.includes('金币余额') && f.includes('签到'));
  if (isTaskPage) return R('task', { reason: '金币任务/活动页词×' + taskHits, hits: taskHits, confidence: Math.min(0.5 + taskHits * 0.15, 0.9), requiresUser: true });

  // ── 广告 / 领奖浮层（盖在最上层，先于首页/详情判）────────────────
  const adHard = firstWord(f, AD_HARD);
  const rewardSoft = firstWord(f, REWARD_SOFT);
  const adByCount = /\d+\s*[sS]\s*后可|再看\s*\d+\s*秒|\d+\s*秒后/.test(f);
  if (countdown || leaveConfirm || adByCount || adHard || rewardSoft) {
    // 区分「硬广告」与「奖励浮层」：有 AD_HARD/倒计时 → ad；只有领奖词 → reward
    const isHard = adByCount || countdown || adHard;
    if (isHard) return R('ad', { reason: '广告硬信号「' + (adHard || '倒计时') + '」', hits: 1, confidence: 0.8, requiresUser: true });
    return R('reward', { reason: '领奖浮层「' + rewardSoft + '」', hits: 1, confidence: 0.6, requiresUser: true });
  }

  // ── 用户主页 ──────────────────────────────────────────────────
  const profile = (f.includes('粉丝') && (f.includes('作品') || f.includes('获赞'))) ||
    f.includes('快手号') || f.includes('抖音号') ||
    (f.includes('已关注') && (f.includes('粉丝') || f.includes('私信')));
  if (profile) return R('profile', { reason: '个人主页结构', confidence: 0.7 });

  // ── 邀请/口令/分享内页（无底栏，BACK 一次可回）──────────────────
  if (/邀请.*好友|必得金币.*邀请|粘贴给好友|复制口令|邀.*好友必得|分享到微信/.test(f))
    return R('detail', { reason: '邀请/口令内页', confidence: 0.6 });

  // ── 搜索页（落地页/结果页）：上滑或点搜索框进入，BACK 即回 feed ──
  // 实机复现「上滑到搜索框一直卡页面然后就不动了」的根因页：旧版这里落 unknown（交人工/停整轮），
  // 新版认成可恢复导航页 search（actionable、不需人工），由 engine 直接 BACK 回 feed 继续刷。
  const searchMark = countWords(f, SEARCH_MARK);
  const boardHits = countWords(f, SEARCH_BOARD);
  if (searchMark >= 1 || boardHits >= 2) {
    return R('search', {
      reason: '搜索页结构（落地标记×' + searchMark + '/榜单×' + boardHits + '）',
      hits: searchMark + boardHits,
      confidence: Math.min(0.6 + searchMark * 0.1 + boardHits * 0.05, 0.85),
      actionable: true, requiresUser: false,
    });
  }

  // ── 首页（仅「打开是首页」型 App 用 HOME_MARK）─────────────────
  const homeHits = countWords(f, HOME_MARK);
  if (opts.homeApp && homeHits >= 2) return R('home', { reason: '首页词×' + homeHits, hits: homeHits, confidence: Math.min(0.5 + homeHits * 0.12, 0.85) });

  // ── 视频流：必须命中**正向结构信号** ───────────────────────────
  const navY = H * 0.90;
  const navHits = lines.filter(l => l.cy > navY && String(l.t || '').replace(/\s/g, '').length <= 4).length;
  const feedUnique = firstWord(f, FEED_UNIQUE);
  const feedPos = countWords(f, FEED_POS);
  const hasAuthor = lines.some(l => /^[@＠]/.test(String(l.t || '').replace(/\s/g, '')));

  // 全屏独有按钮（全屏观看/点击重播）= 强 feed 信号，单独即可判定
  if (feedUnique) return R('feed', { reason: '视频流独有「' + feedUnique + '」', hits: 1, confidence: 0.85 });
  // 底栏 tab 命中 ≥2 + feed 正向词 ≥1 或 @作者 → feed
  if (navHits >= 2 && (feedPos >= 1 || hasAuthor))
    return R('feed', { reason: '底栏×' + navHits + '+正向词×' + feedPos, hits: navHits + feedPos, confidence: 0.7 });
  if (hasAuthor && feedPos >= 1) return R('feed', { reason: '@作者+tab', hits: feedPos + 1, confidence: 0.65 });

  // ── 详情页（商品/短剧）─────────────────────────────────────────
  const dStrong = firstWord(f, DETAIL_STRONG);
  const dMark = countWords(f, DETAIL_MARK);
  if (dStrong) return R('detail', { reason: '详情强词「' + dStrong + '」', hits: 1, confidence: 0.8 });
  if (dMark >= 2) return R('detail', { reason: '详情弱词×' + dMark, hits: dMark, confidence: 0.55 });

  // ── 兜底：没有「正向 feed 信号」也没有任何已知的详情/广告/任务结构 ──
  // 旧版这里返回 'detail'（→ 盲按一次 BACK）。
  // 新版返回 'unknown'：这一屏证据不足，不得当作视频、不得自动盲操作，交上层重看/暂停。
  return R('unknown', {
    reason: '无正向结构信号，证据不足（' + f.slice(0, 40) + '…）',
    confidence: 0.1, actionable: false, requiresUser: true, stale,
  });
}

// 旧版（ui.js classify）输出的字符串集合——用于「向后兼容映射」。
// 新识别器若给出旧引擎不认识的 state，映射到最近的安全 legacy 串，保证 Phase A 不改变运行时行为。
const LEGACY_MAP = {
  feed: 'feed', home: 'detail', task: 'earn', ad: 'ad', reward: 'ad', detail: 'detail',
  live: 'live', danger: 'danger', profile: 'profile', perm: 'perm', exitPrompt: 'exitPrompt',
  loading: 'blank', blank: 'blank', ocr_fail: 'blank', net_error: 'blank',
  system_dialog: 'detail', unknown: 'detail', search: 'detail',
};
function toLegacy(state) { return LEGACY_MAP[state] || 'detail'; }

module.exports = {
  classify, toLegacy, R,
  TABLES: { FEED_POS, FEED_UNIQUE, AD_HARD, REWARD_SOFT, DETAIL_STRONG, DETAIL_MARK, HOME_MARK, LIVE, DANGER, TASK, SYS_DIALOG, SEARCH_MARK, SEARCH_BOARD },
};
