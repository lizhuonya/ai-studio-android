#requires -Version 5.1
<#
.SYNOPSIS
    AI Studio Android 一键发布脚本 (PowerShell 5.1)
.DESCRIPTION
    解析版本号 -> 收集 APK -> 生成增量补丁与清单 -> 创建/更新 GitHub Release
.PARAMETER Notes
    可选发布说明，默认自动生成
.PARAMETER CreateRepoIfMissing
    若 lizhuonya/ai-studio-android 不存在则自动创建公开仓库
#>
[CmdletBinding()]
param(
    [string]$Notes = "",
    [switch]$CreateRepoIfMissing
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"

# ---------- 常量 ----------
$gh = "D:\GitHubCLI\gh.exe"
$py = "C:\Users\MECHREVO\AppData\Roaming\uv\tools\ok-use\Scripts\python.exe"
$RepoFullName = "lizhuonya/ai-studio-android"
$RepoOwner = "lizhuonya"
$RepoName = "ai-studio-android"

# ---------- 工具函数 ----------
function Write-Step {
    param([string]$Message)
    Write-Host ""
    Write-Host "============================================================" -ForegroundColor Cyan
    Write-Host "  $Message" -ForegroundColor Cyan
    Write-Host "============================================================" -ForegroundColor Cyan
}

function Write-Info {
    param([string]$Message)
    Write-Host "[信息] $Message" -ForegroundColor Gray
}

function Write-Ok {
    param([string]$Message)
    Write-Host "[成功] $Message" -ForegroundColor Green
}

function Write-Warn2 {
    param([string]$Message)
    Write-Host "[警告] $Message" -ForegroundColor Yellow
}

function Write-Err {
    param([string]$Message)
    Write-Host "[错误] $Message" -ForegroundColor Red
}

function Fail {
    param([string]$Message)
    Write-Err $Message
    exit 1
}

function Invoke-Native {
    param(
        [string]$FilePath,
        [string[]]$Arguments,
        [switch]$AllowFail
    )
    Write-Info ("执行: `"{0}`" {1}" -f $FilePath, ($Arguments -join " "))
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        $output = & $FilePath @Arguments 2>&1
        $code = $LASTEXITCODE
    } finally {
        $ErrorActionPreference = $prevPref
    }
    if ($output) {
        $output | ForEach-Object { Write-Host "    $_" -ForegroundColor DarkGray }
    }
    if ($code -ne 0 -and -not $AllowFail) {
        Fail ("命令失败，退出码 {0}: {1}" -f $code, $FilePath)
    }
    return $code
}

# ---------- 0. 环境检查 ----------
Write-Step "步骤 0/7 环境检查"

if (-not (Test-Path -LiteralPath $gh)) {
    Fail "未找到 gh.exe: $gh"
}
if (-not (Test-Path -LiteralPath $py)) {
    Fail "未找到 python.exe: $py"
}

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
if ([string]::IsNullOrWhiteSpace($scriptDir)) {
    $scriptDir = (Get-Location).Path
}
Set-Location -LiteralPath $scriptDir
Write-Info "工作目录: $scriptDir"

$gradleFile = Join-Path $scriptDir "app\build.gradle.kts"
if (-not (Test-Path -LiteralPath $gradleFile)) {
    Fail "未找到 app\build.gradle.kts: $gradleFile"
}

# ---------- 1. 解析版本号 ----------
Write-Step "步骤 1/7 解析 versionName / versionCode"

$gradleContent = Get-Content -LiteralPath $gradleFile -Raw -Encoding UTF8

$versionName = $null
$mName = [regex]::Match($gradleContent, 'versionName\s*=\s*"([^"]+)"')
if ($mName.Success) {
    $versionName = $mName.Groups[1].Value
} else {
    $mName2 = [regex]::Match($gradleContent, 'versionName\s+"([^"]+)"')
    if ($mName2.Success) { $versionName = $mName2.Groups[1].Value }
}

$versionCode = $null
$mCode = [regex]::Match($gradleContent, 'versionCode\s*=\s*(\d+)')
if ($mCode.Success) {
    $versionCode = $mCode.Groups[1].Value
} else {
    $mCode2 = [regex]::Match($gradleContent, 'versionCode\s+(\d+)')
    if ($mCode2.Success) { $versionCode = $mCode2.Groups[1].Value }
}

if ([string]::IsNullOrWhiteSpace($versionName)) {
    Fail "无法从 app\build.gradle.kts 解析 versionName"
}
if ([string]::IsNullOrWhiteSpace($versionCode)) {
    Fail "无法从 app\build.gradle.kts 解析 versionCode"
}

Write-Ok "versionName = $versionName"
Write-Ok "versionCode = $versionCode"

$tagName = "v$versionName"
$apkName = "AIStudio-v$versionName-arm64.apk"

# ---------- 2. 定位 APK ----------
Write-Step "步骤 2/7 定位 APK 产物"

$apkPath = $null
$searchRoots = @(
    (Join-Path $scriptDir "app\build\outputs\apk\release"),
    (Join-Path $scriptDir "app\build\outputs\apk"),
    (Join-Path $scriptDir "build\outputs\apk\release"),
    (Join-Path $scriptDir "build\outputs\apk"),
    $scriptDir
)

foreach ($root in $searchRoots) {
    if (-not (Test-Path -LiteralPath $root)) { continue }
    $candidate = Join-Path $root $apkName
    if (Test-Path -LiteralPath $candidate) {
        $apkPath = $candidate
        break
    }
}

if (-not $apkPath) {
    # 递归查找
    $found = Get-ChildItem -LiteralPath $scriptDir -Recurse -Filter $apkName -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($found) { $apkPath = $found.FullName }
}

if (-not $apkPath) {
    Write-Warn2 "未找到 $apkName，尝试调用 build_apk.ps1 构建..."
    $buildScript = Join-Path $scriptDir "build_apk.ps1"
    if (-not (Test-Path -LiteralPath $buildScript)) {
        Fail "未找到 $apkName，且 build_apk.ps1 不存在，无法继续"
    }
    $buildCode = Invoke-Native -FilePath "powershell.exe" -Arguments @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", $buildScript) -AllowFail
    if ($buildCode -ne 0) {
        Fail "build_apk.ps1 执行失败，退出码 $buildCode"
    }
    foreach ($root in $searchRoots) {
        if (-not (Test-Path -LiteralPath $root)) { continue }
        $candidate = Join-Path $root $apkName
        if (Test-Path -LiteralPath $candidate) { $apkPath = $candidate; break }
    }
    if (-not $apkPath) {
        $found = Get-ChildItem -LiteralPath $scriptDir -Recurse -Filter $apkName -File -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if ($found) { $apkPath = $found.FullName }
    }
}

if (-not $apkPath) {
    Fail "构建后仍未找到 $apkName"
}

$apkDir = Split-Path -Parent $apkPath
Write-Ok "APK: $apkPath"
Write-Info "APK 目录: $apkDir"

# ---------- 3. 收集历史 APK ----------
Write-Step "步骤 3/7 收集历史 APK 作为增量基线"

$baseApks = @()
$history = Get-ChildItem -LiteralPath $apkDir -Filter "AIStudio-v*-arm64.apk" -File -ErrorAction SilentlyContinue |
    Where-Object { $_.FullName -ne $apkPath } |
    Sort-Object LastWriteTime -Descending

foreach ($h in $history) {
    $baseApks += $h.FullName
}

if ($baseApks.Count -gt 0) {
    Write-Info ("找到 {0} 个历史 APK 作为基线:" -f $baseApks.Count)
    foreach ($b in $baseApks) { Write-Host "    $b" -ForegroundColor DarkGray }
} else {
    Write-Warn2 "未找到历史 APK，将生成全量清单（无增量补丁）"
}

# ---------- 4. 生成增量补丁与清单 ----------
Write-Step "步骤 4/7 生成 update_manifest.json 与 .aisdelta"

$distDir = Join-Path $scriptDir "release_dist"
if (Test-Path -LiteralPath $distDir) {
    Write-Info "清空 release_dist..."
    Remove-Item -LiteralPath $distDir -Recurse -Force
}
New-Item -ItemType Directory -Path $distDir -Force | Out-Null

$deltaScript = Join-Path $scriptDir "tools\apk_delta.py"
if (-not (Test-Path -LiteralPath $deltaScript)) {
    Fail "未找到 tools\apk_delta.py: $deltaScript"
}

$manifestArgs = @(
    $deltaScript,
    "manifest",
    "--apk", $apkPath,
    "--out-dir", $distDir,
    "--version", $versionName,
    "--version-code", $versionCode
)
foreach ($b in $baseApks) {
    $manifestArgs += "--base"
    $manifestArgs += $b
}

$pyCode = Invoke-Native -FilePath $py -Arguments $manifestArgs -AllowFail
if ($pyCode -ne 0) {
    Fail "apk_delta.py manifest 执行失败，退出码 $pyCode"
}

# 校验 apk_delta.py 是否已输出 APK（未输出时兜底复制）
$distApk = Join-Path $distDir $apkName
if (-not (Test-Path -LiteralPath $distApk)) {
    Copy-Item -LiteralPath $apkPath -Destination $distApk -Force
}
Write-Ok "已就绪 release_dist APK: $distApk"

$manifestPath = Join-Path $distDir "update_manifest.json"
if (-not (Test-Path -LiteralPath $manifestPath)) {
    Fail "未生成 update_manifest.json: $manifestPath"
}
Write-Ok "已生成 update_manifest.json"

$distFiles = Get-ChildItem -LiteralPath $distDir -File | Sort-Object Name
Write-Info ("release_dist 文件列表 ({0} 个):" -f $distFiles.Count)
foreach ($f in $distFiles) {
    Write-Host ("    {0}  ({1:N0} bytes)" -f $f.Name, $f.Length) -ForegroundColor DarkGray
}

# ---------- 5. 仓库检查 / 创建 ----------
Write-Step "步骤 5/7 检查 GitHub 仓库"

$repoExists = $false
$repoCheckCode = Invoke-Native -FilePath $gh -Arguments @("repo", "view", $RepoFullName, "--json", "name") -AllowFail
if ($repoCheckCode -eq 0) {
    $repoExists = $true
    Write-Ok "仓库已存在: $RepoFullName"
} else {
    Write-Warn2 "仓库不存在: $RepoFullName"
}

if (-not $repoExists) {
    if (-not $CreateRepoIfMissing) {
        Fail "仓库 $RepoFullName 不存在。请先创建，或使用 -CreateRepoIfMissing 参数自动创建。"
    }
    Write-Info "正在创建公开仓库 $RepoFullName ..."
    $createCode = Invoke-Native -FilePath $gh -Arguments @(
        "repo", "create", $RepoFullName,
        "--public",
        "--source", ".",
        "--remote", "origin",
        "--push"
    ) -AllowFail
    if ($createCode -ne 0) {
        Fail "创建仓库失败，退出码 $createCode"
    }
    Write-Ok "仓库创建并推送成功: $RepoFullName"
}

# ---------- 6. 发布说明 ----------
Write-Step "步骤 6/7 准备发布说明"

if ([string]::IsNullOrWhiteSpace($Notes)) {
    $now = Get-Date -Format "yyyy-MM-dd HH:mm:ss"
    $lines = @()
    $lines += "AI Studio Android v$versionName"
    $lines += ""
    $lines += "- versionName: $versionName"
    $lines += "- versionCode: $versionCode"
    $lines += "- 构建时间: $now"
    $lines += "- 架构: arm64-v8a"
    $lines += ""
    $lines += "### 发布文件"
    foreach ($f in $distFiles) {
        $lines += "- $($f.Name)"
    }
    $Notes = ($lines -join "`n")
    Write-Info "已自动生成发布说明"
} else {
    Write-Info "使用自定义发布说明"
}

$notesFile = Join-Path $env:TEMP ("aistudio_release_notes_{0}.md" -f $versionName)
Set-Content -LiteralPath $notesFile -Value $Notes -Encoding UTF8
Write-Info "发布说明已写入: $notesFile"

# ---------- 7. 创建 / 更新 Release ----------
Write-Step "步骤 7/7 发布 GitHub Release ($tagName)"

$tagExists = $false
$tagCheckCode = Invoke-Native -FilePath $gh -Arguments @("release", "view", $tagName, "--repo", $RepoFullName) -AllowFail
if ($tagCheckCode -eq 0) {
    $tagExists = $true
    Write-Warn2 "Release $tagName 已存在，将使用 --clobber 覆盖上传"
} else {
    Write-Info "Release $tagName 不存在，将新建"
}

$releaseUrl = ""

if ($tagExists) {
    $uploadArgs = @("release", "upload", $tagName)
    foreach ($f in $distFiles) {
        $uploadArgs += $f.FullName
    }
    $uploadArgs += "--clobber"
    $uploadArgs += "--repo"
    $uploadArgs += $RepoFullName

    $uploadCode = Invoke-Native -FilePath $gh -Arguments $uploadArgs -AllowFail
    if ($uploadCode -ne 0) {
        Fail "上传 Release 资产失败，退出码 $uploadCode"
    }
    Write-Ok "已覆盖上传 Release 资产"

    # 更新发布说明
    $editCode = Invoke-Native -FilePath $gh -Arguments @(
        "release", "edit", $tagName,
        "--notes-file", $notesFile,
        "--repo", $RepoFullName
    ) -AllowFail
    if ($editCode -ne 0) {
        Write-Warn2 "更新 Release 说明失败，退出码 $editCode（不影响资产上传）"
    } else {
        Write-Ok "已更新 Release 说明"
    }

    $urlOut = & $gh release view $tagName --repo $RepoFullName --json url --jq ".url" 2>$null
    if ($LASTEXITCODE -eq 0 -and $urlOut) {
        $releaseUrl = ($urlOut | Select-Object -First 1).ToString().Trim()
    }
} else {
    $createArgs = @(
        "release", "create", $tagName
    )
    foreach ($f in $distFiles) {
        $createArgs += $f.FullName
    }
    $createArgs += "--title"
    $createArgs += "AI Studio v$versionName"
    $createArgs += "--notes-file"
    $createArgs += $notesFile
    $createArgs += "--repo"
    $createArgs += $RepoFullName

    $createCode = Invoke-Native -FilePath $gh -Arguments $createArgs -AllowFail
    if ($createCode -ne 0) {
        Fail "创建 Release 失败，退出码 $createCode"
    }
    Write-Ok "Release $tagName 创建成功"

    $urlOut = & $gh release view $tagName --repo $RepoFullName --json url --jq ".url" 2>$null
    if ($LASTEXITCODE -eq 0 -and $urlOut) {
        $releaseUrl = ($urlOut | Select-Object -First 1).ToString().Trim()
    }
}

# ---------- 完成 ----------
Write-Host ""
Write-Host "============================================================" -ForegroundColor Green
Write-Host "  发布完成" -ForegroundColor Green
Write-Host "============================================================" -ForegroundColor Green
Write-Host "  版本:      v$versionName (code $versionCode)" -ForegroundColor Green
Write-Host "  仓库:      $RepoFullName" -ForegroundColor Green
Write-Host "  Tag:       $tagName" -ForegroundColor Green
if (-not [string]::IsNullOrWhiteSpace($releaseUrl)) {
    Write-Host "  Release:   $releaseUrl" -ForegroundColor Green
} else {
    Write-Host "  Release:   https://github.com/$RepoFullName/releases/tag/$tagName" -ForegroundColor Green
}
Write-Host "  产物目录:  $distDir" -ForegroundColor Green
Write-Host "============================================================" -ForegroundColor Green

# 清理临时说明文件
if (Test-Path -LiteralPath $notesFile) {
    Remove-Item -LiteralPath $notesFile -Force -ErrorAction SilentlyContinue
}

exit 0
