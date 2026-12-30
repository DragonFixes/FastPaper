@echo off
setlocal
rem Usage: publish-server.bat [-Build] [-Jar <path>] [-McVersion <version>]
rem                           [-Channel <stable|beta|experimental>] [-Changes <text>] [-DryRun] [-Force]
rem Publishes the cached jar that matches the current commit to api.drak.gg. Needs DRAKGG_API_TOKEN set.
rem All arguments are forwarded unchanged to publish-server.ps1; see Get-Help .\scripts\publish-server.ps1 -Full.

set "SCRIPT=%~dp0publish-server.ps1"
if not exist "%SCRIPT%" (
    echo publish-server.ps1 not found next to %~nx0 1>&2
    exit /b 1
)

where pwsh >nul 2>nul
if %ERRORLEVEL% equ 0 (
    pwsh -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
) else (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
)
exit /b %ERRORLEVEL%
