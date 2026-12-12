# 从 PCL 版本 JSON 拼出完整命令行启动 NeoForge 客户端（无人值守测试用）。
# 用法: powershell -ExecutionPolicy Bypass -File launch-client.ps1 [-Job <job.json>]
param([string]$Job = "")

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$root   = 'I:\PCL\.minecraft'
$verId  = '26.1.2-Fabric导出'
$verDir = Join-Path $root "versions\$verId"
$natives = Join-Path $verDir "$verId-natives"
$json = Get-Content (Join-Path $verDir "$verId.json") -Raw | ConvertFrom-Json

function Test-RulesAllowed($rules) {
    if (-not $rules) { return $true }
    $allowed = $false
    foreach ($rule in $rules) {
        $osName = $null
        if ($rule.os) { $osName = $rule.os.name }
        $osMatch = ($null -eq $osName) -or ($osName -eq 'windows')
        if ($rule.action -eq 'allow' -and $osMatch)   { $allowed = $true }
        if ($rule.action -eq 'disallow' -and $osMatch) { $allowed = $false }
    }
    return $allowed
}

# ---- 依赖分流：普通 jar 进 classpath，natives jar 解压到 natives 目录 ----
$cp = New-Object System.Collections.Generic.List[string]
$nativesJars = New-Object System.Collections.Generic.List[string]

foreach ($lib in $json.libraries) {
    if (-not (Test-RulesAllowed $lib.rules)) { continue }

    $rel = $null
    if ($lib.downloads -and $lib.downloads.artifact -and $lib.downloads.artifact.path) {
        $rel = $lib.downloads.artifact.path
    } elseif ($lib.name) {
        $parts = $lib.name.Split(':')
        $groupPath = $parts[0].Replace('.', '/')
        $artifact = $parts[1]
        $version = $parts[2]
        $classifier = ''
        if ($parts.Count -gt 3) { $classifier = '-' + $parts[3] }
        $rel = "$groupPath/$artifact/$version/$artifact-$version$classifier.jar"
    }
    if (-not $rel) { continue }

    $full = Join-Path (Join-Path $root 'libraries') ($rel.Replace('/', '\'))
    if (-not (Test-Path $full)) { continue }

    if ($lib.name -match ':natives-windows$') {
        $nativesJars.Add($full)
    } elseif ($lib.name -match ':natives-') {
        # 其它平台/架构的原生库（natives-linux、natives-windows-x86、arm64…）不要：
        # 解压到同一目录会把 64 位 dll 覆盖成 32 位，运行时报 IA 32-bit 错误
        continue
    } else {
        $cp.Add($full)
    }
}

$cp = @($cp | Select-Object -Unique)

New-Item -ItemType Directory -Force -Path $natives | Out-Null
foreach ($jarPath in $nativesJars) {
    $zip = [System.IO.Compression.ZipFile]::OpenRead($jarPath)
    try {
        foreach ($entry in $zip.Entries) {
            if ($entry.FullName -match '\.(dll|so|dylib)$') {
                $dest = Join-Path $natives ([System.IO.Path]::GetFileName($entry.FullName))
                try { [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $dest, $true) } catch { }
            }
        }
    } finally { $zip.Dispose() }
}

# ---- 占位符 ----
$vars = @{
    '${natives_directory}'   = $natives
    '${launcher_name}'       = 'meowarchive-test'
    '${launcher_version}'    = '1'
    '${classpath}'           = ($cp -join ';')
    '${classpath_separator}' = ';'
    '${library_directory}'   = (Join-Path $root 'libraries')
    '${version_name}'        = $verId
    '${game_directory}'      = $verDir
    '${assets_root}'         = (Join-Path $root 'assets')
    '${assets_index_name}'   = $json.assetIndex.id
    '${auth_player_name}'    = 'Dev'
    '${auth_uuid}'           = '00000000000000000000000000000001'
    '${auth_access_token}'   = '0'
    '${clientid}'            = '0'
    '${xuid}'                = '0'
    '${auth_xuid}'           = '0'
    '${resolution_width}'    = '1280'
    '${resolution_height}'   = '720'
    '${user_type}'           = 'legacy'
    '${version_type}'        = 'release'
}

function Expand-ArgList($list) {
    $out = New-Object System.Collections.Generic.List[string]
    foreach ($a in $list) {
        $values = $null
        if ($a -is [string]) {
            $values = @($a)
        } else {
            if (-not (Test-RulesAllowed $a.rules)) { continue }
            if ($a.value -is [string]) { $values = @($a.value) } else { $values = @($a.value) }
        }
        foreach ($v in $values) {
            $s = [string]$v
            foreach ($k in $vars.Keys) { $s = $s.Replace($k, $vars[$k]) }
            $out.Add($s)
        }
    }
    return $out
}

$extraJvm = @('-Dorg.lwjgl.util.Debug=true')
$jvmArgs  = Expand-ArgList $json.arguments.jvm
$gameArgs = Expand-ArgList $json.arguments.game

if ($Job -ne '') { $extraJvm += "-Dmeowarchive.job=$Job" }

# LWJGL 的库搜索路径与调试开关：原生库解压到我们自己的目录，两个属性都要给
$extraJvm += "-Dorg.lwjgl.librarypath=$natives"


# 展开后仍有 ${...} 的参数（quickPlay* 等）连同它的选项名一起去掉
$cleanGame = New-Object System.Collections.Generic.List[string]
foreach ($a in $gameArgs) {
    # 离线启动会进"试玩模式"并弹窗卡住流程，直接去掉
    if ($a -eq '--demo') { continue }
    if ($a -match '\$\{') {
        if ($cleanGame.Count -gt 0 -and $cleanGame[$cleanGame.Count - 1] -like '--*') {
            $cleanGame.RemoveAt($cleanGame.Count - 1)
        }
        continue
    }
    $cleanGame.Add($a)
}
$gameArgs = $cleanGame

$java  = 'E:\gradle\jdks\eclipse_adoptium-25-amd64-windows.2\bin\java.exe'
$final = @('-Xmx4G') + @($extraJvm) + @($jvmArgs) + @($json.mainClass) + @($gameArgs)

Write-Host ("启动: cp={0} 项, natives={1} 个 jar, jvm={2} 项" -f $cp.Count, $nativesJars.Count, $jvmArgs.Count)
Set-Location $verDir
& $java @final 2>&1 | Tee-Object -FilePath (Join-Path $verDir 'launch-stdout.log')
Write-Host "退出码: $LASTEXITCODE"
exit $LASTEXITCODE




