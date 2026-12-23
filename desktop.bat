@echo off
setlocal
cd /d "%~dp0"
if exist ".tools\jdk-21.0.13.1+2\bin\java.exe" set "JAVA_HOME=%CD%\.tools\jdk-21.0.13.1+2"
if /i "%~1"=="train" (
    set "SPLATLAB_TRAIN=1"
    call gradlew.bat run
) else if "%~1"=="" (
    call gradlew.bat run
) else (
    call gradlew.bat %*
)
exit /b %errorlevel%
