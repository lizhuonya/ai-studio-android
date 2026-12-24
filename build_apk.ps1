#requires -Version 5.1
<#
    build_apk.ps1
    构建 Release APK 并将产物归档到项目根目录：AIStudio-v<versionName>-arm64.apk
    仅保留最新 3 个历史归档包（供多基线增量补丁使用）。
    兼容 Windows PowerShell 5.1，不使用 && 或 || 逻辑连接符。
#>

$ErrorActionPreference = "Stop"

try {
    [Console]::OutputEncoding = [System.Text.Encoding]::UTF8
} catch {
    # 忽略控制台编码设置失败
}

function Write-Log {
    param(
        [Parameter(Mandatory = $true)][string]$Message,
        [ValidateSet("信息", "步骤", "成功", "警告", "错误")][string]$Level = "信息"
    )
    $stamp = Get-Date -Format "HH:mm:ss"
    switch ($Level) {
        "步骤" { Write-Host ("[" + $stamp + "][步骤] " + $Message) -ForegroundColor Cyan }
        "成功" { Write-Host ("[" + $stamp + "][成功] " + $Message) -ForegroundColor Green }
        "警告" { Write-Host ("[" + $stamp + "][警告] " + $Message) -ForegroundColor Yellow }
        "错误" { Write-Host ("[" + $stamp + "][错误] " + $Message) -ForegroundColor Red }
        default { Write-Host ("[" + $stamp + "][信息] " + $Message) -ForegroundColor Gray }
    }
}

# ------------------------------------------------------------
# 1. 工具链环境变量
# ------------------------------------------------------------
$toolRoot = "F:\AndroidToolchain"

$env:JAVA_HOME = Join-Path $toolRoot "jdk-17"
$env:ANDROID_HOME = Join-Path $toolRoot "android-sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME

$gradleBin = Join-Path $toolRoot "gradle-8.7\bin\gradle.bat"

Write-Log -Level "步骤" -Message ("工具链根目录: " + $toolRoot)
Write-Log -Message ("JAVA_HOME        = " + $env:JAVA_HOME)
Write-Log -Message ("ANDROID_HOME     = " + $env:ANDROID_HOME)
Write-Log -Message ("ANDROID_SDK_ROOT = " + $env:ANDROID_SDK_ROOT)
Write-Log -Message ("Gradle           = " + $gradleBin)

$javaBin = Join-Path $env:JAVA_HOME "bin"
if (Test-Path -LiteralPath $javaBin) {
    $env:Path = $javaBin + ";" + $env:Path
    Write-Log -Message ("已加入 PATH: " + $javaBin)
} else {
    Write-Log -Level "警告" -Message ("未找到 JDK 目录: " + $javaBin)
}

$platformToolsDir = Join-Path $env:ANDROID_HOME "platform-tools"
if (Test-Path -LiteralPath $platformToolsDir) {
    $env:Path = $platformToolsDir + ";" + $env:Path
}

if (-not (Test-Path -LiteralPath $gradleBin)) {
    Write-Log -Level "错误" -Message ("Gradle 可执行文件不存在: " + $gradleBin)
    exit 1
}

# ------------------------------------------------------------
# 2. 定位工程根目录并读取 versionName
# ------------------------------------------------------------
$projectRoot = $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($projectRoot)) {
    $projectRoot = (Get-Location).Path
}
Write-Log -Message ("工程根目录: " + $projectRoot)

$gradleKtsPath = Join-Path $projectRoot "app\build.gradle.kts"
if (-not (Test-Path -LiteralPath $gradleKtsPath)) {
    Write-Log -Level "错误" -Message ("未找到构建脚本: " + $gradleKtsPath)
    exit 1
}

$gradleKtsContent = Get-Content -LiteralPath $gradleKtsPath -Raw -Encoding UTF8

$versionName = ""
if ($gradleKtsContent -match '(?m)^\s*versionName\s*=?\s*"([^"]+)"') {
    $versionName = $Matches[1].Trim()
}

if ([string]::IsNullOrWhiteSpace($versionName)) {
    if ($gradleKtsContent -match 'versionName\s*=?\s*"([^"]+)"') {
        $versionName = $Matches[1].Trim()
    }
}

if ([string]::IsNullOrWhiteSpace($versionName)) {
    Write-Log -Level "错误" -Message "无法从 app\build.gradle.kts 中解析 versionName"
    exit 1
}

if ($versionName -notmatch '^[0-9A-Za-z][0-9A-Za-z\.\-_]*$') {
    Write-Log -Level "错误" -Message ("versionName 含有非法字符，无法作为文件名: " + $versionName)
    exit 1
}

Write-Log -Level "成功" -Message ("解析到 versionName = " + $versionName)

# ------------------------------------------------------------
# 3. 执行 Gradle Release 构建
# ------------------------------------------------------------
Write-Log -Level "步骤" -Message "开始执行 Gradle Release 构建（assembleRelease --no-daemon）..."

$buildExitCode = 1
Push-Location -LiteralPath $projectRoot
try {
    & $gradleBin assembleRelease --no-daemon
    $buildExitCode = $LASTEXITCODE
} finally {
    Pop-Location
}

if ($buildExitCode -ne 0) {
    Write-Log -Level "错误" -Message ("Gradle 构建失败，退出码: " + $buildExitCode)
    exit $buildExitCode
}

Write-Log -Level "成功" -Message "Gradle Release 构建完成"

# ------------------------------------------------------------
# 4. 校验产物并归档到根目录
# ------------------------------------------------------------
$builtApk = Join-Path $projectRoot "app\build\outputs\apk\release\app-release.apk"
if (-not (Test-Path -LiteralPath $builtApk)) {
    Write-Log -Level "错误" -Message ("未找到构建产物: " + $builtApk)
    exit 1
}

$targetApkName = "AIStudio-v" + $versionName + "-arm64.apk"
$targetApk = Join-Path $projectRoot $targetApkName

Copy-Item -LiteralPath $builtApk -Destination $targetApk -Force
(Get-Item -LiteralPath $targetApk).LastWriteTime = Get-Date

Write-Log -Level "成功" -Message ("已归档构建产物: " + $targetApk)

# ------------------------------------------------------------
# 5. 清理旧归档包，仅保留最新 3 个
# ------------------------------------------------------------
Write-Log -Level "步骤" -Message "清理历史归档包（仅保留最新 3 个）..."

$keepCount = 3
$archives = @(Get-ChildItem -LiteralPath $projectRoot -Filter "AIStudio-v*-arm64.apk" -File |
    Sort-Object -Property LastWriteTime -Descending)

if ($archives.Count -gt $keepCount) {
    $staleItems = @($archives | Select-Object -Skip $keepCount)
    foreach ($item in $staleItems) {
        try {
            Remove-Item -LiteralPath $item.FullName -Force
            Write-Log -Message ("已删除旧包: " + $item.Name + "（" + $item.LastWriteTime.ToString("yyyy-MM-dd HH:mm:ss") + "）")
        } catch {
            Write-Log -Level "警告" -Message ("删除旧包失败: " + $item.Name + " -> " + $_.Exception.Message)
        }
    }
} else {
    Write-Log -Message ("当前归档包共 " + $archives.Count + " 个，无需清理")
}

# ------------------------------------------------------------
# 6. 输出保留清单
# ------------------------------------------------------------
$remaining = @(Get-ChildItem -LiteralPath $projectRoot -Filter "AIStudio-v*-arm64.apk" -File |
    Sort-Object -Property LastWriteTime -Descending)

Write-Log -Level "步骤" -Message "当前保留的归档包："
foreach ($item in $remaining) {
    Write-Log -Message ("  - " + $item.Name + "  (" + $item.LastWriteTime.ToString("yyyy-MM-dd HH:mm:ss") + ")")
}

Write-Log -Level "成功" -Message ("构建流程结束，版本 " + $versionName + "，归档文件 " + $targetApkName)
exit 0
