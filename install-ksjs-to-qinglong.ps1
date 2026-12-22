# 把快手极速版脚本装进已运行的青龙容器（Docker 版）
# 前提：deploy-qinglong.ps1 已经跑通，容器名 qinglong 在运行
# 用法：powershell -ExecutionPolicy Bypass -File .\install-ksjs-to-qinglong.ps1

$ErrorActionPreference = 'Stop'
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Container = 'qinglong'
$QlData = 'D:\ql\data'

Write-Host '== 1. 拷贝脚本 ==' -ForegroundColor Cyan
New-Item -ItemType Directory -Force -Path "$QlData\scripts" | Out-Null
Copy-Item "$Here\scripts\jd_ksjs.js"      "$QlData\scripts\jd_ksjs.js"      -Force
Copy-Item "$Here\scripts\sendNotify.js"  "$QlData\scripts\sendNotify.js"  -Force
Get-ChildItem "$QlData\scripts" | Select-Object Name, Length

Write-Host '== 2. 容器内安装依赖（qs / axios / crypto-js / tough-cookie / request / md5）==' -ForegroundColor Cyan
docker exec $Container sh -c "cd /ql/scripts && npm install qs axios crypto-js tough-cookie request md5 --no-audit --no-fund 2>&1 | tail -5"

Write-Host '== 3. 写入环境变量 KSJS_COOKIE（占位，待替换）==' -ForegroundColor Cyan
docker exec $Container sh -c 'grep -q "^KSJS_COOKIE=" /ql/data/db/env.db 2>/dev/null || true'
Write-Host '  变量请在面板「环境变量」页手动新增：名称 KSJS_COOKIE，值=抓包得到的完整 cookie' -ForegroundColor Yellow
Write-Host '  多账号：同名变量建多条（每条一个账号的 cookie）' -ForegroundColor Yellow

Write-Host '== 4. 定时任务建议 ==' -ForegroundColor Cyan
Write-Host '  面板「定时任务」新增：名称 快手极速版 / 命令 task jd_ksjs.js / 定时 5 * * * *' -ForegroundColor Yellow

Write-Host ''
Write-Host '完成。面板地址 http://localhost:5700' -ForegroundColor Green
