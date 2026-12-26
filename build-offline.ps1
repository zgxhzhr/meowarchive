# 批量构建 27 个版本（默认最多并发 4 个版本，可按 CPU / 内存调整）。
#
# 默认先离线构建（依赖已缓存在 C:\Users\MKIII\.gradle 与 E:\gradle\caches），
# 离线缺依赖时联网重试。默认只打加载器发布包。用法：
#   .\build-offline.ps1                       # 全部版本，离线优先，默认最多 4 并发
#   .\build-offline.ps1 26.3 1.20.1           # 只构建指定版本
#   .\build-offline.ps1 -NoOffline            # 强制联网
#   .\build-offline.ps1 -Full                 # 原有 build -x test，含源码、文档等
#   .\build-offline.ps1 -Changed              # 相对上次成功构建，首次或缺少发布包时重建
#   .\build-offline.ps1 -Clean                # 先 clean 再构建
#   .\build-offline.ps1 -Jobs 6               # 最多同时构建 6 个版本
#   .\build-offline.ps1 1.20.4 -Proxy 10808   # 需要下载新依赖时走本地代理
[CmdletBinding(PositionalBinding = $false)]
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]] $Versions,
    [switch] $NoOffline,
    [switch] $Clean,
    [switch] $Full,
    [switch] $Changed,
    [int] $Proxy = 0,
    [int] $Jobs = 4
)

$ErrorActionPreference = 'Continue'
$root = $PSScriptRoot
# 防止同时启动多个构建脚本：多个进程争写 build-progress.html 会导致总用时来回跳。
$lockPath = Join-Path $env:TEMP 'meowarchive-build.lock'
if (Test-Path $lockPath) {
    $oldPid = (Get-Content $lockPath -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($oldPid -and $oldPid -ne $PID -and (Get-Process -Id ([int]$oldPid) -ErrorAction SilentlyContinue)) {
        Write-Host "已有构建脚本在运行（PID $oldPid），请等待其结束或先停止该进程"
        exit 1
    }
}
Set-Content -LiteralPath $lockPath -Value $PID -Encoding ascii
$stamp = "$PID"
$logDir = Join-Path $env:TEMP "meowarchive-build-$stamp"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

$jdk8  = 'C:\Program Files\Eclipse Adoptium\jdk-8.0.514.1-hotspot'
$jdk21 = 'C:\Program Files\Java\jdk-21.0.12'
$jdk25 = 'E:\gradle\jdks\eclipse_adoptium-25-amd64-windows.2'
$initScript = 'E:\gradle\init.d\aliyun-mirror.gradle'

$all = @('1.7.10', '1.8.9', '1.12.2', '1.13.2', '1.14.4', '1.15.2', '1.16.5', '1.17.1', '1.18.2',
         '1.19.2', '1.19.3', '1.19.4', '1.20.1', '1.20.2', '1.20.4', '1.20.6', '1.21.1', '1.21.2',
         '1.21.4', '1.21.5', '1.21.8', '1.21.10', '1.21.11', '26.1.2', '26.2', '26.3', '26.4')
$targets = if ($Versions -and $Versions.Count -gt 0) {
    # 兼容 -Versions 1.19.2,1.19.3 这种逗号分隔写法
    $Versions | ForEach-Object { $_ -split '[,;\s]+' } | Where-Object { $_ }
} else { $all }
$targets = @($targets | Select-Object -Unique)
foreach ($v in $targets) {
    if ($v -notin $all) { throw "未知版本 $v，请检查版本号" }
}
if (!$targets.Count) { throw '未指定有效的游戏版本' }

# 内容摘要覆盖已提交、未提交、新增及删除的文件。
function Get-InputDigest($index, $files) {
    $ErrorActionPreference = 'Stop'
    $sha = [Security.Cryptography.SHA256]::Create()
    $manifest = [Text.StringBuilder]::new($index)
    try {
        foreach ($path in $files) {
            if (![IO.File]::Exists($path)) { continue }
            $stream = [IO.File]::OpenRead($path)
            try { $digest = $sha.ComputeHash($stream) } finally { $stream.Dispose() }
            [void]$manifest.AppendLine($path + ' ' + [Convert]::ToBase64String($digest))
        }
        return [Convert]::ToBase64String($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($manifest.ToString())))
    } finally { $sha.Dispose() }
}

function Test-MissingJar($paths) {
    foreach ($path in $paths) {
        if (![IO.File]::Exists($path) -or [IO.FileInfo]::new($path).Length -eq 0) { return $true }
    }
    return $false
}

function Get-BuildPlan($v) {
    $dir = Join-Path $root $v
    $loaders = @('forge','fabric','neoforge' | Where-Object { Test-Path "$dir/$_/build.gradle" })
    $property = Select-String -Path "$dir/gradle.properties" -Pattern '^version\s*=\s*(\S+)' | Select-Object -First 1
    if (!$property) { throw "无法读取 $v 的发布版本号" }
    $release = $property.Matches[0].Groups[1].Value
    $outputs = @()
    $tasks = @()
    if (!$loaders.Count) {
        $outputs += "$dir/build/libs/meowarchive-forge-$v-$release.jar"
        $tasks += 'assemble'
        if ($v -eq '1.8.9') { $tasks += @('-x','sourceJar') }
    } else {
        foreach ($loader in $loaders) {
            $outputs += "$dir/$loader/build/libs/meowarchive-$loader-$v-$release.jar"
            $tasks += ':' + $loader + ':assemble'
        }
        # 1.21.4～1.21.11 没有启用文档和源码包，26.x Fabric 不再重映射。
        if (Test-Path "$dir/common/build.gradle") {
            $tasks += @('-x','javadocJar','-x','sourcesJar')
            if ($v -notlike '26.*') { $tasks += @('-x','remapSourcesJar') }
        }
    }
    if ($Full) { $tasks = @('build','-x','test') }
    $cache = Join-Path $cacheDir "$v.json"
    $previous = $null
    if (Test-Path $cache) {
        try { $previous = Get-Content $cache -Raw | ConvertFrom-Json -ErrorAction Stop } catch { }
    }
    $digest = $null
    if ($indexes[$v]) {
        $extra = @(Get-ChildItem "$dir/*/libs/*.jar","$dir/libs/*.jar","$dir/local.properties" -File -ErrorAction SilentlyContinue | ForEach-Object FullName)
        try {
            $digest = Get-InputDigest $indexes[$v].ToString() ($modified[$v].ToArray() + $extra + $PSCommandPath)
        } catch {
            Write-Warning "$v 输入检查失败，本次强制构建：$_"
        }
    }
    $skip = $Changed -and !$Clean -and $digest -and $previous.digest -eq $digest -and
        (!$Full -or $previous.full) -and !(Test-MissingJar $outputs)
    return @{ Tasks=$tasks; Outputs=$outputs; Cache=$cache; Digest=$digest; Skip=$skip; Seconds=[double]$previous.seconds }
}

$cacheDir = Join-Path $root '.gradle/meow-build'
New-Item -ItemType Directory -Path $cacheDir -Force -ErrorAction Stop | Out-Null
$plans = @{}
# 已跟踪的干净文件复用 Git 索引中的对象 ID，避免每次重新打开数千个源文件。
# 没有 Git 或索引读取失败时仍交给 Gradle 判断，不能误跳过构建。
$indexes = @{}
$modified = @{}
if (Get-Command git -ErrorAction SilentlyContinue) {
    $entries = git -C $root -c core.quotepath=false ls-files --stage -- $targets
    if ($LASTEXITCODE -eq 0) {
        $paths = git -C $root -c core.quotepath=false ls-files --modified --others --exclude-standard -- $targets
        if ($LASTEXITCODE -eq 0) {
            foreach ($line in $entries) {
                if ($line -notmatch '\t([^/]+)/') { continue }
                $v = $Matches[1]
                if (!$indexes[$v]) {
                    $indexes[$v] = [Text.StringBuilder]::new()
                    $modified[$v] = [Collections.Generic.List[string]]::new()
                }
                [void]$indexes[$v].AppendLine($line)
            }
            foreach ($path in $paths) {
                $v = $path.Split('/')[0]
                if ($indexes[$v]) {
                    [void]$indexes[$v].AppendLine($path)
                    $modified[$v].Add([IO.Path]::Combine($root, $path))
                }
            }
        }
    }
}
foreach ($v in $targets) {
    $plans[$v] = Get-BuildPlan $v
    if ($plans[$v].Skip) { Write-Host "跳过 $v（输入未变，发布包已存在）" }
}
$targets = @($targets | Where-Object { !$plans[$_].Skip } |
    Sort-Object @{Expression={ $plans[$_].Seconds }; Descending=$true}, @{Expression={ $all.IndexOf($_) }})
if (!$targets.Count) { Write-Host '所有选中版本均已构建，无需启动 Gradle'; exit 0 }
if ($Jobs -lt 1) { $Jobs = 1 }
if ($Proxy -le 0) {
    # 未显式指定时自动跟随 Windows 系统代理（端口变化不用改脚本）
    try {
        $ie = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction Stop
        if ($ie.ProxyEnable -eq 1 -and $ie.ProxyServer) {
            if ($ie.ProxyServer -match '(?:127\.0\.0\.1|localhost):(\d+)') {
                $Proxy = [int]$Matches[1]
            } elseif ($ie.ProxyServer -match ':(\d+)$') {
                $Proxy = [int]$Matches[1]
            }
        }
    } catch { }
}

$progressHtml = Join-Path $root 'build-progress.html'
$state = @{}
foreach ($tv in $targets) {
    $state[$tv] = @{
        Status = 'pending'; Mode = ''; Task = ''; Error = '';
        Started = $null; Ended = $null; Timer = $null; Log = (Join-Path $logDir "$tv.log")
    }
}
$script:pageClock = [System.Diagnostics.Stopwatch]::StartNew()
$script:lastPageWrite = [datetime]::MinValue
function Format-Html([string]$text) {
    if ($null -eq $text) { return '' }
    return [System.Net.WebUtility]::HtmlEncode($text)
}
function Save-ProgressPage([switch]$Force) {
    if (-not $Force -and ((Get-Date) - $script:lastPageWrite).TotalMilliseconds -lt 700) { return }
    $script:lastPageWrite = Get-Date
    $doneCount = 0; $failCount = 0; $runCount = 0; $pendingCount = 0
    $cards = New-Object System.Text.StringBuilder
    foreach ($v in $all) {
        if (-not $state.ContainsKey($v)) { continue }
        $st = $state[$v]
        $status = $st.Status
        if ($status -eq 'done') { $doneCount++ }
        elseif ($status -eq 'failed') { $doneCount++; $failCount++ }
        elseif ($status -eq 'running') { $runCount++ }
        else { $pendingCount++ }
    }
    $totalCount = @($all | Where-Object { $state.ContainsKey($_) }).Count
    $pct = if ($totalCount -gt 0) { [math]::Round(100.0 * $doneCount / $totalCount) } else { 0 }
    foreach ($v in $all) {
        if (-not $state.ContainsKey($v)) { continue }
        $st = $state[$v]
        $cls = 'pending'; $label = '等待中'
        if ($st.Status -eq 'running') { $cls = 'running'; $label = '构建中' }
        elseif ($st.Status -eq 'done') { $cls = 'done'; $label = '完成' }
        elseif ($st.Status -eq 'failed') { $cls = 'failed'; $label = '失败' }
        $elapsed = ''
        $elapsedAttr = ''
        if ($st.Timer -ne $null) {
            # 用单调 Stopwatch 计时，避免系统校时/时钟跳变导致单个版本用时错误。
            $sec = [math]::Max(0, [int][math]::Floor($st.Timer.Elapsed.TotalSeconds))
            $elapsed = ('{0:00}:{1:00}' -f [int][math]::Floor($sec / 60), ($sec % 60))
            if ($st.Status -eq 'running') {
                $elapsedAttr = " data-running=`"1`" data-base=`"$sec`""
            }
        }
        $mode = if ($st.Mode) { $st.Mode } else { '-' }
        $task = if ($st.Task) { $st.Task } else { '' }
        $err = if ($st.Error) { '<div class="err">' + (Format-Html $st.Error) + '</div>' } else { '' }
        $logLink = ''
        if (Test-Path $st.Log) {
            $href = 'file:///' + ($st.Log -replace '\\', '/')
            $logLink = '<a class="loglink" href="' + (Format-Html $href) + '">日志</a>'
        }
        [void]$cards.AppendLine(@"
        <div class="card $cls">
          <div class="card-top"><span class="ver">$(Format-Html $v)</span><span class="pill $cls">$label</span></div>
          <div class="meta"><span>模式 $mode</span><span class="elapsed"$elapsedAttr>用时 $elapsed</span>$logLink</div>
          <div class="task">$(Format-Html $task)</div>$err
        </div>
"@)
    }
    $now = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss')
    $allFinished = ($totalCount -gt 0 -and $doneCount -ge $totalCount)
    $refreshMeta = if ($allFinished) { '' } else { '<meta http-equiv="refresh" content="2">' }
    $refreshNote = if ($allFinished) { "构建已结束 · 更新于 $now" } else { "自动刷新（2 秒）· 更新于 $now" }
    $footNote = if ($allFinished) { "构建已结束，本页不再自动刷新。" } else { "每 2 秒自动刷新本页。" }
    $totalSec = [int][math]::Floor($script:pageClock.Elapsed.TotalSeconds)
    $totalElapsed = if ($totalSec -ge 3600) {
        '{0:00}:{1:00}:{2:00}' -f [int][math]::Floor($totalSec / 3600), [int][math]::Floor(($totalSec % 3600) / 60), ($totalSec % 60)
    } else {
        '{0:00}:{1:00}' -f [int][math]::Floor($totalSec / 60), ($totalSec % 60)
    }
    $finishedJs = if ($allFinished) { 'true' } else { 'false' }
    $html = @"
<!DOCTYPE html>
<html lang="zh-CN"><head><meta charset="utf-8">
$refreshMeta
<title>MeowArchive 构建进度</title>
<style>
*{box-sizing:border-box}
body{margin:0;background:#0f1424;color:#e6ebff;font-family:"Microsoft YaHei","Segoe UI",sans-serif;padding:24px}
h1{margin:0 0 4px;font-size:22px;letter-spacing:.5px;color:#c7d2fe}
.sub{color:#8892b0;font-size:12px;margin-bottom:18px}
.top{display:flex;gap:14px;margin-bottom:14px;flex-wrap:wrap}
.stat{flex:1;min-width:130px;background:#171e33;border:1px solid #26304d;border-radius:10px;padding:12px 16px}
.stat b{display:block;font-size:24px;color:#a5b4fc}
.stat span{font-size:12px;color:#8892b0}
.bar{height:12px;background:#1b233a;border-radius:8px;overflow:hidden;margin:10px 0 20px;border:1px solid #26304d}
.bar>i{display:block;height:100%;background:linear-gradient(90deg,#6366f1,#38bdf8);border-radius:8px;transition:width .4s}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(300px,1fr));gap:12px}
.card{background:#171e33;border:1px solid #26304d;border-radius:10px;padding:12px 14px;min-height:96px;border-left:4px solid #334155}
.card.running{border-left-color:#6366f1;box-shadow:0 0 0 1px #4f46e533}
.card.done{border-left-color:#22c55e}
.card.failed{border-left-color:#ef4444}
.card-top{display:flex;justify-content:space-between;align-items:center;margin-bottom:8px}
.ver{font-size:16px;font-weight:700;color:#e0e7ff}
.pill{font-size:11px;border-radius:99px;padding:2px 9px;border:1px solid #334155;color:#94a3b8}
.pill.running{background:#312e81;color:#c7d2fe;border-color:#6366f1}
.pill.done{background:#052e16;color:#86efac;border-color:#16a34a}
.pill.failed{background:#450a0a;color:#fca5a5;border-color:#dc2626}
.meta{display:flex;gap:12px;font-size:11px;color:#8892b0;margin-bottom:6px;align-items:center}
.task{font-family:Consolas,monospace;font-size:11px;color:#93c5fd;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;min-height:16px}
.err{font-family:Consolas,monospace;font-size:11px;color:#fca5a5;margin-top:6px;white-space:pre-wrap;max-height:80px;overflow:auto}
.loglink{color:#818cf8;text-decoration:none;margin-left:auto}.loglink:hover{text-decoration:underline}
.foot{margin-top:18px;color:#64748b;font-size:11px;line-height:1.7}
</style></head>
<body>
<h1>MeowArchive 构建进度</h1>
<div class="sub">$refreshNote</div>
<div class="top">
  <div class="stat"><b id="total-elapsed" data-base="$totalSec">$totalElapsed</b><span>总用时</span></div>
  <div class="stat"><b>$doneCount / $totalCount</b><span>已完成</span></div>
  <div class="stat"><b>$runCount</b><span>构建中</span></div>
  <div class="stat"><b>$failCount</b><span>失败</span></div>
  <div class="stat"><b>$pendingCount</b><span>等待中</span></div>
</div>
<div class="bar"><i style="width:$pct%"></i></div>
<div class="grid">
$($cards.ToString())
</div>
<div class="foot">总耗时 $totalElapsed · 日志目录：$(Format-Html $logDir)<br>由 build-offline.ps1 生成，$footNote</div>
<script>
(function(){
  var finished = $finishedJs;
  if (finished) return;
  var loaded = Date.now();
  function fmt(s){
    s = Math.max(0, Math.floor(s));
    var h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60;
    function p(n){ return n < 10 ? '0' + n : '' + n; }
    return h > 0 ? p(h) + ':' + p(m) + ':' + p(sec) : p(m) + ':' + p(sec);
  }
  function tick(){
    var delta = (Date.now() - loaded) / 1000;
    var total = document.getElementById('total-elapsed');
    if (total) total.textContent = fmt(parseFloat(total.dataset.base) + delta);
    document.querySelectorAll('.elapsed[data-running="1"]').forEach(function(el){
      el.textContent = '用时 ' + fmt(parseFloat(el.dataset.base) + delta);
    });
  }
  setInterval(tick, 500);
})();
</script>
</body></html>
"@
    $tmp = "$progressHtml.tmp"
    $enc = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllText($tmp, $html, $enc)
    Move-Item -LiteralPath $tmp -Destination $progressHtml -Force
}
Save-ProgressPage -Force

function Get-Jdk($version) {
    if ($version -eq '1.7.10') { return $jdk25 }
    if ($version -in @('1.8.9', '1.12.2', '1.13.2')) { return $jdk8 }
    if ($version -like '26.*') { return $jdk25 }
    return $jdk21
}

# 每个任务在独立子进程里跑一个版本，日志按版本拆开，互不阻塞。
$worker = {
    param($v, $dir, $jdkHome, $disableInit, $modes, $proxy, $clean, $initScript, $tasks, $logDir, $workers)
    $log = Join-Path $logDir "$v.log"
    if (Test-Path $log) { Remove-Item $log -Force }
    $code = 1
    $usedMode = ''
    foreach ($mode in $modes) {
        $usedMode = $mode
        "=== $v mode=$mode jdk=$jdkHome" | Out-File $log -Append -Encoding utf8
        if ($disableInit) {
            Rename-Item -LiteralPath $initScript -NewName 'aliyun-mirror.gradle.disabled' -ErrorAction Stop
        }
        try {
            $env:JAVA_HOME = $jdkHome
            $env:PATH = "$jdkHome\bin;" + $env:PATH
            if ($proxy -gt 0) {
                $env:GRADLE_OPTS = "-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=$proxy -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=$proxy"
            } else {
                Remove-Item Env:GRADLE_OPTS -ErrorAction SilentlyContinue
            }
            Push-Location $dir -ErrorAction Stop
            $gradleArgs = @()
            if ($clean) { $gradleArgs += 'clean' }
            $gradleArgs += $tasks
            $gradleArgs += '--console=plain'
            if ($v -ne '1.8.9') {
                $gradleArgs += @('--parallel', '--build-cache', "--max-workers=$workers")
            }
            if ($mode -eq 'offline') { $gradleArgs += '--offline' }
            & .\gradlew.bat @gradleArgs *>&1 | Out-File $log -Append -Encoding utf8
            $code = $LASTEXITCODE
        } finally {
            Pop-Location
            if ($disableInit -and (Test-Path ($initScript + '.disabled'))) {
                Rename-Item -LiteralPath ($initScript + '.disabled') -NewName 'aliyun-mirror.gradle' -Force
            }
        }
        "=== $v mode=$mode exit=$code" | Out-File $log -Append -Encoding utf8
        if ($code -eq 0) { break }
        # 编译、打包错误联网无法修复。
        $offlineMiss = 'no cached|not available for offline|offline mode|not available in the cache|could not download|could not resolve plugin|plugin .+ was not found'
        if ($mode -eq 'offline' -and !(Get-Content $log -Tail 160 | Select-String $offlineMiss -Quiet)) { break }
    }
    [pscustomobject]@{ Version = $v; Code = $code; Mode = $usedMode }
}

$modes = if ($NoOffline) { @('online') } else { @('offline', 'online') }
$results = @()

# 只有需要临时改名全局镜像脚本时，才让 Gradle 2.14.1 独占队列。
$isolateLegacy = ('1.8.9' -in $targets) -and (Test-Path $initScript)
if ($isolateLegacy) { $targets = @('1.8.9') + @($targets | Where-Object { $_ -ne '1.8.9' }) }
$workers = [Math]::Max(1, [Math]::Min(8, [int][Math]::Floor([Environment]::ProcessorCount / [Math]::Min($Jobs,$targets.Count))))

$sw = [System.Diagnostics.Stopwatch]::StartNew()
$lastLine = @{}
function Sync-RunningState($job) {
    $v = ($job.Name -replace '^build-', '')
    if (-not $state.ContainsKey($v)) { return }
    $st = $state[$v]
    if ($st.Timer -eq $null) { $st.Timer = [System.Diagnostics.Stopwatch]::StartNew(); $st.Status = 'running' }
    if (-not (Test-Path $st.Log)) { return }
    $lines = @(Get-Content $st.Log -Tail 40 -ErrorAction SilentlyContinue)
    $m = $lines | Where-Object { $_ -match '^=== .*mode=(\S+)' } | Select-Object -Last 1
    if ($m -and $m -match 'mode=(\S+)') { $st.Mode = $matches[1] }
    $t = $lines | Where-Object { $_ -match '^> Task |^BUILD |^FAILURE|^error:' } | Select-Object -Last 1
    if ($t) { $st.Task = $t.Trim() }
    return $lines
}
function Complete-State($v, $code, $mode) {
    if (-not $state.ContainsKey($v)) { return }
    $st = $state[$v]
    if ($st.Timer -eq $null) { $st.Timer = [System.Diagnostics.Stopwatch]::StartNew() }
    $st.Timer.Stop()
    $st.Ended = Get-Date
    $st.Mode = $mode
    if ($code -eq 0) {
        $st.Status = 'done'; $st.Task = 'BUILD SUCCESSFUL'; $st.Error = ''
    } else {
        $st.Status = 'failed'; $st.Task = 'BUILD FAILED'
        $lines = @(Get-Content $st.Log -Tail 120 -ErrorAction SilentlyContinue)
        $idx = -1
        for ($i = 0; $i -lt $lines.Count; $i++) { if ($lines[$i] -match '^\* What went wrong:') { $idx = $i } }
        if ($idx -ge 0) {
            $end = [math]::Min($idx + 8, $lines.Count - 1)
            $st.Error = ($lines[$idx..$end] -join "`n")
        } else {
            $st.Error = (($lines | Select-Object -Last 4) -join "`n")
        }
    }
}
function Show-RunningProgress($running) {
    foreach ($job in @($running)) {
        $v = ($job.Name -replace '^build-', '')
        $log = Join-Path $logDir "$v.log"
        if (Test-Path $log) {
            $line = Sync-RunningState $job |
                Where-Object { $_ -match '^> Task |^BUILD |^=== .* mode=' } |
                Select-Object -Last 1
            if ($line -and $lastLine[$job.Id] -ne $line) {
                $lastLine[$job.Id] = $line
                $text = $line.Trim()
                if ($text.Length -gt 110) { $text = $text.Substring(0, 110) }
                Write-Host ("[{0:mm\:ss}] {1}: {2}" -f $sw.Elapsed, $v, $text)
            }
        }
    }
    Save-ProgressPage
}

# 反编译会额外启动 JVM。按可用物理内存和提交余量中较小者补位，
# 新开的任务在前 20 秒预留启动峰值，避免下一轮轮询立即填满并发上限。
function Get-LaunchLimit($running) {
    $active = $running.Count
    if ($active -ge $Jobs) { return $Jobs }
    try {
        $os = Get-CimInstance Win32_OperatingSystem -ErrorAction Stop
        $free = [Math]::Min($os.FreePhysicalMemory, $os.FreeVirtualMemory) * 1KB
        $recent = @($running | Where-Object { $state[$_.Name.Substring(6)].Timer.Elapsed.TotalSeconds -lt 20 }).Count
        $slots = [int][Math]::Floor(([double]$free - 3GB - $recent * 4GB) / 5GB)
        return [Math]::Min($Jobs, [Math]::Max(1, $active + $slots))
    } catch { return [Math]::Min($Jobs, 2) }
}

$queue = [System.Collections.Queue]::new()
foreach ($v in $targets) { $queue.Enqueue($v) }
$running = @()
$done = 0
$failed = 0
$total = $targets.Count
Write-Host "并发构建 $total 个版本（并发上限 $Jobs，每个 Gradle 最多 $workers 个工作线程，日志目录 $logDir）"
while ($queue.Count -gt 0 -or $running.Count -gt 0) {
    $limit = if ($isolateLegacy) { 1 } elseif ($queue.Count -gt 0) { Get-LaunchLimit $running } else { 0 }
    while ($queue.Count -gt 0 -and $running.Count -lt $limit) {
        $v = [string]$queue.Dequeue()
        $dir = Join-Path $root $v
        if (-not (Test-Path (Join-Path $dir 'gradlew.bat'))) {
            $results += [pscustomobject]@{ Version = $v; Code = -1; Mode = '缺少 gradlew.bat' }
            $done++; $failed++
            Complete-State $v -1 '缺少 gradlew.bat'
            if ($v -eq '1.8.9') { $isolateLegacy = $false }
            continue
        }
        # 中断或失败时旧缓存不得把不完整的输出标为成功。
        if (Test-Path $plans[$v].Cache) { Set-Content -LiteralPath $plans[$v].Cache -Value '{}' -Encoding utf8 -ErrorAction Stop }
        $jdkHome = Get-Jdk $v
        if ($state.ContainsKey($v)) { $state[$v].Status = 'running'; $state[$v].Timer = [System.Diagnostics.Stopwatch]::StartNew() }
        $job = Start-Job -Name "build-$v" -ScriptBlock $worker -ArgumentList $v, $dir, $jdkHome, $isolateLegacy, $modes, $Proxy, ($Clean.IsPresent), $initScript, $plans[$v].Tasks, $logDir, $workers
        $running += $job
        Write-Host ("[{0:mm\:ss}] 开始 {1}（运行中 {2}/{3}，已完成 {4}/{5}）" -f $sw.Elapsed, $v, $running.Count, $Jobs, $done, $total)
        Save-ProgressPage -Force
    }
    if ($running.Count -eq 0) { break }
    Wait-Job -Job $running -Any -Timeout 1 | Out-Null
    foreach ($job in @($running)) {
        if ($job.State -in @('Completed', 'Failed', 'Stopped')) {
            $isolateLegacy = $false
            $res = $job | Receive-Job -ErrorAction SilentlyContinue
            if ($res) {
                $plan = $plans[$res.Version]
                if ($res.Code -eq 0 -and (Test-MissingJar $plan.Outputs)) {
                    $res.Code = -1
                    '缺少发布包，请检查打包任务和版本号' | Out-File $state[$res.Version].Log -Append -Encoding utf8
                }
                $results += $res
                $done++
                if ($res.Code -ne 0) { $failed++ }
                Complete-State $res.Version $res.Code $res.Mode
                if ($res.Code -eq 0) {
                    @{ digest=$plan.Digest; full=$Full.IsPresent; seconds=$state[$res.Version].Timer.Elapsed.TotalSeconds } |
                        ConvertTo-Json | Set-Content -LiteralPath $plan.Cache -Encoding utf8
                }
                Write-Host ("[{0:mm\:ss}] 完成 {1}：exit={2} mode={3}（已完成 {4}/{5}，失败 {6}）" -f $sw.Elapsed, $res.Version, $res.Code, $res.Mode, $done, $total, $failed)
            } else {
                $vName = ($job.Name -replace '^build-', '')
                $results += [pscustomobject]@{ Version = $vName; Code = -1; Mode = '子进程异常' }
                $done++; $failed++
                Complete-State $vName -1 '子进程异常'
            }
            Remove-Job $job -Force
            $running = @($running | Where-Object { $_.Id -ne $job.Id })
            Save-ProgressPage -Force
        }
    }
    Show-RunningProgress $running
}

Save-ProgressPage -Force
$results = @($results | Sort-Object Version)
$results | Format-Table -AutoSize
"日志目录：$logDir"
if (@($results | Where-Object { $_.Code -ne 0 }).Count -gt 0) { exit 1 }
