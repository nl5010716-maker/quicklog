# 跑「回车后字号/字色是否保留」的无头测试（Edge headless）。
# 用法：把本文件内容当脚本执行（ExecutionPolicy 会拦 .ps1，见 .cmd 包装）。
$ErrorActionPreference = 'Stop'

$edge = 'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
if (-not (Test-Path $edge)) { $edge = 'C:\Program Files\Microsoft\Edge\Application\msedge.exe' }
if (-not (Test-Path $edge)) { throw "没找到 Edge" }

$page = Join-Path $PSScriptRoot 'fontsize-anchor-test.html'
$dump = Join-Path $env:TEMP 'ql-font-anchor-dom.html'
$profile = Join-Path $env:TEMP 'ql-font-anchor-profile'
$errFile = Join-Path $env:TEMP 'ql-font-anchor-err.txt'

Start-Process -FilePath $edge -Wait -ArgumentList @(
    '--headless=new', '--disable-gpu', '--no-first-run', '--disable-extensions',
    "--user-data-dir=$profile", '--window-size=412,820', '--virtual-time-budget=6000',
    '--dump-dom', ('file:///' + ($page -replace '\\', '/'))
) -RedirectStandardOutput $dump -RedirectStandardError $errFile

$m = Select-String -Path $dump -Pattern '<title>.*</title>'
if (-not $m) { throw "没拿到结果，看 $errFile" }
$m.Matches.Value
