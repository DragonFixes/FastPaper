@echo off
setlocal
rem Usage: visibility-check.bat [-Jar <jar>] [-Mode scenes^|walk^|stats] [-FeatureOff] [-Port 25595] [-RconPort <n>]
rem                             [-Memory 2G] [-WorkDir <dir>] [-KeepWorld] [-RehideSeconds 5] [-RevealMs 1000]
rem                             [-Seed 1] [-Sites 10] [-Hops 6] [-Java <exe>] [-DryRun]
rem Boots a FastPaper jar on 127.0.0.1 and checks what the visibility anti-xray sends to a client.
rem All arguments are forwarded unchanged to visibility-check.ps1; see Get-Help .\gametests\bots\visibility-check.ps1 -Full.

set "SCRIPT=%~dp0visibility-check.ps1"
if not exist "%SCRIPT%" (
    echo visibility-check.ps1 not found next to %~nx0 1>&2
    exit /b 1
)

where pwsh >nul 2>nul
if %ERRORLEVEL% equ 0 (
    pwsh -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
) else (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
)
exit /b %ERRORLEVEL%
