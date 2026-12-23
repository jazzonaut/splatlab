@echo off
setlocal
cd /d "%~dp0"
if exist ".tools\jdk-21.0.13.1+2\bin\java.exe" set "JAVA_HOME=%CD%\.tools\jdk-21.0.13.1+2"
if exist ".tools\sdk\platform-tools" (
    set "ANDROID_HOME=%CD%\.tools\sdk"
    set "ANDROID_USER_HOME=%CD%\.tools\android-user"
    set "ANDROID_EMULATOR_HOME=%CD%\.tools\android-user"
    set "ANDROID_AVD_HOME=%CD%\.tools\android-user\avd"
)
if /i "%~1"=="trainer" (
    pwsh.exe -NoProfile -File "%~dp0tools\brush\trial.ps1" native
    if errorlevel 1 exit /b 1
    call "%~f0" emulator
    exit /b
)
if /i "%~1"=="emulator" goto launch
if /i "%~1"=="camera" goto launch
if /i "%~1"=="motion" goto motion
if /i "%~1"=="device" goto launch
if "%~1"=="" (
    call gradlew.bat -p android :app:assembleDebug
) else (
    call gradlew.bat -p android %*
)
exit /b %errorlevel%

:launch
call gradlew.bat -p android :app:assembleDebug
if errorlevel 1 exit /b 1
:motion
powershell.exe -NoProfile -File "%~dp0android\launch.ps1" -Target "%~1" -Serial "%~2"
exit /b %errorlevel%
