# Optional Windows camera tooling. Keep the main SDK emulator unchanged.
$ErrorActionPreference = 'Stop'
$tools = Join-Path (Split-Path $PSScriptRoot -Parent) '.tools'
New-Item -ItemType Directory -Force -Path $tools | Out-Null

function Get-CameraArtifact([string] $File, [string] $Url, [string] $Digest) {
    $path = Join-Path $tools $File
    if (!(Test-Path -LiteralPath $path)) {
        & curl.exe -fsSL --retry 2 $Url -o "$path.part"
        if ($LASTEXITCODE) { throw "Download failed for $File" }
        if ((Get-FileHash -LiteralPath "$path.part").Hash -ne $Digest) {
            throw "Checksum mismatch for $File"
        }
        Move-Item -LiteralPath "$path.part" -Destination $path
    }
    if ((Get-FileHash -LiteralPath $path).Hash -ne $Digest) {
        throw "Unexpected checksum for $path"
    }
}

$folder = Join-Path $tools 'em34'
if (!(Test-Path -LiteralPath (Join-Path $folder 'emulator\emulator.exe'))) {
    Get-CameraArtifact 'em34.zip' 'https://dl.google.com/android/repository/emulator-windows_x64-12038310.zip' 'fbc546728e5c08924b2b0a7f1922df0696fde440f44ceaf5da908942774dd1b3'
    New-Item -ItemType Directory -Force -Path $folder | Out-Null
    & tar.exe -xf (Join-Path $tools 'em34.zip') -C $folder
    if ($LASTEXITCODE) { throw 'Emulator extraction failed.' }
}
Get-CameraArtifact 'ar53.apk' 'https://github.com/google-ar/arcore-android-sdk/releases/download/1.53.0/Google_Play_Services_for_AR_1.53.0_x86_for_emulator.apk' '811a2d8204451ccfd838855f3110e3a51251b53719cd5741d3aca45eff0dc02e'
Write-Output 'Camera tools ready. The camera launcher expects the SplatLab_API30 virtual device.'
