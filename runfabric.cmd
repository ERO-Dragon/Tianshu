@echo off
setlocal
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0runfabric.ps1" %*
exit /b %ERRORLEVEL%
