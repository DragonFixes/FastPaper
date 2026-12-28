@echo off
setlocal
rem Usage: fast-build-dirs.bat [-Path DIR] [-Undo] [-DryRun] [-Force]
rem Moves the generated build folders to a faster drive and links them back; -Undo reverses it.
rem All arguments are forwarded unchanged to fast-build-dirs.ps1; see Get-Help .\scripts\fast-build-dirs.ps1 -Full.

set "SCRIPT=%~dp0fast-build-dirs.ps1"
if not exist "%SCRIPT%" (
    echo fast-build-dirs.ps1 not found next to %~nx0 1>&2
    exit /b 1
)

where pwsh >nul 2>nul
if %ERRORLEVEL% equ 0 (
    pwsh -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
) else (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
)
exit /b %ERRORLEVEL%