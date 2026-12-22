param([string]$Lang = 'zh-Hans-CN')
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Runtime.WindowsRuntime | Out-Null

$asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
  $_.Name -eq 'AsTask' -and $_.GetParameters().Count -eq 1 -and
  $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1'
})[0]
function Await($op, $type) {
  $m = $asTaskGeneric.MakeGenericMethod($type)
  $task = $m.Invoke($null, @($op))
  $task.Wait(-1) | Out-Null
  $task.Result
}

$null = [Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType = WindowsRuntime]
$null = [Windows.Graphics.Imaging.BitmapDecoder, Windows.Foundation, ContentType = WindowsRuntime]
$null = [Windows.Storage.StorageFile, Windows.Foundation, ContentType = WindowsRuntime]
$null = [Windows.Globalization.Language, Windows.Foundation, ContentType = WindowsRuntime]

$language = [Windows.Globalization.Language]::new($Lang)
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($language)
if ($null -eq $engine) { $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages() }
if ($null -eq $engine) { Write-Output '{"error":"no engine"}'; exit 1 }

# 就绪信号，让 node 端知道可以开始喂路径
Write-Output '{"ready":true}'

$enc = New-Object System.Text.UTF8Encoding($false)
$stdout = New-Object System.IO.StreamWriter([Console]::OpenStandardOutput(), $enc)
$stdout.AutoFlush = $true

while ($true) {
  $line = [Console]::In.ReadLine()
  if ($null -eq $line) { break }
  $line = $line.Trim()
  if ($line -eq '') { continue }
  if ($line -eq 'QUIT') { break }
  try {
    $file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync($line)) ([Windows.Storage.StorageFile])
    $stream = Await ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
    $decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
    $bitmap = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
    $result = Await ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])

    $parts = New-Object System.Collections.ArrayList
    foreach ($l in $result.Lines) {
      $x1 = 999999; $y1 = 999999; $x2 = -1; $y2 = -1
      foreach ($w in $l.Words) {
        $r = $w.BoundingRect
        if ($r.X -lt $x1) { $x1 = [int]$r.X }
        if ($r.Y -lt $y1) { $y1 = [int]$r.Y }
        if (($r.X + $r.Width) -gt $x2) { $x2 = [int]($r.X + $r.Width) }
        if (($r.Y + $r.Height) -gt $y2) { $y2 = [int]($r.Y + $r.Height) }
      }
      $txt = ($l.Text -replace '\s+', '')
      if ($txt.Length -eq 0) { continue }
      $esc = $txt -replace '\\', '\\\\' -replace '"', '\"'
      [void]$parts.Add('{"t":"' + $esc + '","x":' + $x1 + ',"y":' + $y1 + ',"w":' + ($x2-$x1) + ',"h":' + ($y2-$y1) + ',"cx":' + [int](($x1+$x2)/2) + ',"cy":' + [int](($y1+$y2)/2) + '}')
    }
    $stdout.WriteLine('{"ok":true,"lines":[' + ($parts -join ',') + ']}')
    $stream.Dispose()
  } catch {
    $msg = $_.Exception.Message -replace '\\', '\\\\' -replace '"', '\"' -replace "`r|`n", ' '
    $stdout.WriteLine('{"ok":false,"error":"' + $msg + '"}')
  }
}
