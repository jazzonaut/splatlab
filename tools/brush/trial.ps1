# Windows-only isolated Brush trial. Never targets a connected phone.
param(
    [ValidateSet('boot','probe','build','native','run','monitor')][string]$Action = 'probe',
    [string]$Zip,
    [ValidateRange(1,7200)][int]$Seconds = 1800,
    [ValidatePattern('^emulator-\d+$')][string]$Serial = 'emulator-5564',
    [ValidateSet('f1','desk')][string]$Scene = 'f1'
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot\..\..").Path
$local = "$root\.tools"
$env:ANDROID_HOME = "$local\sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
$env:ANDROID_USER_HOME = "$local\android-user"
$env:ANDROID_AVD_HOME = "$env:ANDROID_USER_HOME\avd"
$env:ANDROID_EMULATOR_HOME = $env:ANDROID_USER_HOME
$env:ANDROID_NDK_HOME = "$local\android-ndk-r25c"
$env:JAVA_HOME = (Get-ChildItem "$local\jdk-21*" -Directory | Select-Object -First 1).FullName
$bin = "$env:ANDROID_NDK_HOME\toolchains\llvm\prebuilt\windows-x86_64\bin"
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
$work = "$root\build\brush"
New-Item $work -ItemType Directory -Force | Out-Null
function Invoke-TrialCommand {
    $Program, $Arguments = $args
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program exited with $LASTEXITCODE" }
}
function Invoke-TrialAdb { Invoke-TrialCommand $adb -s $Serial @args }

if ($Action -eq 'boot') {
    $port = $Serial.Split('-')[1]
    Start-Process "$env:ANDROID_HOME\emulator\emulator.exe" -ArgumentList "-avd SplatLab_API35 -no-snapshot -no-boot-anim -no-audio -gpu swiftshader -feature Vulkan -memory 4096 -port $port"
    return
}
if ($Action -in 'build','native') {
    & "$PSScriptRoot\build.ps1"
    return
}
if ((Invoke-TrialAdb shell getprop ro.product.cpu.abi).Trim() -ne 'x86_64' -or
    [int](Invoke-TrialAdb shell getprop ro.build.version.sdk) -lt 33) {
    throw 'Brush requires an x86_64 emulator at API 33 or higher for this build.'
}
if ($Action -eq 'probe') {
    Invoke-TrialCommand "$env:ANDROID_NDK_HOME\shader-tools\windows-x86_64\glslc.exe" "$PSScriptRoot\check.comp" -o "$work\check.spv"
    Invoke-TrialCommand "$bin\clang.exe" --target=x86_64-linux-android33 -O2 -Wall -Werror "$PSScriptRoot\probe.c" -lvulkan -o "$work\brush-probe"
    Invoke-TrialAdb push "$work\brush-probe" "$work\check.spv" /data/local/tmp/
    Invoke-TrialAdb shell chmod 755 /data/local/tmp/brush-probe
    Invoke-TrialAdb shell /data/local/tmp/brush-probe /data/local/tmp/check.spv
    Invoke-TrialAdb shell cmd gpu vkjson | Set-Content "$work\vk.json" -Encoding utf8
    return
}

if ($Action -eq 'monitor') {
    $id = (Invoke-TrialAdb shell pidof com.splats.app).Trim()
    if ($id -notmatch '^\d+$') { throw 'Expected one Brush process' }
    $folder = "$root\runs\brush-$(Get-Date -Format yyyyMMdd-HHmmss)"
    New-Item $folder -ItemType Directory | Out-Null
    $Scene.ToLowerInvariant() | Set-Content "$folder/scene.txt" -Encoding ascii
    Write-Host "Recording Brush PID $id in $folder"
    $start = [Diagnostics.Stopwatch]::StartNew()
    $peak = 0
    $steps = 0
    # Keep training events even after Android rotates its log buffer.
    $events = [Collections.Generic.HashSet[string]]::new()
    function Read-TrialBattery {
        Invoke-TrialAdb shell dumpsys battery | Select-String 'level:|powered:' | ForEach-Object { $_.Line }
    }
    Read-TrialBattery | Set-Content "$folder\battery-start.txt"
    do {
        $mem = Invoke-TrialAdb shell dumpsys meminfo $id
        $log = Invoke-TrialAdb logcat -d "--pid=$id" -v epoch "MESA:S" "*:I"
        if (!$steps -and (($log -join "`n") -match 'SL11 steps=(\d+) cap=16384\b')) {
            $steps = [int]$Matches[1]
        }
        foreach ($line in ($log -match 'SL11|Fatal signal|FATAL EXCEPTION')) {
            if ($events.Add($line)) { Add-Content "$folder\training.log" $line -Encoding utf8 }
        }
        $log | Set-Content "$folder\brush.log" -Encoding utf8
        if (($mem -join ' ') -notmatch 'TOTAL PSS:\s+(\d+)') { break }
        $pss = [int]$Matches[1]
        $peak = [Math]::Max($peak,$pss)
        [pscustomobject]@{
            utc = [DateTime]::UtcNow.ToString('o')
            pssKiB = $pss
        } | Export-Csv "$folder\memory.csv" -Append
        if ($log -match 'SL11 training complete|SL11 panic|Fatal signal|FATAL EXCEPTION') { break }
        Start-Sleep -Milliseconds 750
    } while ($start.Elapsed.TotalSeconds -lt $Seconds)
    Read-TrialBattery | Set-Content "$folder\battery-end.txt"
    Write-Host "Peak sampled PSS $peak KiB"
    $log = Get-Content "$folder\training.log" -ErrorAction SilentlyContinue
    $log | Select-String 'SL11 (?!step=)|Fatal signal|FATAL EXCEPTION'
    if (!($log -match 'SL11 training complete')) { throw 'Training completion was not observed' }
    if ($log -match 'SL11 Export at iteration|SL11 panic|Fatal signal|FATAL EXCEPTION') {
        throw 'Brush reported an error during the trial'
    }
    if ($steps -lt 1 -or $steps -gt 2000 -or !($log -match "SL11 eval=$steps psnr=")) {
        throw 'Expected the synthetic trial configuration and its final evaluation'
    }
    $remote = "/sdcard/Android/data/com.splats.app/files/brush-$($Scene.ToLowerInvariant())-hd"
    $file = "export_$steps.ply"
    Invoke-TrialAdb pull "$remote/$file" "$folder/$file"
    & "$PSScriptRoot/verify.ps1" "$folder/$file"
    Invoke-TrialAdb pull "$remote/selection.json" "$folder/selection.json"
    $winner = & "$PSScriptRoot/selection.ps1" -Folder $folder -Steps $steps
    Invoke-TrialAdb pull "$remote/best.ply" "$folder/best.ply"
    $choice = Get-Content -Raw -LiteralPath "$folder/selection.json" | ConvertFrom-Json
    & "$PSScriptRoot/verify.ps1" "$folder/best.ply" -ExpectedCount $choice.splats
    $sourceHash = (Invoke-TrialAdb shell sha256sum "$remote/checkpoint_$winner.ply").Split(' ')[0]
    if ((Get-FileHash "$folder/best.ply").Hash -ne $sourceHash) {
        throw 'Selected PLY differs from the winning checkpoint'
    }
    Write-Host "Verified best.ply matches checkpoint $winner of $steps"
    & "$PSScriptRoot/foreground.ps1" -Folder $folder
    for ($i=100; $i -lt $steps; $i+=100) {
        Invoke-TrialAdb pull "$remote/eval_$i" $folder
    }
    Invoke-TrialAdb pull "$remote/eval_$steps" $folder
    Invoke-TrialAdb shell screencap -p /data/local/tmp/brush-result.png
    Invoke-TrialAdb pull /data/local/tmp/brush-result.png "$folder/complete.png"
    return
}

if (!$Zip) { throw 'Pass -Zip pointing at the generated Brush archive' }
$Zip = (Resolve-Path -LiteralPath $Zip).Path
$archive = [IO.Compression.ZipFile]::OpenRead($Zip)
try {
    $reader = [IO.StreamReader]::new($archive.GetEntry('args.txt').Open())
    try { $settings = $reader.ReadToEnd() } finally { $reader.Dispose() }
    if (!$settings.Contains("/brush-$($Scene.ToLowerInvariant())-hd/")) {
        throw "Archive does not match -Scene $Scene"
    }
} finally { $archive.Dispose() }
Invoke-TrialAdb install -r "$work\brush-release.apk"
Invoke-TrialAdb push $Zip "/sdcard/Download/brush-$($Scene.ToLowerInvariant()).zip"
Invoke-TrialAdb shell am force-stop com.splats.app
Invoke-TrialAdb shell am start -W -n com.splats.app/.MainActivity
Start-Sleep -Seconds 2
Invoke-TrialAdb shell pidof com.splats.app
