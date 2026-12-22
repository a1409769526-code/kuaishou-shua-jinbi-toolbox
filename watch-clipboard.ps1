# 剪贴板监听：复制到含 kwpsec= 的快手 cookie 后，自动归一化写入 data\env.txt 并立刻跑一次任务
# 停止：Get-CimInstance Win32_Process | Where-Object CommandLine -like '*watch-clipboard*' | ForEach-Object { Stop-Process -Id $_.ProcessId -Force }

$ErrorActionPreference = 'Continue'
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Log  = Join-Path $Here 'logs\clip-watch.log'
$Dump = Join-Path $Here 'data\_clipdump.txt'
$Node = (Get-Command node).Source

New-Item -ItemType Directory -Force -Path (Join-Path $Here 'logs'), (Join-Path $Here 'data') | Out-Null

function Log($msg) {
    $line = "[{0}] {1}" -f (Get-Date -Format 'yyyy-MM-dd HH:mm:ss'), $msg
    Add-Content -LiteralPath $Log -Value $line -Encoding UTF8
}

$enc = New-Object System.Text.UTF8Encoding $false
Log "剪贴板监听启动 (pid=$PID)"

$last = ''
while ($true) {
    try { $raw = Get-Clipboard -Raw -ErrorAction Stop } catch { $raw = $null; Start-Sleep -Seconds 3; continue }

    if ($raw -and $raw.Length -gt 30 -and $raw.Contains('kwpsec=')) {
        if ($raw -ne $last) {
            $last = $raw
            Log ("捕获剪贴板 {0} 字符" -f $raw.Length)
            [System.IO.File]::WriteAllText($Dump, $raw, $enc)
            $out = & $Node (Join-Path $Here 'clip-ingest.js') $Dump 2>&1 | Out-String
            Log ("ingest: " + ($out.Trim() -replace "`r?`n", ' | '))
        }
    }
    Start-Sleep -Seconds 2
}
