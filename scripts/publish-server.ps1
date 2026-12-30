#Requires -Version 5.1

<#
.SYNOPSIS
    Publishes the FastPaper server jar to api.drak.gg.

.DESCRIPTION
    Uploads a server jar as the next build of project fastpaper, through
    publish-jar.ps1. Servers running the FastPaper loader on that channel pick it
    up on their next start.

    The jar comes from deploy\cache, where build-deploy keeps its builds: the
    newest one with the same server code as the current commit. Commits that only
    touch docs, scripts, tests or the loader need no new build. Without such a jar
    the script stops, or builds one with -Build.

    The token comes from DRAKGG_API_TOKEN and is never printed.

.PARAMETER Build
    Run scripts\build-deploy when no cached jar matches the current commit.

.PARAMETER Jar
    The jar to upload. Default: the matching jar in deploy\cache.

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
    Publishes the matching cached jar as the next stable build, building it first if there is none.

.EXAMPLE
    PS> .\scripts\publish-server.ps1 -Channel beta -Changes "Async pathfinding preview"
    Publishes the matching cached jar as a beta build.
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

if (-not $Jar) {
    . (Join-Path $PSScriptRoot 'lib\JarCache.ps1')
    $root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
    $Jar = Find-CachedJar $root
    if (-not $Jar -and $Build) {
        if ($DryRun) {
            Write-Host 'Dry run: no cached jar matches the current commit; would run scripts\build-deploy first.'
            exit 0
        }
        & (Join-Path $PSScriptRoot 'build-deploy.ps1')
        if ($LASTEXITCODE) { Write-Error "build-deploy failed (exit $LASTEXITCODE)." -ErrorAction Continue; exit 1 }
        $Jar = Find-CachedJar $root
    }
    if (-not $Jar) {
        Write-Error 'No cached jar has the server code of the current commit. Commit the changes, then run scripts\build-deploy, or pass -Build or -Jar.' -ErrorAction Continue
        exit 1
    }
    Write-Host "Using the cached jar $(Split-Path -Leaf $Jar)"
}

$forward = @{ Project = 'fastpaper'; Channel = $Channel }
if ($Jar) { $forward.Jar = $Jar }
if ($McVersion) { $forward.McVersion = $McVersion }
if ($Changes) { $forward.Changes = $Changes }
if ($DryRun) { $forward.DryRun = $true }
if ($Force) { $forward.Force = $true }

& (Join-Path $PSScriptRoot 'publish-jar.ps1') @forward
exit $LASTEXITCODE
