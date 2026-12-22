// _hook.js —— 预加载网络探针：记录脚本发出的所有 HTTP(S) 请求与响应体
// 用法: node -r ./_hook.js jd_ksjs.js
const fs = require('fs');
const path = require('path');
const http = require('http');
const https = require('https');

const LOG = path.join(__dirname, '..', 'data', 'net-trace.log');
let seq = 0;

function stamp() { return new Date().toISOString().slice(11, 23); }

function logLine(s) {
  try { fs.appendFileSync(LOG, s + '\n', 'utf8'); } catch (e) {}
}

function patch(mod, scheme) {
  const orig = mod.request;
  mod.request = function (...args) {
    const req = orig.apply(this, args);
    const id = ++seq;
    let host = '', p = '', method = 'GET';
    try {
      const opt = typeof args[0] === 'string' ? new URL(args[0]) : (args[0] || {});
      host = opt.hostname || opt.host || '';
      p = opt.path || opt.pathname || '';
      method = (opt.method || 'GET').toUpperCase();
      if (opt.href) { host = new URL(opt.href).hostname; p = new URL(opt.href).pathname + new URL(opt.href).search; }
    } catch (e) {}
    try {
      const hdrs = (req.getHeaders && req.getHeaders()) || {};
      const ck = hdrs.cookie || hdrs.Cookie || '';
      logLine(`[${stamp()}] #${id} >> ${method} ${scheme}//${host}${String(p).slice(0, 200)}`);
      if (ck) logLine(`[${stamp()}] #${id}    cookie(${ck.length}): ${String(ck).slice(0, 160)}`);
    } catch (e) {}
    req.on('response', (res) => {
      let body = '';
      res.on('data', (c) => { if (body.length < 4000) body += c.toString('utf8'); });
      res.on('end', () => {
        logLine(`[${stamp()}] #${id} << ${res.statusCode} ${res.statusMessage || ''}`);
        logLine(`[${stamp()}] #${id}    body: ${body.replace(/\s+/g, ' ').slice(0, 900)}`);
      });
    });
    req.on('error', (e) => logLine(`[${stamp()}] #${id} !! ${e.message}`));
    return req;
  };
}

patch(http, 'http:');
patch(https, 'https:');
logLine(`==== hook loaded ${new Date().toISOString()} ====`);
