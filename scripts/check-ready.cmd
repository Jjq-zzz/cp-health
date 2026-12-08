@echo off
REM Double-click friendly launcher: bypasses the PowerShell execution policy,
REM which otherwise refuses unsigned .ps1 files (Restricted / AllSigned).
REM Keep this file ASCII-only: cmd.exe reads batch files in the console codepage.
chcp 65001 >nul
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0check-ready.ps1" %*
set CODE=%ERRORLEVEL%
echo.
if %CODE% neq 0 (
  echo [NOT READY] Fix the items listed above, then run again.
) else (
  echo [READY] Environment looks good.
)
pause
exit /b %CODE%
