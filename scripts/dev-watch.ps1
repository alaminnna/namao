<#
.SYNOPSIS
    Watch Namao sources and auto-deploy changed builds to the Pixel 6.

.DESCRIPTION
    Start with:  .\scripts\dev-watch.ps1

    Behaviour:
    * Performs an initial build + install + launch, then watches sources.
    * Polls file timestamps every second (Windows-friendly, no event
      registration needed) and coalesces bursts of editor writes with a
      debounce window, so saving several files triggers ONE build.
    * Runs deploy synchronously via a child powershell.exe process, so
      builds never overlap. Edits made during a build are picked up on
      the next pass.
    * A failed compile deploys nothing; the watcher keeps running and
      shows the Gradle errors in this terminal.
    * Press Ctrl+C to stop.

    Watched: app/src/** plus Gradle build files. Build output folders
    (app/build, .gradle, .git) are excluded so builds never self-trigger.

    Compose note: true Compose Live Edit/hot reload requires Android
    Studio; the supported CLI path is incremental build + install +
    launch, which is what this watcher automates.

.PARAMETER Serial
    Android device serial. Default: 1C251FDF600L62 (Pixel 6).

.PARAMETER AdbPath
    Path to adb.exe. Default: user-specified SDK platform-tools.

.PARAMETER DebounceSeconds
    Quiet period after the last detected change before building.
    Default: 1.5

.PARAMETER NoInitialDeploy
    Skip the initial build/install; only react to future changes.
#>
[CmdletBinding()]
param(
    [string]$Serial          = "1C251FDF600L62",
    [string]$AdbPath         = "C:\Users\Administrator\AppData\Local\Android\Sdk\platform-tools\adb.exe",
    [double]$DebounceSeconds = 1.5,
    [switch]$NoInitialDeploy
)

$ErrorActionPreference = "Continue"
$repoRoot    = Split-Path -Parent $PSScriptRoot
$installPath = Join-Path $PSScriptRoot "dev-install.ps1"

function Write-Watch([string]$msg) { Write-Host "[watch] $(Get-Date -Format 'HH:mm:ss') $msg" -ForegroundColor Magenta }

# Paths watched for changes (files and directories may be mixed).
$watchPaths = @(
    (Join-Path $repoRoot "app\src"),
    (Join-Path $repoRoot "app\build.gradle.kts"),
    (Join-Path $repoRoot "build.gradle.kts"),
    (Join-Path $repoRoot "settings.gradle.kts"),
    (Join-Path $repoRoot "gradle.properties"),
    (Join-Path $repoRoot "gradle")
)

function Get-Snapshot {
    $map = @{}
    foreach ($p in $watchPaths) {
        if (-not (Test-Path -LiteralPath $p)) { continue }
        $item = Get-Item -LiteralPath $p
        $files = if ($item.PSIsContainer) {
            Get-ChildItem -LiteralPath $p -Recurse -File -ErrorAction SilentlyContinue
        } else { @($item) }
        foreach ($f in $files) {
            # Exclude build outputs and VCS internals anywhere below the path.
            if ($f.FullName -match '\\build\\' -or $f.FullName -match '\\\.gradle\\' -or $f.FullName -match '\\\.git\\') { continue }
            $map[$f.FullName] = "{0}:{1}" -f $f.LastWriteTimeUtc.Ticks, $f.Length
        }
    }
    return ,$map
}

function Get-ChangedFiles($before, $after) {
    $changed = @()
    foreach ($k in $after.Keys) {
        if (-not $before.ContainsKey($k) -or $before[$k] -ne $after[$k]) { $changed += $k }
    }
    foreach ($k in $before.Keys) {
        if (-not $after.ContainsKey($k)) { $changed += $k }
    }
    return $changed
}

function Invoke-Deploy {
    # Child process: isolates exit codes and guarantees no overlapping builds.
    $pwsh = Join-Path $PSHOME "powershell.exe"
    & $pwsh -NoProfile -ExecutionPolicy Bypass -File $installPath -Serial $Serial -AdbPath $AdbPath | Out-Host
    return $LASTEXITCODE
}

Write-Watch "Watching Namao sources for changes on device $Serial. Ctrl+C to stop."
Write-Watch "Debounce: ${DebounceSeconds}s. Watched: app/src, Gradle build files."

if (-not $NoInitialDeploy) {
    Write-Watch "Initial deploy ..."
    $code = Invoke-Deploy
    if ($code -ne 0) {
        Write-Watch "Initial deploy failed (exit $code). Fix the error above; watcher stays active."
    } else {
        Write-Watch "Initial deploy complete."
    }
}

$baseline = Get-Snapshot

try {
    while ($true) {
        Start-Sleep -Milliseconds 1000
        $current = Get-Snapshot
        $changed = Get-ChangedFiles $baseline $current
        if ($changed.Count -eq 0) { continue }

        # Debounce: wait until the tree is quiet for DebounceSeconds.
        $lastChange = Get-Date
        $pending = $current
        while ($true) {
            Start-Sleep -Milliseconds 500
            $next = Get-Snapshot
            if ((Get-ChangedFiles $pending $next).Count -gt 0) {
                $pending = $next
                $lastChange = Get-Date
            }
            if (((Get-Date) - $lastChange).TotalSeconds -ge $DebounceSeconds) { break }
        }

        $shown = $changed | Select-Object -First 10
        Write-Watch ("Change detected ({0} file(s)): {1}" -f $changed.Count, (($shown | ForEach-Object { Split-Path $_ -Leaf }) -join ", "))
        if ($changed.Count -gt 10) { Write-Watch ("... and {0} more" -f ($changed.Count - 10)) }

        $code = Invoke-Deploy
        if ($code -eq 0) {
            Write-Watch "Deploy OK. Watching for next change ..."
        } else {
            Write-Watch "Deploy failed (exit $code); nothing installed. Fix the error and save again."
        }

        # Re-baseline after deploy: edits made during the build become the
        # new baseline if deploy succeeded; if files changed mid-build,
        # the snapshot below already includes them, so reset to it and let
        # the next loop detect any FURTHER edits. To avoid silently
        # skipping mid-build edits, compare against pre-build baseline:
        $afterDeploy = Get-Snapshot
        $midBuild = Get-ChangedFiles $pending $afterDeploy
        if ($midBuild.Count -gt 0) {
            Write-Watch "Changes arrived during build; redeploying ..."
            $baseline = $afterDeploy
            $code2 = Invoke-Deploy
            if ($code2 -eq 0) { Write-Watch "Redeploy OK." } else { Write-Watch "Redeploy failed (exit $code2)." }
            $baseline = Get-Snapshot
        } else {
            $baseline = $afterDeploy
        }
    }
}
catch {
    Write-Watch "Watcher stopped."
}
