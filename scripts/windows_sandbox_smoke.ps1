param(
    [Parameter(Mandatory = $false)]
    [string] $ZipPath = "dist/ansimuz-windows-x64.zip",

    [Parameter(Mandatory = $false)]
    [string] $ExtractDir = "$env:TEMP\ansimuz-sandbox-smoke",

    [Parameter(Mandatory = $false)]
    [switch] $GenerateWsb,

    [Parameter(Mandatory = $false)]
    [string] $WsbOut = "dist/ansimuz-sandbox.wsb",

    [Parameter(Mandatory = $false)]
    [string] $LiveUrl = ""
)

$ErrorActionPreference = 'Stop'

if ($GenerateWsb) {
    $pkgFolder = (Resolve-Path (Split-Path -Parent $ZipPath)).Path
    $zipName = Split-Path -Leaf $ZipPath
    $wsb = @"
<Configuration>
  <Networking>Enable</Networking>
  <MappedFolders>
    <MappedFolder>
      <HostFolder>$pkgFolder</HostFolder>
      <SandboxFolder>C:\ANSImuzDist</SandboxFolder>
      <ReadOnly>true</ReadOnly>
    </MappedFolder>
  </MappedFolders>
  <LogonCommand>
    <Command>powershell -ExecutionPolicy Bypass -Command "Expand-Archive C:\ANSImuzDist\$zipName -DestinationPath C:\ANSImuz -Force; \$env:PATH = \"\$env:SystemRoot\System32\"; C:\ANSImuz\ansimuz.exe --self-test"</Command>
  </LogonCommand>
</Configuration>
"@
    New-Item -ItemType Directory -Force (Split-Path -Parent $WsbOut) | Out-Null
    Set-Content -Path $WsbOut -Value $wsb -Encoding Ascii
    Write-Host "Generated Windows Sandbox file at $WsbOut"
    exit 0
}

if (-not (Test-Path $ZipPath)) {
    throw "Release archive not found at $ZipPath"
}

if (Test-Path $ExtractDir) {
    Remove-Item -Recurse -Force $ExtractDir
}
Expand-Archive $ZipPath -DestinationPath $ExtractDir -Force

$exe = Join-Path $ExtractDir "ansimuz.exe"
if (-not (Test-Path $exe)) {
    throw "Missing ansimuz.exe in extracted archive"
}

$origPath = $env:PATH
try {
    $env:PATH = "$env:SystemRoot\System32"
    $env:ANSIMUZ_DATA_DIR = $ExtractDir
    & $exe --self-test
    if ($LASTEXITCODE -ne 0) {
        throw "ansimuz.exe --self-test failed under minimal PATH with exit code $LASTEXITCODE"
    }

    if (-not [string]::IsNullOrWhiteSpace($LiveUrl)) {
        $python = Join-Path $ExtractDir "python.exe"
        if (-not (Test-Path $python)) {
            Write-Host "Skipping live URL python probe because embedded python.exe is absent"
        } else {
            & $python -c "import sys; sys.path.insert(0, r'$ExtractDir\backend'); import bridge; res = bridge.resolve_stream(r'$LiveUrl'); print('Live resolved:', res.get('acodec'), res.get('js_runtime'), bool(res.get('url')))"
            if ($LASTEXITCODE -ne 0) {
                throw "Live stream probe failed"
            }
        }
    }
} finally {
    $env:PATH = $origPath
    Remove-Item Env:ANSIMUZ_DATA_DIR -ErrorAction SilentlyContinue
}

Write-Host "Windows Sandbox smoke test passed in $ExtractDir"

