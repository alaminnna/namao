<#
.SYNOPSIS
    Build, install, and launch the debug app on the target Pixel 6.

.DESCRIPTION
    1. Verifies JAVA_HOME (falls back to the installed JDK 25 path for this
       session only; no machine configuration is changed).
    2. Verifies the target device serial is connected and authorized.
    3. Runs an incremental `gradlew.bat assembleDebug`. If compilation
       fails, NOTHING is deployed.
    4. Installs the APK with `adb -s <serial> install -r` (keeps app data).
    5. Launches MainActivity on the device.

    NOTE on "live edit": This is a Jetpack Compose project. Compose Live
    Edit / hot reload is an Android Studio IDE feature only; there is no
    supported CLI equivalent. The fastest supported CLI workflow is this
    incremental build + install + launch cycle, which Gradle's Kotlin
    incremental compilation and configuration cache keep short.

.PARAMETER Serial
    Android device serial to target. Default: 1C251FDF600L62 (Pixel 6).

.PARAMETER AdbPath
    Path to adb.exe. Default: user-specified SDK platform-tools.

.PARAMETER SkipBuild
    Reuse the existing app-debug.apk instead of rebuilding.

.PARAMETER NoLaunch
    Install only; do not launch the app afterwards.
#>
[CmdletBinding()]
param(
    [string]$Serial  = "1C251FDF600L62",
    [string]$AdbPath = "C:\Users\Administrator\AppData\Local\Android\Sdk\platform-tools\adb.exe",
    [switch]$SkipBuild,
    [switch]$NoLaunch
)

$ErrorActionPreference = "Continue"
$repoRoot = Split-Path -Parent $PSScriptRoot

# Launcher component: applicationId from app/build.gradle.kts,
# activity from app/src/main/AndroidManifest.xml (.MainActivity).
$packageName  = "com.alaminnna.namao.dlmgrx"
$activityName = "com.example.MainActivity"
# ABI splits are enabled: the APK is app-<abi>-debug.apk; resolved below
# against the device ABI after the build. Kept as the universal fallback name.
$apkPath      = Join-Path $repoRoot "app\build\outputs\apk\debug\app-debug.apk"

function Resolve-DebugApk([string]$Serial) {
    $abi = (& $AdbPath -s $Serial shell getprop ro.product.cpu.abi 2>$null | Out-String).Trim()
    $candidates = Get-ChildItem (Join-Path $repoRoot "app\build\outputs\apk\debug") -Filter "*.apk" -ErrorAction SilentlyContinue
    $match = $candidates | Where-Object { $_.Name -like "*$abi*" } | Select-Object -First 1
    if ($match) { return $match.FullName }
    $universal = $candidates | Where-Object { $_.Name -eq "app-debug.apk" } | Select-Object -First 1
    if ($universal) { return $universal.FullName }
    return $apkPath
}

function Write-Step([string]$msg) { Write-Host "[dev-install] $(Get-Date -Format 'HH:mm:ss') $msg" -ForegroundColor Cyan }

# --- Java: prefer existing JAVA_HOME, else the known local JDK (session-local only).
if (-not $env:JAVA_HOME -or -not (Test-Path -LiteralPath $env:JAVA_HOME)) {
    $fallbackJdk = "C:\Program Files\Java\jdk-25.0.2"
    if (Test-Path -LiteralPath $fallbackJdk) {
        $env:JAVA_HOME = $fallbackJdk
        Write-Step "JAVA_HOME not set; using $fallbackJdk for this session."
    }
}

# --- Device check: fail fast before building.
Write-Step "Checking device $Serial ..."
if (-not (Test-Path -LiteralPath $AdbPath)) {
    Write-Host "[dev-install] ERROR: adb.exe not found at $AdbPath" -ForegroundColor Red
    exit 1
}
$stateRaw = @(& $AdbPath -s $Serial get-state 2>$null | ForEach-Object { $_.ToString() })
$state = if ($stateRaw.Count -gt 0) { $stateRaw[0].Trim() } else { "" }
if ($LASTEXITCODE -ne 0 -or $state -ne "device") {
    Write-Host "[dev-install] ERROR: Device $Serial not ready (state: '$state'). Run .\scripts\device-check.ps1 for details." -ForegroundColor Red
    exit 1
}
Write-Step "Device $Serial ready."

# --- Build (incremental). Abort on failure: never deploy a broken build.
if (-not $SkipBuild) {
    Write-Step "Building debug APK (incremental) ..."
    Push-Location $repoRoot
    try {
        & (Join-Path $repoRoot "gradlew.bat") assembleDebug --console=plain
        $gradleExit = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    if ($gradleExit -ne 0) {
        Write-Host "[dev-install] ERROR: Gradle build failed (exit $gradleExit). Nothing deployed." -ForegroundColor Red
        exit 1
    }
}

$apkPath = Resolve-DebugApk $Serial
if (-not (Test-Path -LiteralPath $apkPath)) {
    Write-Host "[dev-install] ERROR: APK not found at $apkPath" -ForegroundColor Red
    exit 1
}

# --- Install on the pinned serial only (never a different device).
Write-Step "Installing APK on $Serial ..."
$installOut = & $AdbPath -s $Serial install -r $apkPath 2>&1
$installOut | ForEach-Object { Write-Host "             $_" }
if ($LASTEXITCODE -ne 0 -or ($installOut -join "`n") -notmatch "Success") {
    Write-Host "[dev-install] ERROR: APK install failed on $Serial." -ForegroundColor Red
    exit 1
}
Write-Step "Install succeeded."

# --- Launch.
if (-not $NoLaunch) {
    Write-Step "Launching $packageName/$activityName ..."
    $launchOut = & $AdbPath -s $Serial shell am start -W -n "$packageName/$activityName" 2>&1
    $launchOut | ForEach-Object { Write-Host "             $_" }
    if (($launchOut -join "`n") -match "Error|Exception") {
        Write-Host "[dev-install] WARNING: launch command reported an error (see above). App is installed; launch it manually from the launcher." -ForegroundColor Yellow
    } else {
        Write-Step "Launched."
    }
}

Write-Host "[dev-install] Done." -ForegroundColor Green
exit 0
