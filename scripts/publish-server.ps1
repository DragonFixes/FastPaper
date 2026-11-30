#Requires -Version 5.1

<#
.SYNOPSIS
    Publishes the FastPaper server jar to api.drak.gg.

.DESCRIPTION
    Uploads the newest deploy\*-server.jar (from scripts\build-deploy) as the next
    build of project fastpaper, through publish-jar.ps1. Servers running the
    FastPaper loader pick it up on their next start. -Build runs build-deploy
    first, so the published jar matches the current commit.

    The token comes from DRAKGG_API_TOKEN and is never printed.

.PARAMETER Build
    Run scripts\build-deploy before publishing.

.PARAMETER Jar
    The jar to upload. Default: the newest *-server.jar in deploy\.

.PARAMETER McVersion
    Minecraft version. Default: mcVersion in gradle.properties.

.PARAMETER Channel
    Release channel: stable (default), beta or experimental.

.PARAMETER Changes
    One-line summary shown in the loader's startup report. Default: the jar's commit subject.

.PARAMETER DryRun
    Show what would be uploaded without uploading.

.PARAMETER Force
    Skip the confirmation prompt.

.EXAMPLE
    PS> .\scripts\publish-server.ps1 -DryRun
    Shows the jar, SHA-256 and fields that would be sent.

.EXAMPLE
    PS> .\scripts\publish-server.ps1 -Build -Force
    Builds the server jar, then publishes it as the next stable build.

.EXAMPLE
    PS> .\scripts\publish-server.ps1 -Channel beta -Changes "Async pathfinding preview"
    Publishes the newest jar as a beta build.
#>
[CmdletBinding()]
param(
    [switch]$Build,
    [string]$Jar,
    [string]$McVersion,
    [string]$Channel = 'stable',
    [string]$Changes,
    [switch]$DryRun,
    [switch]$Force
)

$ErrorActionPreference = 'Stop'

if ($Build) {
    if ($DryRun) {
        Write-Host 'Dry run: would run scripts\build-deploy first.'
    } else {
        & (Join-Path $PSScriptRoot 'build-deploy.ps1')
        if ($LASTEXITCODE) { Write-Error "build-deploy failed (exit $LASTEXITCODE)."; exit $LASTEXITCODE }
    }
}

$forward = @{ Project = 'fastpaper'; Channel = $Channel }
if ($Jar) { $forward.Jar = $Jar }
if ($McVersion) { $forward.McVersion = $McVersion }
if ($Changes) { $forward.Changes = $Changes }
if ($DryRun) { $forward.DryRun = $true }
if ($Force) { $forward.Force = $true }

& (Join-Path $PSScriptRoot 'publish-jar.ps1') @forward
exit $LASTEXITCODE
