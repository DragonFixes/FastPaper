@echo off
setlocal
rem Usage: publish-loader.bat [-Build] [-Jar <path>] [-Channel <stable|beta|experimental>]
rem                           [-Changes <text>] [-DryRun] [-Force]
rem Publishes deploy\loader\fastpaperloader.jar to api.drak.gg. Needs DRAKGG_API_TOKEN set.
rem All arguments are forwarded unchanged to publish-loader.ps1; see Get-Help .\scripts\publish-loader.ps1 -Full.

set "SCRIPT=%~dp0publish-loader.ps1"
if not exist "%SCRIPT%" (
    echo publish-loader.ps1 not found next to %~nx0 1>&2
    exit /b 1
)

where pwsh >nul 2>nul
if %ERRORLEVEL% equ 0 (
    pwsh -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
) else (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
)
exit /b %ERRORLEVEL%
