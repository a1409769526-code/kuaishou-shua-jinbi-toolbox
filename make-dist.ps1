# make-dist.ps1 —— 把当前项目打成一个能直接发给别人的独立包
# 用法： & powershell -NoProfile -ExecutionPolicy Bypass -File .\make-dist.ps1
# 产物： dist\刷金币工具箱-v9\ 和 dist\刷金币工具箱-v9.zip
$ErrorActionPreference = 'Stop'
$root = 'D:\dsh-workspace\ql-ks'
$name = '刷金币工具箱-v9'
$out  = Join-Path $root "dist\$name"

if (Test-Path $out) { Remove-Item $out -Recurse -Force }
New-Item -ItemType Directory -Path $out | Out-Null

function Copy-ItemSafe($src, $dst) {
  if (Test-Path $src) { Copy-Item $src $dst -Recurse -Force }
  else { Write-Host "  [跳过] 没有 $src" }
}

# 1. 代码
foreach ($d in @('core', 'apps', 'gui')) { Copy-ItemSafe (Join-Path $root $d) (Join-Path $out $d) }
foreach ($f in @('boot.js', 'vision.js', 'ocr-server.ps1', 'ks-auto.js', 'ks-lite.js', 'ks-ad.js',
                 'douyin-auto.js', 'meituan-auto.js', 'hema-auto.js', 'hema-lite.js',
                 'multi.js', 'wifi-connect.js', 'package.json')) {
  Copy-ItemSafe (Join-Path $root $f) (Join-Path $out $f)
}

# 2. 三个入口文件夹（连同里面新写的说明）
foreach ($d in @('01-电脑-无线USB一键启动', '02-电脑-界面面板启动', '03-手机APK免电脑')) {
  Copy-ItemSafe (Join-Path $root $d) (Join-Path $out $d)
}

# 3. 文档
foreach ($f in @('README.md', '目录说明.md', '使用说明-面板版.md', '使用说明-手机版.md',
                 '无线连不上-解决方案.md', '交接单.md', '使用说明.md', '打包发给朋友.md')) {
  Copy-ItemSafe (Join-Path $root $f) (Join-Path $out $f)
}

# 4. 只带需要的 npm 依赖（引擎只用到 pngjs）
$nmOut = Join-Path $out 'node_modules'
New-Item -ItemType Directory -Path $nmOut -Force | Out-Null
$pngjs = Join-Path $root 'node_modules\pngjs'
if (Test-Path $pngjs) { Copy-Item $pngjs (Join-Path $nmOut 'pngjs') -Recurse -Force }
else { Write-Host '  [警告] 找不到 node_modules\pngjs，接收方可能跑不起来' }

# 5. 自带 node 与 adb
$nodeSrc = 'C:\Users\51676\AppData\Local\hermes\node\node.exe'
if (Test-Path $nodeSrc) {
  New-Item -ItemType Directory -Path (Join-Path $out 'node') -Force | Out-Null
  Copy-Item $nodeSrc (Join-Path $out 'node\node.exe') -Force
} else { Write-Host '  [警告] 找不到 node.exe，包里将不带运行时' }

$adbSrc = 'C:\Android\platform-tools'
if (Test-Path "$adbSrc\adb.exe") {
  $pt = Join-Path $out 'platform-tools'
  New-Item -ItemType Directory -Path $pt -Force | Out-Null
  foreach ($f in @('adb.exe', 'AdbWinApi.dll', 'AdbWinUsbApi.dll')) {
    if (Test-Path "$adbSrc\$f") { Copy-Item "$adbSrc\$f" (Join-Path $pt $f) -Force }
  }
} else { Write-Host '  [警告] 找不到 adb.exe，包里将不带 adb' }

# 6. 顶层提示
@'
刷金币工具箱 v9 —— 解压后怎么用

1) 电脑上点鼠标、多台手机各自跑：进「02-电脑-界面面板启动」双击「启动面板.bat」
2) 电脑命令行、一个 bat 一个 App：进「01-电脑-无线USB一键启动」
3) 不想用电脑：把「03-手机APK免电脑」里的 apk 装到手机上

每个文件夹里都有 说明.txt。
手机第一次要开「USB 调试」并允许电脑调试。
'@ | Out-File -FilePath (Join-Path $out '先看我.txt') -Encoding UTF8

# 7. 打包
$zip = Join-Path $root "dist\$name.zip"
if (Test-Path $zip) { Remove-Item $zip -Force }
Compress-Archive -Path $out -DestinationPath $zip -CompressionLevel Optimal
$mb = [math]::Round((Get-Item $zip).Length / 1MB, 1)
Write-Host ''
Write-Host "完成：$zip（$mb MB）"