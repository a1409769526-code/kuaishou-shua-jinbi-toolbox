// sendNotify.js —— 青龙常用通知模块（本地精简实现，兼容 require('./sendNotify')）
// 支持: 企业微信机器人 QYWX_KEY / 企业微信应用 / 钉钉 DD_BOT_TOKEN / 飞书 FSKEY /
//       Telegram TG_BOT_TOKEN+TG_USER_ID / Bark BARK_PUSH / PushPlus PUSH_PLUS_TOKEN /
//       Server酱 PUSH_KEY / Gotify / 钉钉加签 / 以及 CONSOLE 兜底
'use strict';
const https = require('https');
const http = require('http');
const crypto = require('crypto');

function env(name) { return process.env[name] || ''; }

function request(url, options = {}, body = null) {
  return new Promise((resolve) => {
    const lib = url.startsWith('https') ? https : http;
    try {
      const req = lib.request(url, options, (res) => {
        let data = '';
        res.on('data', (c) => (data += c));
        res.on('end', () => resolve(data));
      });
      req.on('error', (e) => resolve('ERROR: ' + e.message));
      if (body) req.write(body);
      req.end();
    } catch (e) { resolve('ERROR: ' + e.message); }
  });
}

async function postJson(url, obj, headers = {}) {
  const body = JSON.stringify(obj);
  return request(url, {
    method: 'POST',
    headers: Object.assign({ 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(body) }, headers),
  }, body);
}

async function postForm(url, obj) {
  const body = Object.keys(obj).map(k => `${encodeURIComponent(k)}=${encodeURIComponent(obj[k])}`).join('&');
  return request(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded', 'Content-Length': Buffer.byteLength(body) },
  }, body);
}

async function get(url) { return request(url, { method: 'GET' }); }

// —— 各通知通道 ——
async function pushPlus(title, content) {
  const token = env('PUSH_PLUS_TOKEN');
  if (!token) return;
  await postJson('https://www.pushplus.plus/send', { token, title, content, template: 'txt' });
}

async function serverChan(title, content) {
  const key = env('PUSH_KEY');
  if (!key) return;
  const url = key.startsWith('sctp')
    ? `https://${key.split('t')[0]}.push.ft07.com/send/${key}.send`
    : `https://sctapi.ftqq.com/${key}.send`;
  await postForm(url, { title, desp: content });
}

async function qywxBot(title, content) {
  const key = env('QYWX_KEY');
  if (!key) return;
  await postJson(`https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=${key}`, {
    msgtype: 'text', text: { content: `${title}\n${content}` },
  });
}

async function qywxApp(title, content) {
  const corpid = env('QYWX_CORPID'), secret = env('QYWX_APPSECRET'), agentid = env('QYWX_AGENTID');
  if (!corpid || !secret || !agentid) return;
  const r = await get(`https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid=${corpid}&corpsecret=${secret}`);
  let token; try { token = JSON.parse(r).access_token; } catch (e) { return; }
  if (!token) return;
  await postJson(`https://qyapi.weixin.qq.com/cgi-bin/message/send?access_token=${token}`, {
    touser: env('QYWX_TOUSER') || '@all', msgtype: 'text', agentid: Number(agentid),
    text: { content: `${title}\n${content}` }, safe: 0,
  });
}

async function dingtalk(title, content) {
  let token = env('DD_BOT_TOKEN');
  if (!token) return;
  if (token.startsWith('http')) token = token.split('access_token=')[1] || token;
  let url = `https://oapi.dingtalk.com/robot/send?access_token=${token}`;
  const secret = env('DD_BOT_SECRET');
  if (secret) {
    const ts = Date.now();
    const sign = crypto.createHmac('sha256', secret).update(`${ts}\n${secret}`).digest('base64');
    url += `&timestamp=${ts}&sign=${encodeURIComponent(sign)}`;
  }
  await postJson(url, { msgtype: 'text', text: { content: `${title}\n${content}` } });
}

async function feishu(title, content) {
  let key = env('FSKEY');
  if (!key) return;
  if (key.startsWith('http')) { await postJson(key, { msg_type: 'text', content: { text: `${title}\n${content}` } }); return; }
  await postJson(`https://open.feishu.cn/open-apis/bot/v2/hook/${key}`, { msg_type: 'text', content: { text: `${title}\n${content}` } });
}

async function telegram(title, content) {
  const token = env('TG_BOT_TOKEN'), chat = env('TG_USER_ID');
  if (!token || !chat) return;
  await postForm(`https://api.telegram.org/bot${token}/sendMessage`, { chat_id: chat, text: `${title}\n${content}` });
}

async function bark(title, content) {
  const push = env('BARK_PUSH');
  if (!push) return;
  const server = env('BARK_SERVER') || 'https://api.day.app';
  const key = push.replace(/^https?:\/\/[^/]+\//, '').replace(/\/$/, '');
  await get(`${server}/${key}/${encodeURIComponent(title)}/${encodeURIComponent(content)}?group=${encodeURIComponent(env('BARK_GROUP') || 'QingLong')}`);
}

async function gotify(title, content) {
  const url = env('GOTIFY_URL'), token = env('GOTIFY_TOKEN');
  if (!url || !token) return;
  await postForm(`${url.replace(/\/$/, '')}/message?token=${token}`, { title, message: content, priority: 8 });
}

async function sendNotify(title, content = '', opts = {}) {
  const channels = [pushPlus, serverChan, qywxBot, qywxApp, dingtalk, feishu, telegram, bark, gotify];
  for (const fn of channels) {
    try { await fn(title, content); } catch (e) { /* 单通道失败不影响其它 */ }
  }
  if (opts.console !== false) {
    console.log('\n———— 通知 ————\n' + title + '\n' + content + '\n————————————');
  }
  return true;
}

module.exports = { sendNotify };
