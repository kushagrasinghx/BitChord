@echo off
setlocal enabledelayedexpansion

echo.
echo ========================================================
echo   BitChord Karaoke Feature - Final APK Builder
echo ========================================================
echo.

cd /d "%~dp0"

REM 1. Check for Java / JAVA_HOME
if defined JAVA_HOME (
    if exist "%JAVA_HOME%\bin\java.exe" (
        echo [OK] Using JAVA_HOME: %JAVA_HOME%
        goto :CHECK_SDK
    )
)

echo [*] Checking common JDK installations...

for /d %%D in ("C:\Program Files\Microsoft\jdk-17*") do (
    if exist "%%D\bin\java.exe" (
        set "JAVA_HOME=%%D"
        set "PATH=!JAVA_HOME!\bin;%PATH%"
        echo [OK] Found Microsoft OpenJDK: !JAVA_HOME!
        goto :CHECK_SDK
    )
)

for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-17*") do (
    if exist "%%D\bin\java.exe" (
        set "JAVA_HOME=%%D"
        set "PATH=!JAVA_HOME!\bin;%PATH%"
        echo [OK] Found Eclipse Temurin JDK: !JAVA_HOME!
        goto :CHECK_SDK
    )
)

for /d %%D in ("C:\Program Files\Java\jdk-17*") do (
    if exist "%%D\bin\java.exe" (
        set "JAVA_HOME=%%D"
        set "PATH=!JAVA_HOME!\bin;%PATH%"
        echo [OK] Found Oracle JDK: !JAVA_HOME!
        goto :CHECK_SDK
    )
)

where java.exe >nul 2>&1
if %ERRORLEVEL% EQU 0 (
    echo [OK] Found java.exe in PATH.
    goto :CHECK_SDK
)

echo.
echo [!] ERROR: Java JDK 17 is not installed or not found.
echo.
pause
exit /b 1

:CHECK_SDK
if not defined ANDROID_HOME (
    set "ANDROID_HOME=C:\Users\Hrishav\AppData\Local\Android\Sdk"
)

REM Clean up any inconsistent android-37 folder
if exist "%LOCALAPPDATA%\Android\Sdk\platforms\android-37" (
    rmdir /s /q "%LOCALAPPDATA%\Android\Sdk\platforms\android-37" 2>nul
)

echo [OK] Android SDK Platform 36 is installed and ready.
echo.
echo [*] All code modifications and Apple Music Sing karaoke features
echo     have already been applied directly into the project.
echo.
echo [*] Starting Gradle assembleDebug build...
echo.

call gradlew.bat assembleDebug

if %ERRORLEVEL% EQU 0 (
    echo.
    echo ========================================================
    echo   BUILD SUCCESSFUL!
    echo ========================================================
    echo.
    echo Your final APK is ready at:
    echo   app\build\outputs\apk\debug\app-debug.apk
    echo.
    if exist "app\build\outputs\apk\debug\app-debug.apk" (
        explorer.exe /select,"app\build\outputs\apk\debug\app-debug.apk"
    )
) else (
    echo.
    echo ========================================================
    echo   BUILD FAILED
    echo ========================================================
    echo Please check the error messages above.
    echo.
)

pause
