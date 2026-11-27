# 跑编辑器 JS 的无头测试（Edge headless），把 <title> 里的 JSON 结果打出来。
# 用户数据目录与 dump 文件都放 %TEMP%，不在工程里留垃圾。
$ErrorActionPreference = 'Stop'

$edge = 'C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
if (-not (Test-Path $edge)) { throw "没找到 Edge：$edge" }

$harness = Join-Path $PSScriptRoot 'harness.html'
$dump    = Join-Path $env:TEMP 'ql-harness-dom.html'
$profile = Join-Path $env:TEMP 'ql-harness-profile'
$errFile = Join-Path $env:TEMP 'ql-harness-err.txt'

Start-Process -FilePath $edge -Wait -ArgumentList @(
    '--headless=new', '--disable-gpu', '--no-first-run', '--disable-extensions',
    "--user-data-dir=$profile", '--window-size=412,820', '--virtual-time-budget=5000',
    '--dump-dom', ('file:///' + ($harness -replace '\\', '/'))
) -RedirectStandardOutput $dump -RedirectStandardError $errFile

$m = Select-String -Path $dump -Pattern '<title>.*</title>'
if (-not $m) { throw "没拿到结果，看 $errFile" }
$m.Matches.Value
