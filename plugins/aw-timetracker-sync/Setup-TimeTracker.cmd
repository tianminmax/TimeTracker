@echo off
powershell.exe -NoProfile -STA -ExecutionPolicy Bypass -File "%~dp0Setup-TimeTracker.ps1" %*
if errorlevel 1 (
  echo.
  pause
  exit /b 1
)
