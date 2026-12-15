param([Parameter(Mandatory)][string]$Destination)
$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$ProgressPreference = 'SilentlyContinue'

if (Test-Path -LiteralPath (Join-Path $Destination 'bin\java.exe')) { return }
$parent = Split-Path $Destination -Parent
$null = New-Item -ItemType Directory -Path $parent -Force
$temp = Join-Path $parent ('temurin-' + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $temp
try {
    $metadata = 'https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jre&os=windows&vendor=eclipse'
    $assets = Invoke-RestMethod -Uri $metadata -TimeoutSec 30
    $asset = $assets[0].binary.package
    $link = [Uri]$asset.link
    if ($link.Scheme -ne 'https' -or $link.Host -ne 'github.com' -or
        !$link.AbsolutePath.StartsWith('/adoptium/temurin21-binaries/releases/download/') -or $asset.checksum -notmatch '^[0-9a-fA-F]{64}$') {
        throw 'The Adoptium download metadata is invalid.'
    }
    $zip = Join-Path $temp 'java.zip'
    Invoke-WebRequest -Uri $link -UseBasicParsing -OutFile $zip -TimeoutSec 150
    if ((Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash -ne $asset.checksum) {
        throw 'The Java download checksum does not match.'
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $extracted = Join-Path $temp 'java'
    [IO.Compression.ZipFile]::ExtractToDirectory($zip, $extracted)
    $runtime = Get-ChildItem -LiteralPath $extracted -Directory | Where-Object {
        Test-Path -LiteralPath (Join-Path $_.FullName 'bin\java.exe')
    } | Select-Object -First 1
    if (!$runtime) { throw 'java.exe is missing from the downloaded archive.' }
    if (Test-Path -LiteralPath $Destination) {
        throw 'The Java cache directory already exists but does not contain java.exe.'
    }
    Move-Item -LiteralPath $runtime.FullName -Destination $Destination
} finally {
    $resolved = (Resolve-Path -LiteralPath $temp -ErrorAction SilentlyContinue).Path
    if ($resolved -and $resolved -eq [IO.Path]::GetFullPath($temp)) {
        Remove-Item -LiteralPath $resolved -Recurse -Force
    }
}
