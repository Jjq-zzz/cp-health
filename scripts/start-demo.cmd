@echo off
REM One-click demo launcher.
REM   scripts\start-demo.cmd
REM   scripts\start-demo.cmd -Port 8081
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start-demo.ps1" %*
set CODE=%ERRORLEVEL%
if %CODE% neq 0 (
  echo.
  echo [START FAILED] See the message above. If the port is busy, try: scripts\start-demo.cmd -Port 8081
  pause
)
exit /b %CODE%
