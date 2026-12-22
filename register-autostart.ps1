# 注册开机自启（当前用户，无需管理员）：登录后隐藏窗口拉起 ql.js daemon
# 用法：powershell -ExecutionPolicy Bypass -File .\register-autostart.ps1
# 取消：powershell -Command "Remove-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' -Name 'QinglongKS'"

$ErrorActionPreference = 'Stop'
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Node = (Get-Command node).Source
$Ql   = Join-Path $Here 'ql.js'
$Vbs  = Join-Path $Here 'start-ks.vbs'

# 1. 生成隐藏窗口启动器
$vbsBody = @"
Set sh = CreateObject("WScript.Shell")
sh.Run """$Node"" ""$Ql"" daemon", 0, False
"@
Set-Content -LiteralPath $Vbs -Value $vbsBody -Encoding ASCII

# 2. 写入 HKCU 自启动
$runKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
Set-ItemProperty -Path $runKey -Name 'QinglongKS' -Value "wscript.exe `"$Vbs`""
Write-Host "已注册自启动: QinglongKS -> wscript.exe `"$Vbs`"" -ForegroundColor Green

# 3. 立即后台启动一次
Start-Process -FilePath 'wscript.exe' -ArgumentList @("`"$Vbs`"") -WindowStyle Hidden
Start-Sleep -Seconds 3

$procs = Get-CimInstance Win32_Process -Filter "Name='node.exe'" |
    Where-Object { $_.CommandLine -like '*ql.js*daemon*' } |
    Select-Object ProcessId, CommandLine
if ($procs) { Write-Host '调度进程已运行：' -ForegroundColor Green; $procs | Format-List }
else { Write-Host '调度进程未启动，请手动执行: node ql.js daemon' -ForegroundColor Yellow }
