// _probe.js —— 记录完整请求（method/url/headers/body）与响应
// 用法: node -r ./_probe.js jd_ksjs.js
const fs = require('fs');
const path = require('path');
const http = require('http');
const https = require('https');
const { Readable } = require('stream');

const LOG = path.join(__dirname, '..', 'data', 'net-trace.log');
const MOCK_HOSTS = ['8.141.174.247'];
const MOCK_BODY = process.env.KS_MOCK_BODY || '[]';
let seq = 0;

function stamp() { return new Date().toISOString().slice(11, 23); }
function logLine(s) { try { fs.appendFileSync(LOG, s + '\n', 'utf8'); } catch (e) {} }

function fakeRespond(req, id, statusCode, bodyStr) {
  const res = Readable.from([Buffer.from(bodyStr, 'utf8')]);
  res.statusCode = statusCode; res.statusMessage = 'OK';
  res.headers = { 'content-type': 'application/json;charset=UTF-8' };
  res.rawHeaders = ['content-type', 'application/json;charset=UTF-8'];
  res.httpVersion = '1.1'; res.complete = true;
  setImmediate(() => { try { req.emit('response', res); } catch (e) {} });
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

    const mocked = MOCK_HOSTS.some(h => String(host).startsWith(h));
    const req = orig.apply(this, args);
    let reqBody = '';
    try {
      const ow = req.write.bind(req);
      req.write = function (chunk, ...rest) { try { if (reqBody.length < 3000) reqBody += chunk.toString('utf8'); } catch (e) {} return ow(chunk, ...rest); };
      const oe = req.end.bind(req);
      req.end = function (chunk, ...rest) { try { if (chunk && reqBody.length < 3000) reqBody += chunk.toString('utf8'); } catch (e) {} return oe(chunk, ...rest); };
    } catch (e) {}

    logLine(`[${stamp()}] #${id} >> ${mocked ? 'MOCKED ' : ''}${method} ${scheme}//${host}${String(p).slice(0, 2000)}`);
    if (reqBody) logLine(`[${stamp()}] #${id}    reqBody: ${reqBody.slice(0, 1500)}`);

    if (mocked) { req.on('error', () => {}); fakeRespond(req, id, 200, MOCK_BODY); return req; }

    req.on('response', (res) => {
      let body = '';
      res.on('data', (c) => { if (body.length < 4000) body += c.toString('utf8'); });
      res.on('end', () => {
        logLine(`[${stamp()}] #${id} << ${res.statusCode} ct=${res.headers && res.headers['content-type']}`);
        logLine(`[${stamp()}] #${id}    body: ${body.replace(/\s+/g, ' ').slice(0, 600)}`);
      });
    });
    req.on('error', (e) => logLine(`[${stamp()}] #${id} !! ${e.message}`));
    return req;
  };
}

patch(http, 'http:');
patch(https, 'https:');
logLine(`==== probe loaded ${new Date().toISOString()} ====`);
