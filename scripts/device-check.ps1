<#
.SYNOPSIS
    Verify the target Pixel 6 is connected and authorized over ADB.

.DESCRIPTION
    Checks the explicit ADB executable, then confirms the requested device
    serial is present in state "device" (USB debugging authorized).
    Exits 1 if the device is missing, unauthorized, or offline.

.PARAMETER Serial
    Device serial to target. Default: 1C251FDF600L62 (Pixel 6).

.PARAMETER AdbPath
    Path to adb.exe. Default is the user-specified SDK platform-tools.
#>
[CmdletBinding()]
param(
    [string]$Serial  = "1C251FDF600L62",
    [string]$AdbPath = "C:\Users\Administrator\AppData\Local\Android\Sdk\platform-tools\adb.exe"
)

$ErrorActionPreference = "Continue"

Write-Host "[device-check] ADB: $AdbPath"
if (-not (Test-Path -LiteralPath $AdbPath)) {
    Write-Host "[device-check] ERROR: adb.exe not found at that path." -ForegroundColor Red
    exit 1
}

$version = & $AdbPath version 2>&1 | Select-Object -First 1
Write-Host "[device-check] $version"

Write-Host "[device-check] Devices attached:"
$deviceLines = & $AdbPath devices -l 2>&1
$deviceLines | ForEach-Object { Write-Host "             $_" }

$serialPattern = "^" + [regex]::Escape($Serial) + "\s+(\S+)"
$match = $deviceLines | Where-Object { $_ -match $serialPattern } | Select-Object -First 1
if (-not $match) {
    Write-Host "[device-check] ERROR: Device $Serial not found. Connect the Pixel 6 via USB (or Wi-Fi ADB) and retry." -ForegroundColor Red
    exit 1
}

$state = $Matches[1]
if ($state -eq "unauthorized") {
    Write-Host "[device-check] ERROR: Device $Serial is UNAUTHORIZED. Unlock the phone and accept the 'Allow USB debugging' prompt, then re-run." -ForegroundColor Red
    exit 1
}
if ($state -ne "device") {
    Write-Host "[device-check] ERROR: Device $Serial is in state '$state' (expected 'device')." -ForegroundColor Red
    exit 1
}

Write-Host "[device-check] OK: $Serial authorized and ready." -ForegroundColor Green
Write-Host "[device-check] $match"
exit 0
