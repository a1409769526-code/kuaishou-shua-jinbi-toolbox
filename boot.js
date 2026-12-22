// boot.js —— 五个入口共用：取 App 配置，交给引擎
'use strict';
const { run } = require('./core/engine');
module.exports = function boot(key) {
  const cfg = require('./apps')[key];
  if (!cfg) { console.error('未知 App: ' + key); process.exit(2); }
  run(cfg).catch(e => { console.error('FATAL ' + ((e && e.stack) || e)); process.exit(1); });
};
