param([Parameter(Mandatory=$true)][string]$Path, [string]$Lang = 'zh-Hans-CN')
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

$file = Await ([Windows.Storage.StorageFile]::GetFileFromPathAsync($Path)) ([Windows.Storage.StorageFile])
$stream = Await ($file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
$decoder = Await ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
$bitmap = Await ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])

$language = [Windows.Globalization.Language]::new($Lang)
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($language)
if ($null -eq $engine) { $engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromUserProfileLanguages() }
if ($null -eq $engine) { Write-Output '{"error":"no ocr engine"}'; exit 1 }

$result = Await ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])

$lines = New-Object System.Collections.ArrayList
foreach ($l in $result.Lines) {
  $x1 = 999999; $y1 = 999999; $x2 = -1; $y2 = -1
  foreach ($w in $l.Words) {
    $r = $w.BoundingRect
    if ($r.X -lt $x1) { $x1 = [int]$r.X }
    if ($r.Y -lt $y1) { $y1 = [int]$r.Y }
    if (($r.X + $r.Width) -gt $x2) { $x2 = [int]($r.X + $r.Width) }
    if (($r.Y + $r.Height) -gt $y2) { $y2 = [int]($r.Y + $r.Height) }
  }
  [void]$lines.Add([pscustomobject]@{
    text = $l.Text
    x = $x1; y = $y1
    w = ($x2 - $x1); h = ($y2 - $y1)
    cx = [int](($x1 + $x2) / 2); cy = [int](($y1 + $y2) / 2)
  })
}
[pscustomobject]@{ lines = $lines } | ConvertTo-Json -Depth 5 -Compress
