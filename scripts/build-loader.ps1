#Requires -Version 5.1

<#
.SYNOPSIS
    Builds the FastPaper loader and copies it to deploy\loader\fastpaperloader.jar.

.DESCRIPTION
    Runs the standalone fastpaper-loader Gradle build (tests included) with the
    repository's Gradle wrapper, then copies fastpaperloader.jar into
    deploy\loader\. The loader sits in its own folder so build-deploy, which
    clears deploy\*.jar, and run-server, which runs the newest jar in deploy\,
    leave it alone. Exits non-zero when the build fails.

.PARAMETER Version
    Loader version written into the jar manifest. Default 1.0.0.

.PARAMETER SkipTests
    Build without running the unit tests.

.PARAMETER DryRun
    Print the Gradle command and copy without running them.

.EXAMPLE
    PS> .\scripts\build-loader.ps1
    Builds and tests the loader, then copies it to deploy\loader\.

.EXAMPLE
    PS> .\scripts\build-loader.ps1 -Version 1.1.0 -SkipTests
    Builds loader 1.1.0 without tests.
#>
[CmdletBinding()]
param(
    [string]$Version = '1.0.0',
    [switch]$SkipTests,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$gradlew = Join-Path $root 'gradlew.bat'
$built = Join-Path $root 'fastpaper-loader\build\libs\fastpaperloader.jar'
$target = Join-Path $root 'deploy\loader'

try {
    $gradleArgs = @('-p', 'fastpaper-loader', ($(if ($SkipTests) { 'jar' } else { 'build' })), "-PloaderVersion=$Version")
    Write-Host "> gradlew $($gradleArgs -join ' ')" -ForegroundColor Cyan
    Write-Host "> copy $built -> $target"
    if ($DryRun) { exit 0 }

    Push-Location $root
    try {
        & $gradlew @gradleArgs
        if ($LASTEXITCODE -ne 0) { throw "gradlew failed with exit code $LASTEXITCODE" }
    } finally {
        Pop-Location
    }
    if (-not (Test-Path -LiteralPath $built)) { throw "Build produced no jar at $built" }
    New-Item -ItemType Directory -Force -Path $target | Out-Null
    Copy-Item -LiteralPath $built -Destination $target -Force
    Write-Host "Loader $Version -> $(Join-Path $target 'fastpaperloader.jar')" -ForegroundColor Green
    exit 0
} catch {
    Write-Host "build-loader: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
