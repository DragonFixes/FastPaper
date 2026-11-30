#Requires -Version 5.1

<#
.SYNOPSIS
    Publishes the FastPaper loader to api.drak.gg.

.DESCRIPTION
    Uploads deploy\loader\fastpaperloader.jar (from scripts\build-loader) as the
    next build of project fastpaper-loader, through publish-jar.ps1. It is then
    served at https://api.drak.gg/v1/software/server/fastpaper/loader/latest.
    -Build runs build-loader (with its tests) first.

    The token comes from DRAKGG_API_TOKEN and is never printed.

.PARAMETER Build
    Run scripts\build-loader before publishing.

.PARAMETER Jar
    The jar to upload. Default: deploy\loader\fastpaperloader.jar.

.PARAMETER Channel
    Release channel: stable (default), beta or experimental.

.PARAMETER Changes
    One-line summary of the release. Default: the subject of the newest commit
    under fastpaper-loader\, which is also sent as the build's commit.

.PARAMETER DryRun
    Show what would be uploaded without uploading.

.PARAMETER Force
    Skip the confirmation prompt.

.EXAMPLE
    PS> .\scripts\publish-loader.ps1 -DryRun
    Shows the jar, SHA-256 and fields that would be sent.

.EXAMPLE
    PS> .\scripts\publish-loader.ps1 -Build -Force
    Builds and tests the loader, then publishes it.

.EXAMPLE
    PS> .\scripts\publish-loader.ps1 -Channel beta
    Publishes the built loader as a beta build.
#>
[CmdletBinding()]
param(
    [switch]$Build,
    [string]$Jar,
    [string]$Channel = 'stable',
    [string]$Changes,
    [switch]$DryRun,
    [switch]$Force
)

$ErrorActionPreference = 'Stop'

if ($Build) {
    if ($DryRun) {
        Write-Host 'Dry run: would run scripts\build-loader first.'
    } else {
        & (Join-Path $PSScriptRoot 'build-loader.ps1')
        if ($LASTEXITCODE) { Write-Error "build-loader failed (exit $LASTEXITCODE)."; exit $LASTEXITCODE }
    }
}

$forward = @{ Project = 'fastpaper-loader'; Channel = $Channel }
if ($Jar) { $forward.Jar = $Jar }
# The loader's release is labelled with the newest commit that touched the loader,
# not HEAD, which is usually server work.
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$loaderCommit = git -C $root log -1 --format=%H -- fastpaper-loader 2>$null
if ($loaderCommit) {
    $forward.Commit = $loaderCommit.Trim()
    if (-not $Changes) { $Changes = (git -C $root log -1 --format=%s $forward.Commit).Trim() }
}
if ($Changes) { $forward.Changes = $Changes }
if ($DryRun) { $forward.DryRun = $true }
if ($Force) { $forward.Force = $true }

& (Join-Path $PSScriptRoot 'publish-jar.ps1') @forward
exit $LASTEXITCODE
