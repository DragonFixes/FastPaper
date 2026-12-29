@echo off
setlocal
rem Usage: pregen-bench.bat [-Jar <jar>] [-ChunkyJar <jar>] [-Radius 800] [-World minecraft:overworld] [-Seed <seed>]
rem                         [-WarmupSeconds 10] [-MaxSeconds 40] [-WorkerThreads 0] [-Cpus 0] [-Memory 3G]
rem                         [-JvmArgs "<args>"] [-Port 25625] [-Java <java.exe>] [-WorkDir <dir>] [-DryRun]
rem Measures the chunks per second a FastPaper jar generates with /pregen, or with Chunky when -ChunkyJar is given.
rem All arguments are forwarded unchanged to pregen-bench.ps1; see Get-Help .\gametests\tools\pregen-bench.ps1 -Full.

set "SCRIPT=%~dp0pregen-bench.ps1"
if not exist "%SCRIPT%" (
    echo pregen-bench.ps1 not found next to %~nx0 1>&2
    exit /b 1
)

where pwsh >nul 2>nul
if %ERRORLEVEL% equ 0 (
    pwsh -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
) else (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT%" %*
)
exit /b %ERRORLEVEL%
