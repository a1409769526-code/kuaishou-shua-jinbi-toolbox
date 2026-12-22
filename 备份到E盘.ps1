# 一键备份到 E 盘（覆盖上一次）
# 用法：右键 → 使用 PowerShell 运行，或  powershell -ExecutionPolicy Bypass -File 备份到E盘.ps1
$ErrorActionPreference = 'Continue'
$SRC = 'D:\dsh-workspace\ql-ks'
$DST = 'E:\项目备份\刷金币工具箱\当前'

Write-Host "源目录: $SRC"
Write-Host "备份到: $DST"

# 先删掉上一次的备份（要求：每次自动删旧换新）
if (Test-Path $DST) {
    Write-Host "删除上一次的备份..."
    Remove-Item $DST -Recurse -Force -ErrorAction SilentlyContinue
}

New-Item -ItemType Directory -Path $DST -Force | Out-Null

# 镜像复制，排除大而无用的东西
$XD = @(
  'node_modules', 'apk', 'logs', 'data', 'shots', '_archive',
  '.git', '.mitm', '.mitm-venv', 'chromeprofile', '__pycache__',
  'vframe', 'v2frame', 'v3frame', 'vid',
  'dist\刷金币工具箱-v6', 'dist\自动刷金币-v6'
)
$XF = @('*.zip', '*.png', '*.jpg', '*.mp4', '*.pyc', '*.log', '*.jks')

$args = @($SRC, $DST, '/MIR', '/R:1', '/W:1', '/NFL', '/NDL', '/NJH', '/NJS', '/NP')
$args += '/XD'
$args += $XD | ForEach-Object { Join-Path $SRC $_ }
$args += '/XF'
$args += $XF

& robocopy @args | Out-Null
$code = $LASTEXITCODE

if ($code -lt 8) {
    $mb = [math]::Round((Get-ChildItem $DST -Recurse -File | Measure-Object Length -Sum).Sum / 1MB, 1)
    $n = (Get-ChildItem $DST -Recurse -File).Count
    Write-Host ""
    Write-Host "备份完成：$n 个文件，共 $mb MB" -ForegroundColor Green
    Write-Host "位置：$DST"
    # 单独把最新 APK 放一份到备份根，方便直接发人
    $apk = Get-ChildItem (Join-Path $SRC 'apk-app\dist') -Filter '*.apk' -ErrorAction SilentlyContinue |
           Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($apk) {
        Copy-Item $apk.FullName (Join-Path 'E:\项目备份\刷金币工具箱' $apk.Name) -Force
        Write-Host "最新安装包已另存：E:\项目备份\刷金币工具箱\$($apk.Name)"
    }
} else {
    Write-Host "备份失败，robocopy 退出码 $code" -ForegroundColor Red
}