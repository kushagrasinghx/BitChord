@echo off
setlocal
echo Restarting Hemu Web Server...

:: Kill any existing process on port 5173
for /f "tokens=5" %%a in ('netstat -aon ^| findstr :5173 ^| findstr LISTENING') do (
    taskkill /F /PID %%a >nul 2>&1
)

:: Wait 1 second
timeout /t 1 /nobreak >nul

:: Launch fresh Hemu via launcher
call "C:\Users\Asus\Downloads\Hemu\launch-hemu.bat"
echo Done!
