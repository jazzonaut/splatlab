param(
    [ValidateSet('emulator','camera','motion','device')] [string] $Target,
    [string] $Serial
)
$ErrorActionPreference = 'Stop'
$adb = Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe'
$emulator = Join-Path $env:ANDROID_HOME 'emulator\emulator.exe'
if ($Target -in 'camera','motion') {
    # 37.3.10 freezes the API 30 virtual camera clock even as preview pixels change.
    $env:ANDROID_SDK_ROOT = $env:ANDROID_HOME
    $tools = Join-Path (Split-Path $PSScriptRoot -Parent) '.tools'
    $cameraTools = Join-Path $tools 'em34\emulator'
    $emulator = Join-Path $cameraTools 'emulator.exe'
    if (!(Test-Path -LiteralPath $emulator)) {
        throw 'Install the camera emulator with android\setup-camera.ps1 first.'
    }
    if ($Target -eq 'motion') {
        if ((& $adb -s emulator-5562 emu avd name | Select-Object -First 1) -ne 'SplatLab_API30') {
            throw 'Run android.bat camera and open Object or Free before playing motion.'
        }
        $macros = Join-Path $cameraTools 'resources\macros'
        $result = & $adb -s emulator-5562 emu automation play (Join-Path $macros 'Track_horizontal_plane')
        if ($LASTEXITCODE -or $result -match 'KO:') { throw "Could not start motion: $result" }
        Start-Sleep -Seconds 8
        # Return to the feature-rich start view instead of lingering on the floor.
        & $adb -s emulator-5562 emu automation stop-play | Out-Null
        $result = & $adb -s emulator-5562 emu automation play (Join-Path $macros 'Reset_position')
        if ($LASTEXITCODE -or $result -match 'KO:') { throw "Could not return to start: $result" }
        Write-Output 'Camera returning to start. Check the frame count in SplatLab.'
        exit 0
    }
}
if ($Target -ne 'device') {
    $port = 5560
    $name = 'SplatLab_API35'
    $graphics = '-gpu swiftshader'
    if ($Target -eq 'camera') {
        $port = 5562
        $name = 'SplatLab_API30'
        $graphics = '-gpu swiftshader_indirect -feature GLESDynamicVersion,-Vulkan -camera-back virtualscene'
    }
    $Serial = "emulator-$port"
    $devices = & $adb devices
    if ($devices -match "^$Serial\s") {
        if ((& $adb -s $Serial emu avd name | Select-Object -First 1) -ne $name) {
            throw "Emulator port $port is occupied by a different virtual device."
        }
    } else {
        $options = "-avd $name -port $port -no-snapshot -no-boot-anim $graphics"
        if ($env:SPLATLAB_HEADLESS -eq '1') {
            Start-Process -FilePath $emulator -ArgumentList "$options -no-window -no-audio" -WindowStyle Hidden
        } else {
            Start-Process -FilePath $emulator -ArgumentList $options -WindowStyle Normal
        }
    }
    $timeout = (Get-Date).AddMinutes(4)
    while ($true) {
        if ((& $adb devices) -match "^$Serial\s+device$") {
            if ((& $adb -s $Serial shell getprop sys.boot_completed) -eq '1') { break }
        }
        if ((Get-Date) -gt $timeout) { throw 'Emulator did not finish booting.' }
        Start-Sleep -Seconds 2
    }
    if ($Target -eq 'camera') {
        if ((& $adb -s $Serial emu avd name | Select-Object -First 1) -ne $name) {
            throw 'Unexpected virtual device on camera port.'
        }
        if (!(& $adb -s $Serial shell pm path com.google.ar.core)) {
            $ar = Join-Path $tools 'ar53.apk'
            if (!(Test-Path -LiteralPath $ar) -or
                (Get-FileHash -LiteralPath $ar).Hash -ne '811a2d8204451ccfd838855f3110e3a51251b53719cd5741d3aca45eff0dc02e') {
                throw 'Run android\setup-camera.ps1 to prepare Google Play Services for AR.'
            }
            & $adb -s $Serial install $ar
            if ($LASTEXITCODE) { throw 'ARCore service installation failed.' }
        }
    }
} elseif (!$Serial) {
    throw 'Specify a paired device with android.bat device <adb-serial>.'
}
$apk = Join-Path $PSScriptRoot 'app\build\outputs\apk\debug\app-debug.apk'
& $adb -s $Serial install -r $apk
if ($LASTEXITCODE) { throw 'APK installation failed.' }
& $adb -s $Serial shell am start -W -n dev.splatlab.replay/splatlab.android.MainActivity
exit $LASTEXITCODE
