@echo off
setlocal
rem Usage: plugin-loading-check.bat [-Jar <jar>] [-Mode both^|async^|serial] [-Repeat 1] [-Port 25615] [-Memory 2G]
rem                                 [-TimeoutSeconds 120] [-WorkDir <dir>] [-JavaHome <dir>] [-DryRun]
rem Boots a FastPaper jar on 127.0.0.1 with small test plugins and checks how they were loaded and enabled.
rem All arguments are forwarded unchanged to plugin-loading-check.ps1; see Get-Help .\gametests\plugins\plugin-loading-check.ps1 -Full.

set "SCRIPT=%~dp0plugin-loading-check.ps1"
if not exist "%SCRIPT%" (
    echo plugin-loading-check.ps1 not found next to %~nx0 1>&2
    exit /b 1
)

where pwsh >nul 2>nul
if %ERRORLEVEL% equ 0 (
    pwsh -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
) else (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
)
exit /b %ERRORLEVEL%
