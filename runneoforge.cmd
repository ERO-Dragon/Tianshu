@echo off
setlocal
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0runneoforge.ps1" %*
exit /b %ERRORLEVEL%
