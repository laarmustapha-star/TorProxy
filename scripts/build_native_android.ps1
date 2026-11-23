$ErrorActionPreference = 'Stop'
$RootDir = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$CrateDir = Join-Path $RootDir 'native/engine-rs'
$OutDir = Join-Path $RootDir 'app/src/main/jniLibs'
$TargetDir = Join-Path $CrateDir 'target'
$StageDir = Join-Path $TargetDir 'torproxy-jni-stage'
$env:CARGO_TARGET_DIR = $TargetDir
$BaseRustFlags = $env:RUSTFLAGS
$NdkVersion = '26.3.11579264'
$AndroidApi = '26'

if (-not $env:ANDROID_HOME -and -not $env:ANDROID_SDK_ROOT) {
    $localProps = Join-Path $RootDir 'local.properties'
    if (Test-Path $localProps) {
        $sdkLine = Get-Content $localProps | Where-Object { $_ -like 'sdk.dir=*' } | Select-Object -First 1
        if ($sdkLine) { $env:ANDROID_HOME = $sdkLine.Substring(8).Replace('\\', '\').Replace('\:', ':') }
    }
}
$AndroidSdkPath = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (-not $AndroidSdkPath) { throw 'Set ANDROID_HOME or ANDROID_SDK_ROOT, or sdk.dir in local.properties.' }
$NdkHome = Join-Path $AndroidSdkPath "ndk/$NdkVersion"
if (-not (Test-Path $NdkHome)) { throw "Install pinned NDK $NdkVersion in Android Studio SDK Manager." }
if (-not (Get-Command cargo -ErrorAction SilentlyContinue)) { throw 'cargo is required' }
if (-not (Get-Command rustup -ErrorAction SilentlyContinue)) { throw 'rustup is required' }
$Python = if (Get-Command python -ErrorAction SilentlyContinue) { 'python' } else { 'python3' }
if (-not (Get-Command $Python -ErrorAction SilentlyContinue)) { throw 'Python 3 is required' }
$ToolchainBin = Join-Path $NdkHome 'toolchains/llvm/prebuilt/windows-x86_64/bin'
if (-not (Test-Path $ToolchainBin)) { throw "NDK LLVM toolchain not found: $ToolchainBin" }
$StripExe = Join-Path $ToolchainBin 'llvm-strip.exe'
New-Item -ItemType Directory -Force -Path $OutDir, $StageDir | Out-Null
$SourceFingerprint = & $Python (Join-Path $RootDir 'scripts/native_provenance.py') fingerprint $RootDir
if ($LASTEXITCODE -ne 0) { throw 'Could not fingerprint native sources' }
Remove-Item (Join-Path $OutDir 'torproxy-native-build.json') -ErrorAction SilentlyContinue

function Build-Target([string]$Target, [string]$Abi, [string]$Clang, [string]$Upper) {
    & rustup target add $Target
    if ($LASTEXITCODE -ne 0) { throw "rustup failed for $Target" }
    $env:RUSTFLAGS = $BaseRustFlags
    if ($Target -eq 'aarch64-linux-android' -or $Target -eq 'x86_64-linux-android') {
        $env:RUSTFLAGS = "$BaseRustFlags -C link-arg=-Wl,-z,common-page-size=16384 -C link-arg=-Wl,-z,max-page-size=16384 --cfg ANDROID_PAGE_SIZE_16K"
    }
    $linker = Join-Path $ToolchainBin $Clang
    Set-Item -Path "Env:CARGO_TARGET_@{Upper}_LINKER" -Value $linker
    $ccKey = $Target.Replace('-', '_')
    Set-Item -Path "Env:CC_$ccKey" -Value $linker
    Set-Item -Path "Env:AR_$ccKey" -Value (Join-Path $ToolchainBin 'llvm-ar.exe')
    & cargo build --manifest-path (Join-Path $CrateDir 'Cargo.toml') --target $Target --release --locked
    if ($LASTEXITCODE -ne 0) { throw "Rust build failed for $Abi; native files were not published." }
    $abiDir = Join-Path $StageDir $Abi
    New-Item -ItemType Directory -Force -Path $abiDir | Out-Null
    $outputLib = Join-Path $abiDir 'libproxyengine.so'
    Copy-Item (Join-Path $TargetDir "$Target/release/libproxyengine.so") $outputLib -Force
    & $StripExe --strip-unneeded $outputLib
    if ($LASTEXITCODE -ne 0) { throw "Stripping failed for $Abi" }
}
Build-Target 'aarch64-linux-android' 'arm64-v8a' "aarch64-linux-android@{AndroidApi}-clang.cmd" 'AARCH64_LINUX_ANDROID'
Build-Target 'armv7-linux-androideabi' 'armeabi-v7a' "armv7a-linux-androideabi@{AndroidApi}-clang.cmd" 'ARMV7_LINUX_ANDROIDEABI'
Build-Target 'x86_64-linux-android' 'x86_64' "x86_64-linux-android@{AndroidApi}-clang.cmd" 'X86_64_LINUX_ANDROID'
Build-Target 'i686-linux-android' 'x86' "i686-linux-android@{AndroidApi}-clang.cmd" 'I686_LINUX_ANDROID'
foreach ($abi in @('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64')) {
    $destination = Join-Path $OutDir $abi
    New-Item -ItemType Directory -Force -Path $destination | Out-Null
    Copy-Item (Join-Path $StageDir "$abi/libproxyengine.so") (Join-Path $destination 'libproxyengine.so') -Force
}
& $Python (Join-Path $RootDir 'scripts/native_provenance.py') record $RootDir $SourceFingerprint.Trim()
if ($LASTEXITCODE -ne 0) { throw 'Native provenance verification failed' }
Write-Host "TorProxy native Android libraries copied to $OutDir"
