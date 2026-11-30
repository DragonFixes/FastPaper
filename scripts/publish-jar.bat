@echo off
setlocal
rem Usage: publish-jar.bat [-Jar <path>] [-Project <fastpaper|fastpaper-loader>] [-McVersion <version>]
rem                        [-Channel <stable|beta|experimental>] [-Commit <hash>] [-Changes <text>]
rem                        [-ApiUrl <url>] [-Direct] [-DryRun] [-Force]
rem Uploads a FastPaper jar to api.drak.gg. Needs DRAKGG_API_TOKEN set.
rem All arguments are forwarded unchanged to publish-jar.ps1; see Get-Help .\scripts\publish-jar.ps1 -Full.

set "SCRIPT=%~dp0publish-jar.ps1"
if not exist "%SCRIPT%" (
    echo publish-jar.ps1 not found next to %~nx0 1>&2
    exit /b 1
)

where pwsh >nul 2>nul
if %ERRORLEVEL% equ 0 (
    pwsh -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
) else (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
)
exit /b %ERRORLEVEL%
