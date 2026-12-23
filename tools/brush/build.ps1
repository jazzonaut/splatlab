# trial.ps1 build makes the standalone APK. native makes the optional SplatLab library.
$revision = 'f0c682ccd370c4d1b7fa6ef60c02531587de82d2'
$brush = "$local\brush"
if (!(Test-Path "$brush\.git")) {
    Invoke-TrialCommand git init $brush
    Invoke-TrialCommand git -C $brush fetch --depth 1 https://github.com/ArthurBrussee/brush.git $revision
    Invoke-TrialCommand git -C $brush checkout --detach FETCH_HEAD
}
if ((Invoke-TrialCommand git -C $brush rev-parse HEAD) -ne $revision) {
    throw "Expected Brush $revision in $brush"
}
foreach ($patchName in 'android.patch','checkpoint.patch','bridge.patch') {
    $patch = Join-Path $PSScriptRoot $patchName
    & git -C $brush apply --reverse --check --quiet $patch 2>$null
    if ($LASTEXITCODE -ne 0) {
        Invoke-TrialCommand git -C $brush apply --check $patch
        Invoke-TrialCommand git -C $brush apply $patch
    }
}
$env:RUSTUP_HOME = "$local\rustup"
$env:CARGO_HOME = "$local\trialcargo"
$env:CARGO_NET_GIT_FETCH_WITH_CLI = 'true'
$env:PATH = "$local\hostbin;$local\cargo\bin;$env:PATH;$bin"
New-Item "$local\hostbin" -ItemType Directory -Force | Out-Null
if (!(Test-Path "$local\hostbin\llvm-dlltool.exe")) {
    Copy-Item "$bin\llvm-ar.exe" "$local\hostbin\llvm-dlltool.exe"
}
Invoke-TrialCommand rustc "$PSScriptRoot\dlltool.rs" -o "$local\hostbin\dlltool.exe"
$env:CC_x86_64_linux_android = "$bin\clang.exe"
$env:CXX_x86_64_linux_android = "$bin\clang++.exe"
$env:AR_x86_64_linux_android = "$bin\llvm-ar.exe"
$env:CFLAGS_x86_64_linux_android = '--target=x86_64-linux-android33'
$env:CXXFLAGS_x86_64_linux_android = $env:CFLAGS_x86_64_linux_android
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = "$bin\clang.exe"
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS = '-Clink-arg=--target=x86_64-linux-android33'
$env:CARGO_PROFILE_RELEASE_LTO = 'off'
$env:CARGO_PROFILE_RELEASE_OPT_LEVEL = '2'
$env:CARGO_BUILD_JOBS = '12'
Push-Location $brush
try {
    if ($Action -eq 'native') {
        Copy-Item "$PSScriptRoot\splatlab.rs" apps\brush-app\src\splatlab.rs -Force
        Invoke-TrialCommand cargo rustc --package brush-app --locked --lib --release --target x86_64-linux-android '--' --cfg splatlab
        $dest = "$work\jniLibs\x86_64"
        New-Item $dest -ItemType Directory -Force | Out-Null
        Invoke-TrialCommand "$bin\llvm-strip.exe" --strip-unneeded -o "$dest\libsplatlab.so" target\x86_64-linux-android\release\libbrush_app.so
        return
    }
    Invoke-TrialCommand cargo build --package brush-app --locked --lib --release --target x86_64-linux-android
    $libs = 'apps\brush-app\app\src\main\jniLibs\x86_64'
    New-Item $libs -ItemType Directory -Force | Out-Null
    Copy-Item 'target\x86_64-linux-android\release\libbrush_app.so' $libs -Force
    Invoke-TrialCommand "$bin\llvm-strip.exe" --strip-unneeded "$libs\libbrush_app.so"
    Set-Location apps\brush-app
    Invoke-TrialCommand .\gradlew.bat :app:assembleRelease --console=plain
    $key = "$env:ANDROID_USER_HOME\debug.keystore"
    if (!(Test-Path $key)) { throw 'Build the SplatLab debug APK once to generate the local Android debug key.' }
    $sign = "$env:ANDROID_HOME\build-tools\34.0.0\apksigner.bat"
    Invoke-TrialCommand $sign sign --ks $key --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out "$work\brush-release.apk" app\build\outputs\apk\release\app-release-unsigned.apk
    Invoke-TrialCommand $sign verify "$work\brush-release.apk"
} finally {
    Pop-Location
}
