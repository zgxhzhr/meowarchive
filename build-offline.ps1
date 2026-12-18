# 批量构建 27 个版本。
#
# 默认先离线构建（依赖已缓存在 C:\Users\MKIII\.gradle 与 E:\gradle\caches），
# 离线失败时自动联网重试一次。用法：
#   .\build-offline.ps1                       # 全部版本，离线优先
#   .\build-offline.ps1 26.3 1.20.1           # 只构建指定版本
#   .\build-offline.ps1 -NoOffline            # 强制联网
#   .\build-offline.ps1 -Clean                # 先 clean 再构建
#   .\build-offline.ps1 1.20.4 -Proxy 10808   # 需要下载新依赖时走本地代理
param(
    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]] $Versions,
    [switch] $NoOffline,
    [switch] $Clean,
    [int] $Proxy = 0
)

$ErrorActionPreference = 'Continue'
$root = 'E:\Mod\MeowArchive'
$log = Join-Path $env:TEMP ("meowarchive-build-" + $PID + ".log")
if (Test-Path $log) { Remove-Item $log -Force }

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

function Get-Jdk($version) {
    if ($version -eq '1.7.10') { return $jdk25 }
    if ($version -in @('1.8.9', '1.12.2', '1.13.2')) { return $jdk8 }
    if ($version -like '26.*') { return $jdk25 }
    return $jdk21
}

$results = @()
foreach ($v in $targets) {
    $dir = Join-Path $root $v
    if (-not (Test-Path (Join-Path $dir 'gradlew.bat'))) {
        $results += [pscustomobject]@{ Version = $v; Code = -1; Mode = '缺少 gradlew.bat' }
        continue
    }
    $jdkHome = Get-Jdk $v
    # 1.8.9 的 Gradle 2.14.1 不认 init 脚本里的 pluginManagement 块，构建期间临时改名
    $disableInit = ($v -eq '1.8.9') -and (Test-Path $initScript)

    $modes = if ($NoOffline) { @('online') } else { @('offline', 'online') }
    $code = 1
    $usedMode = ''
    foreach ($mode in $modes) {
        $usedMode = $mode
        "=== $v mode=$mode jdk=$jdkHome" | Out-File $log -Append -Encoding utf8
        if ($disableInit) {
            Rename-Item -LiteralPath $initScript -NewName 'aliyun-mirror.gradle.disabled' -Force
        }
        try {
            $env:JAVA_HOME = $jdkHome
            $env:PATH = "$jdkHome\bin;" + $env:PATH
            if ($Proxy -gt 0) {
                $env:GRADLE_OPTS = "-Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=$Proxy -Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=$Proxy"
            } else {
                Remove-Item Env:GRADLE_OPTS -ErrorAction SilentlyContinue
            }
            Push-Location $dir
            $gradleArgs = @('build', '-x', 'test', '--console=plain')
            if ($mode -eq 'offline') { $gradleArgs += '--offline' }
            if ($Clean) {
                & .\gradlew.bat clean *>&1 | Out-File $log -Append -Encoding utf8
            }
            & .\gradlew.bat @gradleArgs *>&1 | Out-File $log -Append -Encoding utf8
            $code = $LASTEXITCODE
            Pop-Location
        } finally {
            if (Test-Path ($initScript + '.disabled')) {
                Rename-Item -LiteralPath ($initScript + '.disabled') -NewName 'aliyun-mirror.gradle' -Force
            }
        }
        "=== $v mode=$mode exit=$code" | Out-File $log -Append -Encoding utf8
        if ($code -eq 0) { break }
    }
    $results += [pscustomobject]@{ Version = $v; Code = $code; Mode = $usedMode }
}

'ALL BUILDS DONE' | Out-File $log -Append -Encoding utf8
$results | Format-Table -AutoSize
"日志：$log"
