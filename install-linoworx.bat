@echo off
setlocal enabledelayedexpansion

REM === Configuration ===
set "MODE=%~1"
if "%MODE%"=="" set "MODE=full"

if /I "%MODE%"=="full" (
    set "BUILD_RUST=1"
    set "RUST_PROFILE=dev-opt"
    set "GRADLE_TASK=:apps:linoworx:android:assembleDebug"
    set "APK_PATH=apps\linoworx\android\build\outputs\apk\debug\linoworx-debug.apk"
) else if /I "%MODE%"=="release" (
    set "BUILD_RUST=1"
    set "RUST_PROFILE=release"
    set "GRADLE_TASK=:apps:linoworx:android:assembleRelease"
    set "APK_PATH=apps\linoworx\android\build\outputs\apk\release\linoworx-release.apk"
) else if /I "%MODE%"=="ui" (
    set "BUILD_RUST=0"
    set "GRADLE_TASK=:apps:linoworx:android:assembleDebug"
    set "APK_PATH=apps\linoworx\android\build\outputs\apk\debug\linoworx-debug.apk"
) else (
    echo ERROR: Unknown mode "%MODE%". Usage: install-linoworx.bat [full^|ui^|release]
    goto :fail
)

if not defined ANDROID_NDK_HOME (
    set "NDK_ROOT=%LOCALAPPDATA%\Android\Sdk\ndk"
    if exist "!NDK_ROOT!" (
        for /f "delims=" %%D in ('dir /b /ad /o:n "!NDK_ROOT!"') do (
            set "ANDROID_NDK_HOME=!NDK_ROOT!\%%D"
        )
    )
)
if not defined ANDROID_NDK_HOME (
    set "ANDROID_NDK_HOME=%LOCALAPPDATA%\Android\Sdk\ndk\27.2.12479018"
)

set "APP_ID=com.worx.linoworx"
set "SO_OUT=apps\linoworx\android\src\main\jniLibs"
set "UNIFFI_CFG=apps\linoworx\engine-ffi\uniffi.toml"
set "KOTLIN_OUT=apps\linoworx\android\src\main\java"

cd /d "%~dp0"

echo [1/5] Pulling latest changes...
git pull
if errorlevel 1 goto :fail

echo [2/5] Checking connected tablet via ADB...
adb get-state >nul 2>&1
if errorlevel 1 (
    echo ERROR: No ADB device detected. Check USB cable and USB debugging on the Tab S10 FE+.
    goto :fail
)

if "%BUILD_RUST%"=="1" (
    echo [3/5] Building Rust engine ^(arm64-v8a, profile: %RUST_PROFILE%^) and UniFFI bindings...
    if not exist "%ANDROID_NDK_HOME%" (
        echo ERROR: ANDROID_NDK_HOME not found at "%ANDROID_NDK_HOME%"
        goto :fail
    )
    cargo ndk -t arm64-v8a -o "%SO_OUT%" build --profile "%RUST_PROFILE%" --package linoworx_engine_ffi --lib
    if errorlevel 1 goto :fail

    cargo run --package linoworx_engine_ffi --features bindgen --bin uniffi-bindgen -- generate --library "%SO_OUT%\arm64-v8a\liblinoworx_engine.so" --language kotlin --config "%UNIFFI_CFG%" --out-dir "%KOTLIN_OUT%"
    if errorlevel 1 goto :fail
) else (
    echo [3/5] Skipping Rust build ^(mode: %MODE%^)...
)

echo [4/5] Building APK ^(%GRADLE_TASK%^)...
call .\gradlew.bat %GRADLE_TASK%
if errorlevel 1 goto :fail

if not exist "%APK_PATH%" (
    echo ERROR: Expected APK not found at "%APK_PATH%"
    goto :fail
)

echo [5/5] Installing and launching on tablet...
adb install -r -d "%APK_PATH%"
if errorlevel 1 goto :fail

adb reverse tcp:8765 tcp:8765 >nul 2>&1
adb shell am start -n %APP_ID%/.MainActivity
if errorlevel 1 goto :fail

echo.
echo DONE: LinoWorx installed and launched.
pause
exit /b 0

:fail
echo.
echo FAILED: Check the error above.
pause
exit /b 1
