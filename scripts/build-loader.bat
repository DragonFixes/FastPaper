@echo off
setlocal
rem Usage: build-loader.bat [-Version <version>] [-SkipTests] [-DryRun]
rem Builds the FastPaper loader and copies it to deploy\loader\fastpaperloader.jar.
rem All arguments are forwarded unchanged to build-loader.ps1; see Get-Help .\scripts\build-loader.ps1 -Full.

set "SCRIPT=%~dp0build-loader.ps1"
if not exist "%SCRIPT%" (
    echo build-loader.ps1 not found next to %~nx0 1>&2
    exit /b 1
)

where pwsh >nul 2>nul
if %ERRORLEVEL% equ 0 (
    pwsh -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
) else (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
)
exit /b %ERRORLEVEL%
