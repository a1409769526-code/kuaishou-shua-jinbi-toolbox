# ui.ps1 - dump phone UI and print clickable nodes with bounds
param([switch]$Shot)
$adb = 'C:\Android\platform-tools\adb.exe'
$out = 'D:\dsh-workspace\ql-ks\data\ui.xml'
& $adb shell uiautomator dump /sdcard/ui.xml 2>&1 | Out-Null
& $adb pull /sdcard/ui.xml $out 2>&1 | Out-Null
if ($Shot) {
  & $adb shell screencap -p /sdcard/ui_shot.png 2>&1 | Out-Null
  & $adb pull /sdcard/ui_shot.png 'D:\dsh-workspace\ql-ks\data\ui_shot.png' 2>&1 | Out-Null
}
$raw = Get-Content $out -Raw -Encoding UTF8
if (-not $raw) { 'EMPTY DUMP'; exit 1 }
[xml]$doc = $raw
$i = 0
foreach ($n in $doc.SelectNodes('//node')) {
  $t = $n.text
  $d = $n.'content-desc'
  if (-not $t -and -not $d) { continue }
  $label = if ($t) { $t } else { "#desc:$d" }
  $b = $n.bounds -replace '[\[\]]', '' -replace ',', ' '
  "$($n.index)`t$label`t$b`t$($n.class)`t$($n.'resource-id')"
  $i++
  if ($i -ge 60) { break }
}
