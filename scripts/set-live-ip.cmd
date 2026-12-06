@echo off
rem set-live-ip.cmd - launcher so this also runs from cmd.exe / double-click
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0set-live-ip.ps1"
echo.
pause
