<#
.SYNOPSIS
  Builds libnamao_mdm.so (the vendored Rust mdm-engine, native/) for Android
  ABIs with cargo-ndk and copies the libraries into app/src/main/jniLibs/.

.DESCRIPTION
  Prerequisites: Rust (MSVC toolchain, Android targets installed), Android SDK
  with NDK 28.2.13676358, CMake + Ninja + Perl on PATH (aws-lc-sys builds its
  C sources for Android targets; the script downloads the SDK CMake package
  when cmake is missing). Same toolchain shape upstream Mister Download
  Manager's Android build documents (android/README.md).

.PARAMETER Abis
  Comma-separated Android ABIs. Default: arm64-v8a,x86_64 (phones + emulator).
  Add armeabi-v7a for 32-bit devices.

.EXAMPLE
  powershell -File scripts\build-mdm-android.ps1
  powershell -File scripts\build-mdm-android.ps1 -Abis arm64-v8a,armeabi-v7a,x86_64
#>
param(
    [string]$Abis = "arm64-v8a,x86_64"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$nativeDir = Join-Path $root "native"
$jniLibs = Join-Path $root "app/src/main/jniLibs"

function Find-SdkDir {
    $candidates = @()
    if ($env:ANDROID_HOME) { $candidates += $env:ANDROID_HOME }
    if ($env:ANDROID_SDK_ROOT) { $candidates += $env:ANDROID_SDK_ROOT }
    $localProps = Join-Path $root "local.properties"
    if (Test-Path $localProps) {
        $line = Get-Content $localProps | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
        if ($line) { $candidates += ($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\' }
    }
    $candidates += (Join-Path $env:LOCALAPPDATA "Android\Sdk")
    $candidates += "M:\Program\android studio\data"
    foreach ($candidate in $candidates) {
        if ($candidate -and (Test-Path (Join-Path $candidate "platform-tools"))) { return $candidate }
    }
    throw "Android SDK not found (looked in ANDROID_HOME, local.properties, %LOCALAPPDATA%\Android\Sdk)."
}

function Find-NdkDir {
    if ($env:ANDROID_NDK_HOME -and (Test-Path (Join-Path $env:ANDROID_NDK_HOME "source.properties"))) {
        return $env:ANDROID_NDK_HOME
    }
    foreach ($sdk in @((Find-SdkDir), (Join-Path $env:LOCALAPPDATA "Android\Sdk"))) {
        $ndkRoot = Join-Path $sdk "ndk"
        $pinned = Join-Path $ndkRoot "28.2.13676358"
        if (Test-Path (Join-Path $pinned "source.properties")) { return $pinned }
        $latest = Get-ChildItem $ndkRoot -Directory -ErrorAction SilentlyContinue |
            Sort-Object Name -Descending | Select-Object -First 1
        if ($latest) { return $latest.FullName }
    }
    throw "Android NDK not found. Install NDK 28.2.13676358 (sdkmanager `"ndk;28.2.13676358`" or Android Studio)."
}

# --- Toolchain checks -------------------------------------------------------
Write-Host "==> Checking Rust Android targets (MSVC toolchain)"
$env:RUSTUP_TOOLCHAIN = "stable-x86_64-pc-windows-msvc"
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android | Out-Null
Write-Host "    rustc: $(rustc --version)"

if (-not (Get-Command cargo-ndk -ErrorAction SilentlyContinue)) {
    Write-Host "==> Installing cargo-ndk 4.1.2 (locked)"
    cargo install cargo-ndk --version 4.1.2 --locked
    if ($LASTEXITCODE -ne 0) { throw "cargo install cargo-ndk failed" }
}

$ndkDir = Find-NdkDir
Write-Host "==> NDK: $ndkDir"

# aws-lc-sys (for Android targets) builds with CMake + Ninja and uses Perl.
$sdkDir = Find-SdkDir
$cmakeInSdk = Get-ChildItem (Join-Path $sdkDir "cmake") -Directory -ErrorAction SilentlyContinue |
    Sort-Object Name -Descending | Select-Object -First 1
if (-not (Get-Command cmake -ErrorAction SilentlyContinue) -and -not $cmakeInSdk) {
    $cmakeRoot = Join-Path $sdkDir "cmake\3.31.6"
    $cmakeZip = Join-Path $env:TEMP "cmake-3.31.6-windows.zip"
    Write-Host "==> Downloading SDK CMake 3.31.6 (aws-lc-sys needs it)"
    curl.exe -L -o $cmakeZip "https://dl.google.com/android/repository/cmake-3.31.6-windows.zip"
    if ($LASTEXITCODE -ne 0) { throw "CMake download failed" }
    New-Item -ItemType Directory -Force (Join-Path $sdkDir "cmake") | Out-Null
    tar -xf $cmakeZip -C (Join-Path $sdkDir "cmake")
    Remove-Item $cmakeZip -Force -ErrorAction SilentlyContinue
    $cmakeInSdk = Get-Item $cmakeRoot -ErrorAction SilentlyContinue
}
$cmakeDir = if ($cmakeInSdk) { Join-Path $cmakeInSdk.FullName "bin" } else { $null }
if ($cmakeDir -and (Test-Path (Join-Path $cmakeDir "cmake.exe"))) {
    $env:PATH = "$cmakeDir;$env:PATH"
    Write-Host "==> CMake: $cmakeDir\cmake.exe ($(cmake --version | Select-Object -First 1))"
}
$gitPerl = "C:\Program Files\Git\usr\bin\perl.exe"
if ((Test-Path $gitPerl) -and -not (Get-Command perl -ErrorAction SilentlyContinue)) {
    $env:PATH = "C:\Program Files\Git\usr\bin;$env:PATH"
    Write-Host "==> Perl: $gitPerl"
}

# Windows + cargo-ndk: name the NDK's clang explicitly (upstream does the
# same for libmdm.so: without this, cargo-ndk's CC_<target> lacks .exe and
# build scripts fail to find the compiler).
$ndkBin = Join-Path $ndkDir "toolchains\llvm\prebuilt\windows-x86_64\bin"
$clangExe = Join-Path $ndkBin "clang.exe"
if (-not (Test-Path $clangExe)) {
    throw "NDK clang not found at $clangExe (expected a windows-x86_64 prebuilt)."
}

$tripleByAbi = @{
    "arm64-v8a"   = "aarch64-linux-android"
    "armeabi-v7a" = "armv7-linux-androideabi"
    "x86_64"      = "x86_64-linux-android"
}

Push-Location $nativeDir
try {
    foreach ($abi in ($Abis -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })) {
        $triple = $tripleByAbi[$abi]
        if (-not $triple) { throw "Unknown ABI '$abi' (known: $($tripleByAbi.Keys -join ', '))" }
        Write-Host "==> Building libnamao_mdm.so for $abi ($triple)"
        # Argument order mirrors upstream's cargoBuild task: ndk options first,
        # then `build -p <pkg> --release`, then cargo --config env overrides
        # naming the NDK compilers with .exe (Windows + cargo-ndk quirk).
        $clangPlusExe = Join-Path $ndkBin "clang++.exe"
        $ndkBinPosix = $ndkBin -replace '\\', '/'
        $cargoArgs = @(
            "ndk", "--platform", "24", "--link-libcxx-shared",
            "-t", $abi,
            "build", "-p", "namao-mdm", "--release",
            "--config", "env.CLANG_PATH.value='$ndkBinPosix/clang.exe'",
            "--config", "env.CLANG_PATH.force=true"
        )
        foreach ($key in @($triple, ($triple -replace '-', '_'))) {
            $cargoArgs += @(
                "--config", "env.CC_$key.value='$ndkBinPosix/clang.exe'",
                "--config", "env.CC_$key.force=true",
                "--config", "env.CXX_$key.value='$ndkBinPosix/clang++.exe'",
                "--config", "env.CXX_$key.force=true"
            )
        }
        & cargo @cargoArgs
        if ($LASTEXITCODE -ne 0) { throw "cargo-ndk build failed for $abi" }

        $built = Join-Path $nativeDir "target\$triple\release\libnamao_mdm.so"
        if (-not (Test-Path $built)) { throw "Built library not found at $built" }
        $destDir = Join-Path $jniLibs $abi
        New-Item -ItemType Directory -Force $destDir | Out-Null
        Copy-Item $built (Join-Path $destDir "libnamao_mdm.so") -Force
        $sizeMb = [math]::Round((Get-Item (Join-Path $destDir "libnamao_mdm.so")).Length / 1MB, 2)
        Write-Host "    -> app/src/main/jniLibs/$abi/libnamao_mdm.so ($sizeMb MB)"
        # libnamao_mdm.so links libc++_shared.so (aws-lc C++ objects): Android
        # does not provide it system-wide, so ship the NDK's copy beside it.
        $libcxx = Join-Path $ndkDir "toolchains\llvm\prebuilt\windows-x86_64\sysroot\usr\lib\$triple\libc++_shared.so"
        if (Test-Path $libcxx) {
            Copy-Item $libcxx (Join-Path $destDir "libc++_shared.so") -Force
            Write-Host "    -> app/src/main/jniLibs/$abi/libc++_shared.so"
        }
        # Strip symbols from copied native libs (AGP legacy packaging does
        # not strip them itself): llvm-strip --strip-all on both .so files.
        $llvmStrip = Join-Path $ndkDir "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"
        if (Test-Path $llvmStrip) {
            & $llvmStrip --strip-all (Join-Path $destDir "libnamao_mdm.so") (Join-Path $destDir "libc++_shared.so") 2>$null
            Write-Host "    -> stripped libnamao_mdm.so + libc++_shared.so"
        }
    }
} finally {
    Pop-Location
}
Write-Host "==> Done. Run: .\gradlew.bat assembleDebug"
