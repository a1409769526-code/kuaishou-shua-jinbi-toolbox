param(
  [string]$Text,
  [string]$Contains,
  [switch]$List,
  [int]$Swipe = 0,
  [string]$SwipeDir = "up"
)
$adb = 'C:\Android\platform-tools\adb.exe'
$out = 'D:\dsh-workspace\ql-ks\data\ui.xml'

if ($Swipe -gt 0) {
  for ($i = 0; $i -lt $Swipe; $i++) {
    if ($SwipeDir -eq "up") { & $adb shell input swipe 540 1800 540 700 250 2>&1 | Out-Null }
    else { & $adb shell input swipe 540 700 540 1800 250 2>&1 | Out-Null }
    Start-Sleep -Milliseconds 500
  }
  Start-Sleep -Milliseconds 800
}

& $adb shell uiautomator dump /sdcard/ui.xml 2>&1 | Out-Null
& $adb pull /sdcard/ui.xml $out 2>&1 | Out-Null
$raw = Get-Content $out -Raw -Encoding UTF8
if (-not $raw) { Write-Output "EMPTY_DUMP"; exit 1 }
[xml]$doc = $raw
$nodes = @()
foreach ($n in $doc.SelectNodes('//node')) {
  $t = $n.text
  $d = $n.'content-desc'
  if (-not $t -and -not $d) { continue }
  $b = $n.bounds
  if (-not $b) { continue }
  $m = [regex]::Matches($b, '(-?\d+)')
  if ($m.Count -lt 4) { continue }
  $x1 = [int]$m[0].Groups[1].Value; $y1 = [int]$m[1].Groups[1].Value
  $x2 = [int]$m[2].Groups[1].Value; $y2 = [int]$m[3].Groups[1].Value
  $nodes += [pscustomobject]@{
    text = if ($t) { $t } else { $d }
    cx = [int](($x1 + $x2) / 2)
    cy = [int](($y1 + $y2) / 2)
    raw = $b
  }
}

if ($List) {
  foreach ($n in $nodes) { "$($n.text)`t$($n.cx),$($n.cy)" }
  exit 0
}

$target = $null
if ($Text) { $target = $nodes | Where-Object { $_.text -eq $Text } | Select-Object -First 1 }
if (-not $target -and $Contains) { $target = $nodes | Where-Object { $_.text -like "*$Contains*" } | Select-Object -First 1 }

if (-not $target) {
  Write-Output "NOT_FOUND"
  foreach ($n in $nodes) { "$($n.text)`t$($n.cx),$($n.cy)" }
  exit 2
}

Write-Output "TAP $($target.text) @ $($target.cx),$($target.cy)"
& $adb shell input tap $target.cx $target.cy 2>&1 | Out-Null
