@echo off
setlocal

cd /d "%~dp0"

echo === Building release APK ===
call gradlew.bat assembleRelease
if errorlevel 1 (
    echo Build failed.
    exit /b 1
)

set APK=app\build\outputs\apk\release\app-release.apk
if not exist "%APK%" (
    echo APK not found at %APK%
    exit /b 1
)

echo === Installing on Pixel ===
adb install -r "%APK%"
if errorlevel 1 (
    echo Install failed.
    exit /b 1
)

echo === Done ===
endlocal
