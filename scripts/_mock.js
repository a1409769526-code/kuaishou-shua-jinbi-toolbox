// _mock.js —— 预加载：记录网络 + 拦截作者已失效的授权服务器 8.141.174.247:2100
// 用法: node -r ./_mock.js jd_ksjs.js
// 环境变量:
//   KS_MOCK_BODY  拦截时返回的响应体（默认 "{}"）
//   KS_MOCK_STATUS 状态码（默认 200）
const fs = require('fs');
const path = require('path');
const http = require('http');
const https = require('https');
const { Readable } = require('stream');

const LOG = path.join(__dirname, '..', 'data', 'net-trace.log');
const MOCK_HOSTS = ['8.141.174.247'];
const MOCK_BODY = process.env.KS_MOCK_BODY || '{}';
const MOCK_STATUS = parseInt(process.env.KS_MOCK_STATUS || '200', 10);
let seq = 0;

function stamp() { return new Date().toISOString().slice(11, 23); }
function logLine(s) { try { fs.appendFileSync(LOG, s + '\n', 'utf8'); } catch (e) {} }

function fakeRespond(req, id, statusCode, bodyStr) {
  const res = Readable.from([Buffer.from(bodyStr, 'utf8')]);
  res.statusCode = statusCode;
  res.statusMessage = 'OK';
  res.headers = { 'content-type': 'application/json;charset=UTF-8', 'content-length': String(Buffer.byteLength(bodyStr)) };
  res.rawHeaders = ['content-type', 'application/json;charset=UTF-8'];
  res.httpVersion = '1.1';
  res.complete = true;
  setImmediate(() => {
    try { req.emit('response', res); } catch (e) { logLine(`#${id} fake emit err ${e.message}`); }
  });
}

function patch(mod, scheme) {
  const orig = mod.request;
  mod.request = function (...args) {
    const id = ++seq;
    let host = '', p = '', method = 'GET';
    try {
      const a0 = args[0];
      if (typeof a0 === 'string') { const u = new URL(a0); host = u.hostname; p = u.pathname + u.search; }
      else { host = a0.hostname || a0.host || ''; p = a0.path || ''; method = (a0.method || 'GET').toUpperCase(); }
    } catch (e) {}

    if (MOCK_HOSTS.some(h => host === h || String(host).startsWith(h))) {
      logLine(`[${stamp()}] #${id} >> MOCKED ${scheme}//${host}${p} -> ${MOCK_STATUS} ${MOCK_BODY.slice(0, 120)}`);
      const req = orig.apply(this, args);
      req.on('error', () => {});
      fakeRespond(req, id, MOCK_STATUS, MOCK_BODY);
      return req;
    }

    const req = orig.apply(this, args);
    try {
      const hdrs = (req.getHeaders && req.getHeaders()) || {};
      const ck = hdrs.cookie || '';
      logLine(`[${stamp()}] #${id} >> ${method} ${scheme}//${host}${String(p).slice(0, 2000)}`);
      if (ck) logLine(`[${stamp()}] #${id}    cookie(${ck.length})`);
    } catch (e) {}
    req.on('response', (res) => {
      let body = '';
      res.on('data', (c) => { if (body.length < 4000) body += c.toString('utf8'); });
      res.on('end', () => {
        logLine(`[${stamp()}] #${id} << ${res.statusCode}`);
        logLine(`[${stamp()}] #${id}    body: ${body.replace(/\s+/g, ' ').slice(0, 700)}`);
      });
    });
    req.on('error', (e) => logLine(`[${stamp()}] #${id} !! ${e.message}`));
    return req;
  };
}

patch(http, 'http:');
patch(https, 'https:');
logLine(`==== mock hook loaded ${new Date().toISOString()} body=${MOCK_BODY.slice(0,60)} ====`);
