@echo off
setlocal enabledelayedexpansion
cd /d "C:\Users\Asus\Downloads\Hemu\web"

:: Check if port 5173 is already listening
powershell -NoProfile -Command "if ((Get-NetTCPConnection -LocalPort 5173 -State Listen -ErrorAction SilentlyContinue)) { exit 0 } else { exit 1 }"
if errorlevel 1 (
    start /b /min cmd /c "npx pnpm --filter @bitchord/app dev"
    powershell -NoProfile -Command "$retries = 20; while ($retries -gt 0 -and -not (Test-NetConnection -ComputerName 127.0.0.1 -Port 5173 -InformationLevel Quiet -WarningAction SilentlyContinue)) { Start-Sleep -Milliseconds 400; $retries-- }"
)

:: Open in Chrome standalone app mode (seamless native window)
if exist "C:\Program Files\Google\Chrome\Application\chrome.exe" (
    start "" "C:\Program Files\Google\Chrome\Application\chrome.exe" --app=http://localhost:5173
) else if exist "C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe" (
    start "" "C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe" --app=http://localhost:5173
) else (
    start http://localhost:5173
)
