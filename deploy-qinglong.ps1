# 真·青龙面板（Docker 版）一键部署
# 前提：Windows 已启用「虚拟机平台 / WSL2」（启用后需重启），Docker Desktop 能正常启动
# 用法：powershell -ExecutionPolicy Bypass -File .\deploy-qinglong.ps1

$ErrorActionPreference = 'Continue'
$QlData = 'D:\ql\data'
$Port   = 5700

Write-Host '== 1. 检查 Docker 引擎 ==' -ForegroundColor Cyan
$engine = $null
try { $engine = docker version --format '{{.Server.Version}}' 2>$null } catch {}

if (-not $engine) {
    Write-Host '  Docker 引擎未就绪，尝试拉起 Docker Desktop…' -ForegroundColor Yellow
    if (Test-Path 'C:\Program Files\Docker\Docker\Docker Desktop.exe') {
        Start-Process 'C:\Program Files\Docker\Docker\Docker Desktop.exe'
        for ($i = 0; $i -lt 40; $i++) {
            Start-Sleep -Seconds 5
            try { $engine = docker version --format '{{.Server.Version}}' 2>$null } catch {}
            if ($engine) { break }
        }
    }
}

if (-not $engine) {
    Write-Host @'
  引擎仍不可用。常见原因：Windows「虚拟机平台」未启用（报错 HCS_E_HYPERV_NOT_INSTALLED）。
  以管理员身份执行下面两条，然后重启电脑，再重跑本脚本：
    dism.exe /online /enable-feature /featurename:VirtualMachinePlatform /all /norestart
    dism.exe /online /enable-feature /featurename:Microsoft-Windows-Subsystem-Linux /all /norestart
  重启后执行： wsl --update
'@ -ForegroundColor Red
    exit 1
}
Write-Host "  Docker 引擎版本: $engine" -ForegroundColor Green

Write-Host '== 2. 拉取青龙镜像 whyour/qinglong:latest ==' -ForegroundColor Cyan
docker pull whyour/qinglong:latest

Write-Host '== 3. 创建数据目录并启动容器 ==' -ForegroundColor Cyan
New-Item -ItemType Directory -Force -Path $QlData | Out-Null
docker rm -f qinglong 2>$null | Out-Null
docker run -dit `
    --name qinglong `
    --restart unless-stopped `
    -p ${Port}:5700 `
    -v "${QlData}:/ql/data" `
    -e ENABLE_HITOKOTO=1 `
    whyour/qinglong:latest

Write-Host '== 4. 等待面板就绪 ==' -ForegroundColor Cyan
for ($i = 0; $i -lt 30; $i++) {
    Start-Sleep -Seconds 3
    $code = (docker logs --tail 5 qinglong 2>&1) -join "`n"
    if ($code -match 'listening|启动|5700') { break }
}
docker ps --filter name=qinglong --format '{{.Names}}  {{.Status}}  {{.Ports}}'

Write-Host ''
Write-Host "青龙面板:  http://localhost:$Port" -ForegroundColor Green
Write-Host "数据目录:  $QlData  （scripts/ db/ log/ config/）" -ForegroundColor Green
Write-Host '首次打开用浏览器设置管理员账号密码，然后用 install-ksjs-to-qinglong.ps1 把脚本推进容器。' -ForegroundColor Green
