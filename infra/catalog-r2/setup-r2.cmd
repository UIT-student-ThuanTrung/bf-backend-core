@echo off
setlocal
pwsh.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0.local\launcher\scripts\photos-r2.ps1" -Setup
set "result=%errorlevel%"
pause
exit /b %result%
