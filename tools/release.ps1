#requires -Version 7.2
param(
    [Parameter(Mandatory)][ValidateRange(1,2100000000)][int]$VersionCode,
    [Parameter(Mandatory)][ValidatePattern('^\d+\.\d+\.\d+$')][string]$VersionName,
    [switch]$Initialize
)
$ErrorActionPreference = 'Stop'
if (!$IsWindows) { throw 'The signing password uses Windows DPAPI.' }
Push-Location "$PSScriptRoot\.."
$previousJava = $env:JAVA_HOME
$previousPassword = $env:SPLATLAB_SIGN_PASS
try {
    $jdk = Get-ChildItem .tools -Directory -Filter 'jdk-21*' | Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
    $keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
    $signer = '.tools\sdk\build-tools\35.0.0\apksigner.bat'
    if (!(Test-Path $signer) -or !(Test-Path $keytool)) { throw 'Install JDK 21 and local Android build tools 35.0.0.' }
    $keys = Join-Path $HOME '.splatlab'
    $store = Join-Path $keys 'mobile.p12'
    $secret = Join-Path $keys 'password.dpapi'
    if ($Initialize -and ((Test-Path $store) -or (Test-Path $secret))) { throw 'Signing files already exist. Omit -Initialize.' }
    if (!$Initialize -and (!(Test-Path $store) -or !(Test-Path $secret))) {
        throw 'Restore your original key and password. Only use -Initialize for the first build.'
    }

    & .\android.bat :app:assembleRelease "-PsplatCode=$VersionCode" "-PsplatName=$VersionName"
    if ($LASTEXITCODE) { throw 'Release build failed.' }
    if ($Initialize) {
        New-Item -ItemType Directory -Force $keys | Out-Null
        $env:SPLATLAB_SIGN_PASS = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        ConvertTo-SecureString $env:SPLATLAB_SIGN_PASS -AsPlainText -Force | ConvertFrom-SecureString | Set-Content $secret
        & $keytool -genkeypair -alias mobile -keystore $store -storetype PKCS12 -keyalg RSA -keysize 3072 -validity 12000 -dname 'CN=SplatLab' -storepass:env SPLATLAB_SIGN_PASS -keypass:env SPLATLAB_SIGN_PASS
        if ($LASTEXITCODE) { throw 'Key generation failed.' }
    } else {
        $env:SPLATLAB_SIGN_PASS = Get-Content $secret | ConvertTo-SecureString | ConvertFrom-SecureString -AsPlainText
    }
    New-Item -ItemType Directory -Force build/releases | Out-Null
    $apk = "build/releases/splatlab-$VersionCode.apk"
    & $signer sign --ks $store --ks-pass env:SPLATLAB_SIGN_PASS --out $apk android/app/build/outputs/apk/release/app-release-unsigned.apk
    if ($LASTEXITCODE) { throw 'Signing failed.' }
    & $signer verify --print-certs $apk
    if ($LASTEXITCODE) { throw 'Verification failed.' }
    Get-FileHash $apk
} finally {
    $env:SPLATLAB_SIGN_PASS = $previousPassword
    $env:JAVA_HOME = $previousJava
    Pop-Location
}
