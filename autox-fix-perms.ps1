# ============================================================
#  AutoX.js 权限一键修复（USB 连手机，跑一次就行）
#  解决这三个症状：
#    1) 弹「需要通知权限 / 高版本系统需要通知权Toast才能正常显示」  -> 通知权限
#    2) 悬浮面板不出现 / 报悬浮窗错误                              -> 悬浮窗权限
#    3) 点▶没反应、卡在 auto.waitFor()、auto.js还跳去无障碍设置页   -> 无障碍服务
#
#  用法：手机用 USB 连上（开发者选项 -> USB调试 打开），然后
#        pwsh -File D:\dsh-workspace\ql-ks\autox-fix-perms.ps1
#  说明：无障碍那一项走 settings put，重启手机后个别系统会掉，
#        再跑一次本脚本即可（比手动进设置里点快）。
# ============================================================

$ErrorActionPreference = 'Stop'
$adb = 'C:\Android\platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }

$pkg = 'org.autojs.autoxjs.v6'
$svc = "$pkg/com.stardust.autojs.core.accessibility.AccessibilityService"

Write-Host '== 1. 检查设备 ==' -ForegroundColor Cyan
$devs = & $adb devices
$devs | ForEach-Object { Write-Host "  $_" }
if (($devs | Select-String 'device$').Count -eq 0) {
  Write-Host '  没有已授权的设备。手机弹「允许USB调试」要点允许。' -ForegroundColor Red
  exit 1
}

Write-Host '== 2. 通知权限（Android 13+ 的 toast 必须要）==' -ForegroundColor Cyan
& $adb shell pm grant $pkg android.permission.POST_NOTIFICATIONS
Write-Host '  granted POST_NOTIFICATIONS'

Write-Host '== 3. 悬浮窗权限 ==' -ForegroundColor Cyan
& $adb shell appops set $pkg SYSTEM_ALERT_WINDOW allow
& $adb shell cmd appops get $pkg SYSTEM_ALERT_WINDOW

Write-Host '== 4. 无障碍服务（先关再开，清掉 crashed 状态）==' -ForegroundColor Cyan
& $adb shell settings put secure enabled_accessibility_services 'null'
Start-Sleep -Milliseconds 800
& $adb shell settings put secure enabled_accessibility_services $svc
& $adb shell settings put secure accessibility_enabled 1
Start-Sleep -Seconds 4

Write-Host '== 5. 验证 ==' -ForegroundColor Cyan
$acc = & $adb shell dumpsys accessibility
$bound = ($acc | Select-String 'Bound services:\{Service\[label=Autox').Count -gt 0
$grant = & $adb shell dumpsys package $pkg | Select-String 'POST_NOTIFICATIONS: granted=true'
$over  = & $adb shell cmd appops get $pkg SYSTEM_ALERT_WINDOW
Write-Host ("  无障碍已连接 = {0}" -f $bound)
Write-Host ("  通知权限已给 = {0}" -f [bool]$grant)
Write-Host ("  悬浮窗        = {0}" -f ($over -join ''))

if ($bound) {
  Write-Host ''
  Write-Host '完成。回手机上：AutoX -> 长按/点脚本右边的▶ 运行，' -ForegroundColor Green
  Write-Host '面板出来后按「开始」。' -ForegroundColor Green
} else {
  Write-Host ''
  Write-Host '无障碍没连上，请在手机上手动开一次：' -ForegroundColor Yellow
  Write-Host '  设置 -> 无障碍 -> 已下载的服务 -> AutoX.js -> 打开' -ForegroundColor Yellow
}
