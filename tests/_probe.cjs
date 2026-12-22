// 一次性有效性探针：把 pages.js 的「未知兜底」临时改成 feed，跑 pages 测试，
// 期望变红（证明测试真能抓到「未知默认 feed」这个被明令禁止的退化），随后从备份还原。
// 用法：node tests/_probe.cjs   （探针不进入常规测试套件，跑完即弃）
'use strict';
const fs = require('fs');
const { execSync } = require('child_process');
const p = 'core/pages.js';
const bak = '_bak-pageid-20261129/pages.probe.bak';
const orig = fs.readFileSync(p, 'utf8');
const needle = "  return R('unknown', {";
if (!orig.includes(needle)) { console.log('NOPATCH: 兜底串未匹配，探针不适用'); process.exit(2); }
const degraded = orig.replace(needle, "  return R('feed', {");
let code = 0;
try {
  fs.writeFileSync(p, degraded);
  try { execSync('node tests/pages.test.js', { stdio: 'ignore', env: { ...process.env, KS_DRY: '1' } }); }
  catch (e) { code = e.status || 1; }
  console.log('degraded-exit=' + code + (code !== 0 ? '  ✓ 测试抓到「未知默认feed」退化' : '  ✗ 测试未抓到退化（无效！）'));
} finally {
  fs.writeFileSync(p, fs.readFileSync(bak));
  let rc = 0;
  try { execSync('node tests/pages.test.js', { stdio: 'ignore', env: { ...process.env, KS_DRY: '1' } }); }
  catch (e) { rc = e.status || 1; }
  console.log('restored-exit=' + rc + (rc === 0 ? '  ✓ 已还原且全绿' : '  ✗ 还原后仍红！'));
  process.exit((code !== 0 && rc === 0) ? 0 : 1);
}
