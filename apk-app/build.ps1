# 手工构建 APK：aapt2 -> javac -> d8 -> 打包 dex -> zipalign -> apksigner
# 用法： pwsh -File build.ps1
$ErrorActionPreference = 'Continue'
$ROOT = 'D:\dsh-workspace\ql-ks\apk-app'
$SDK  = 'D:\dsh-workspace\ql-ks\android-sdk'
$BT   = Join-Path $SDK 'bt\android-14'
$AJAR = Join-Path $SDK 'platform\android-35\android.jar'
$AAPT2 = Join-Path $BT 'aapt2.exe'
$ZIPALIGN = Join-Path $BT 'zipalign.exe'
$JDK = 'C:\Program Files\Eclipse Adoptium\jdk-17.0.19.10-hotspot'
$JAVAC = Join-Path $JDK 'bin\javac.exe'
$KEYTOOL = Join-Path $JDK 'bin\keytool.exe'
$PY = 'C:\Users\51676\AppData\Local\hermes\hermes-agent\venv\Scripts\python.exe'
$env:JAVA_HOME = $JDK
$env:PATH = (Join-Path $JDK 'bin') + ';' + $env:PATH

Set-Location $ROOT
foreach ($d in 'build\classes','build\dex','build\gen') {
    if (Test-Path $d) { Remove-Item $d -Recurse -Force }
    New-Item -ItemType Directory -Force $d | Out-Null
}
$OUT = Join-Path $ROOT ('build\qlks-unsigned.apk')
if (Test-Path $OUT) { Remove-Item $OUT -Force }

Write-Host '[1/6] aapt2 compile'
& $AAPT2 compile --dir (Join-Path $ROOT 'res') -o (Join-Path $ROOT 'build\res.zip')
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '[2/6] aapt2 link'
& $AAPT2 link -o $OUT -I $AJAR --manifest (Join-Path $ROOT 'AndroidManifest.xml') `
    -R (Join-Path $ROOT 'build\res.zip') --java (Join-Path $ROOT 'build\gen') --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '[3/6] javac'
$srcs = Get-ChildItem -Path (Join-Path $ROOT 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$srcs += Get-ChildItem -Path (Join-Path $ROOT 'build\gen') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$argfile = Join-Path $ROOT 'build\javac.args'
($srcs | ForEach-Object { '"' + ($_ -replace '\\','/') + '"' }) -join "`n" | Set-Content -Path $argfile -Encoding ASCII
& $JAVAC -encoding UTF-8 -source 8 -target 8 -nowarn -classpath $AJAR -d (Join-Path $ROOT 'build\classes') "@$argfile"
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Write-Host '[4/6] d8'
$classes = Get-ChildItem -Path (Join-Path $ROOT 'build\classes') -Recurse -Filter *.class | ForEach-Object { $_.FullName }
& (Join-Path $BT 'd8.bat') --min-api 24 --lib $AJAR --output (Join-Path $ROOT 'build\dex') $classes
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '[5/6] 把 classes.dex 塞进 apk（用 python zipfile，保持对齐前状态）'
& $PY (Join-Path $ROOT 'add-dex.py') $OUT (Join-Path $ROOT 'build\dex\classes.dex')
if ($LASTEXITCODE -ne 0) { throw 'add-dex failed' }

Write-Host '[6/6] zipalign + apksigner'
$ALIGNED = Join-Path $ROOT 'build\qlks-aligned.apk'
if (Test-Path $ALIGNED) { Remove-Item $ALIGNED -Force }
& $ZIPALIGN -f 4 $OUT $ALIGNED
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

$KS = Join-Path $ROOT 'qlks.jks'   # v11.9：keystore 放工程根目录。以前放 build\ 里，清理 build 目录会连签名一起删，重建换新密钥导致更新安装签名冲突。
if (-not (Test-Path $KS)) {
    & $KEYTOOL -genkeypair -keystore $KS -alias qlks -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass qlks123456 -keypass qlks123456 -dname "CN=QLKS, OU=Helper, O=QLKS, C=CN"
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}

$FINAL = Join-Path $ROOT 'dist\qlks-signed.apk'   # ASCII 名，规避 apksigner 对中文路径的编码问题；发布时由外部 Copy 重命名为中文
New-Item -ItemType Directory -Force (Split-Path $FINAL) | Out-Null
if (Test-Path $FINAL) { Remove-Item $FINAL -Force }
& (Join-Path $BT 'apksigner.bat') sign --ks $KS --ks-key-alias qlks `
    --ks-pass pass:qlks123456 --key-pass pass:qlks123456 --out $FINAL $ALIGNED
$signCode = $LASTEXITCODE
if ($signCode -ne 0) { throw ("apksigner failed (exit " + $signCode + ") out=" + $FINAL) }

& (Join-Path $BT 'apksigner.bat') verify --verbose $FINAL
Write-Host ''
Write-Host ('完成: ' + $FINAL)
Write-Host ('大小: ' + [math]::Round((Get-Item $FINAL).Length / 1KB, 1) + ' KB')
