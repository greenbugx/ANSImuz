param(
    [Parameter(Mandatory = $false)]
    [string] $NdkDir = "$env:ANDROID_HOME\ndk\28.2.13676358",

    [Parameter(Mandatory = $false)]
    [string] $Version = "v0.18.0",

    [Parameter(Mandatory = $false)]
    [string] $SourceTarballSha256 = "28BCD89AA3683FD2A946537E5CE3F11CC46B5CBF3383C7561AAEF3DF5FF9F1DD",

    [Parameter(Mandatory = $false)]
    [string] $WorkDir = "$PSScriptRoot\..\build\quickjs-ng-android",

    [Parameter(Mandatory = $false)]
    [string] $OutputDir = "$PSScriptRoot\..\app\src\main\jniLibs\arm64-v8a"
)

$ErrorActionPreference = 'Stop'

if (-not (Test-Path $NdkDir)) {
    throw "Android NDK not found at: $NdkDir"
}

$toolchainFile = Join-Path $NdkDir "build\cmake\android.toolchain.cmake"
$llvmStrip = Join-Path $NdkDir "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"
$llvmReadElf = Join-Path $NdkDir "toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-readelf.exe"

if (-not (Test-Path $toolchainFile)) { throw "Missing NDK CMake toolchain: $toolchainFile" }
if (-not (Test-Path $llvmStrip)) { throw "Missing llvm-strip: $llvmStrip" }

New-Item -ItemType Directory -Force $WorkDir | Out-Null
New-Item -ItemType Directory -Force $OutputDir | Out-Null

$tarball = Join-Path $WorkDir "quickjs-ng-$Version.tar.gz"
$srcDir = Join-Path $WorkDir "src-$Version"
$buildDir = Join-Path $WorkDir "build-arm64-v8a"

if (-not (Test-Path $tarball)) {
    $url = "https://github.com/quickjs-ng/quickjs/archive/refs/tags/$Version.tar.gz"
    Write-Host "Downloading $url ..."
    curl.exe -fsSL $url -o $tarball
    if ($LASTEXITCODE -ne 0) { throw "Failed to download quickjs-ng $Version" }
}

$actualTarSha = (Get-FileHash $tarball -Algorithm SHA256).Hash.ToUpper()
if ($actualTarSha -ne $SourceTarballSha256.ToUpper()) {
    throw "Source tarball SHA-256 mismatch: expected $($SourceTarballSha256.ToUpper()), got $actualTarSha"
}

if (-not (Test-Path (Join-Path $srcDir "CMakeLists.txt"))) {
    New-Item -ItemType Directory -Force $srcDir | Out-Null
    tar -xzf $tarball -C $srcDir --strip-components=1
    if ($LASTEXITCODE -ne 0) { throw "Failed to extract tarball" }
}

if (Test-Path $buildDir) {
    Remove-Item -Recurse -Force $buildDir
}

Write-Host "Configuring quickjs-ng $Version for Android arm64-v8a (API 24, 16 KB page alignment)..."
cmake -S $srcDir -B $buildDir -G Ninja `
    "-DCMAKE_TOOLCHAIN_FILE=$toolchainFile" `
    "-DANDROID_ABI=arm64-v8a" `
    "-DANDROID_PLATFORM=android-24" `
    "-DCMAKE_BUILD_TYPE=Release" `
    "-DBUILD_SHARED_LIBS=OFF" `
    "-DQJS_BUILD_CLI_STATIC=OFF" `
    "-DQJS_ENABLE_INSTALL=OFF" `
    "-DCMAKE_EXE_LINKER_FLAGS=-Wl,-z,max-page-size=16384"
if ($LASTEXITCODE -ne 0) { throw "CMake configure failed" }

Write-Host "Building qjs_exe..."
cmake --build $buildDir --target qjs_exe --parallel
if ($LASTEXITCODE -ne 0) { throw "CMake build failed" }

$builtBinary = Join-Path $buildDir "qjs"
if (-not (Test-Path $builtBinary)) { throw "Built binary not found: $builtBinary" }

$destBinary = Join-Path $OutputDir "libqjs.so"
Copy-Item -Force $builtBinary $destBinary
& $llvmStrip --strip-unneeded $destBinary
if ($LASTEXITCODE -ne 0) { throw "llvm-strip failed" }

$size = (Get-Item $destBinary).Length
$sha256 = (Get-FileHash $destBinary -Algorithm SHA256).Hash.ToLower()

Write-Host "=== BUILT ARTIFACT ==="
Write-Host "Path: $destBinary"
Write-Host "Size: $size bytes"
Write-Host "SHA256: $sha256"
Write-Host "=== ELF HEADER ==="
& $llvmReadElf -h $destBinary | Select-String -Pattern "Class:|Type:|Machine:"
Write-Host "=== NEEDED LIBRARIES ==="
& $llvmReadElf -d $destBinary | Select-String -Pattern "NEEDED"
Write-Host "=== LOAD SEGMENT ALIGNMENT ==="
& $llvmReadElf -l $destBinary | Select-String -Pattern "LOAD" -Context 0,1

$sumsDir = Join-Path $PSScriptRoot "..\third_party\quickjs-ng"
New-Item -ItemType Directory -Force $sumsDir | Out-Null
"$sha256  libqjs.so  (quickjs-ng $Version android-arm64 API 24 NDK 28.2.13676358)" | Set-Content -Path (Join-Path $sumsDir "SHA256SUMS") -Encoding UTF8
