#Requires -Version 5.1

<#
.SYNOPSIS
    Publishes a FastPaper server jar (or the loader) to api.drak.gg.

.DESCRIPTION
    Uploads the jar to POST /api/v1/software/<project>/builds. The API stores it
    in the downloads bucket, records its SHA-256, and assigns the next build
    number for that Minecraft version; the FastPaper loader then picks it up on
    its next start.

    The API token is read from the DRAKGG_API_TOKEN environment variable (a
    WAPIC master key, or a panel token with panel.software.publish). It is never
    printed: curl reads the Authorization header from a temporary file that is
    deleted right after the upload.

    Asks for confirmation before uploading unless -Force is given. Exits non-zero
    when the jar is missing, the token is unset, or the upload fails.

.PARAMETER Jar
    The jar to upload. Default: the newest *-server.jar in deploy\, or
    deploy\loader\fastpaperloader.jar with -Project fastpaper-loader.

.PARAMETER Project
    API project id. Default fastpaper; use fastpaper-loader for the loader.

.PARAMETER McVersion
    Minecraft version the build targets. Default: mcVersion in gradle.properties,
    or "any" for the loader.

.PARAMETER Channel
    Release channel: stable (default), beta or experimental.

.PARAMETER Commit
    Git commit the jar was built from. Default: the hash in the jar name
    (fastpaper-<mc>-<hash>-server.jar), else HEAD.

.PARAMETER Changes
    One-line summary shown in the loader's startup report. Default: the subject
    of that commit.

.PARAMETER ApiUrl
    API base URL. Default https://api.drak.gg.

.PARAMETER DryRun
    Show what would be uploaded without uploading.

.PARAMETER Force
    Skip the confirmation prompt.

.EXAMPLE
    PS> .\scripts\publish-jar.ps1
    Uploads the newest deploy\*-server.jar as the next 26.3 stable build.

.EXAMPLE
    PS> .\scripts\publish-jar.ps1 -Channel beta -Changes "Async pathfinding preview" -Force
    Publishes a beta build without asking.

.EXAMPLE
    PS> .\scripts\publish-jar.ps1 -Project fastpaper-loader
    Publishes the loader built by scripts\build-loader.

.EXAMPLE
    PS> .\scripts\publish-jar.ps1 -DryRun
    Shows the jar, SHA-256 and fields that would be sent.
#>
[CmdletBinding()]
param(
    [string]$Jar,
    [string]$Project = 'fastpaper',
    [string]$McVersion,
    [string]$Channel = 'stable',
    [string]$Commit,
    [string]$Changes,
    [string]$ApiUrl = 'https://api.drak.gg',
    [switch]$DryRun,
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$deploy = Join-Path $root 'deploy'
$isLoader = $Project -eq 'fastpaper-loader'

try {
    if (-not $Jar) {
        if ($isLoader) {
            $Jar = Join-Path $deploy 'loader\fastpaperloader.jar'
        } else {
            $newest = Get-ChildItem -Path $deploy -Filter '*-server.jar' -File -ErrorAction SilentlyContinue |
                Sort-Object LastWriteTime -Descending | Select-Object -First 1
            if (-not $newest) { throw "No *-server.jar in $deploy. Run scripts\build-deploy first." }
            $Jar = $newest.FullName
        }
    }
    if (-not (Test-Path -LiteralPath $Jar -PathType Leaf)) { throw "Jar not found: $Jar" }
    $Jar = (Resolve-Path -LiteralPath $Jar).Path

    if (-not $McVersion) {
        if ($isLoader) {
            $McVersion = 'any'
        } else {
            $line = Select-String -Path (Join-Path $root 'gradle.properties') -Pattern '^\s*mcVersion\s*=\s*(\S+)' |
                Select-Object -First 1
            if (-not $line) { throw 'mcVersion not found in gradle.properties; pass -McVersion.' }
            $McVersion = $line.Matches[0].Groups[1].Value
        }
    }
    # build-deploy names jars fastpaper-<mc>-<short hash>-server.jar after the commit they were built from,
    # which can be older than HEAD; that commit is the one the build reports.
    if (-not $Commit) {
        $nameMatch = [regex]::Match((Split-Path -Leaf $Jar), '-([0-9a-f]{7,40})-server\.jar$')
        if ($nameMatch.Success) {
            $resolved = git -C $root rev-parse --verify --quiet "$($nameMatch.Groups[1].Value)^{commit}"
            $Commit = if ($LASTEXITCODE -eq 0 -and $resolved) { $resolved.Trim() } else { $nameMatch.Groups[1].Value }
        } else {
            $Commit = (git -C $root rev-parse HEAD).Trim()
        }
    }
    if (-not $Changes) {
        $subject = git -C $root log -1 --format=%s $Commit 2>$null
        $Changes = if ($LASTEXITCODE -eq 0 -and $subject) { $subject.Trim() } else { (git -C $root log -1 --format=%s).Trim() }
    }

    $item = Get-Item -LiteralPath $Jar
    $sha = (Get-FileHash -LiteralPath $Jar -Algorithm SHA256).Hash.ToLowerInvariant()
    $endpoint = "$($ApiUrl.TrimEnd('/'))/api/v1/software/$Project/builds"

    Write-Host "Jar      $($item.FullName)"
    Write-Host ("Size     {0:N1} MiB" -f ($item.Length / 1MB))
    Write-Host "SHA-256  $sha"
    Write-Host "Target   $endpoint"
    Write-Host "Fields   mcVersion=$McVersion channel=$Channel commit=$Commit"
    Write-Host "Changes  $Changes"

    if ($DryRun) {
        Write-Host 'Dry run: nothing uploaded.' -ForegroundColor Yellow
        exit 0
    }

    # A variable added in Windows settings only reaches processes started afterwards,
    # so an older shell falls back to the stored user or machine value.
    if (-not $env:DRAKGG_API_TOKEN) {
        $stored = [Environment]::GetEnvironmentVariable('DRAKGG_API_TOKEN', 'User')
        if (-not $stored) { $stored = [Environment]::GetEnvironmentVariable('DRAKGG_API_TOKEN', 'Machine') }
        if ($stored) { $env:DRAKGG_API_TOKEN = $stored }
    }
    if (-not $env:DRAKGG_API_TOKEN) {
        throw 'Set DRAKGG_API_TOKEN to a WAPIC API key with panel.software.publish before publishing.'
    }
    $curl = (Get-Command curl.exe -ErrorAction SilentlyContinue).Source
    if (-not $curl) { throw 'curl.exe is required (it ships with Windows 10 and later).' }

    if (-not $Force) {
        $answer = Read-Host "Publish this jar as the next $Project $McVersion $Channel build? [y/N]"
        if ($answer -notmatch '^(y|yes)$') { Write-Host 'Cancelled.'; exit 1 }
    }

    $headerFile = [System.IO.Path]::GetTempFileName()
    $bodyFile = [System.IO.Path]::GetTempFileName()
    try {
        [System.IO.File]::WriteAllText($headerFile, "Authorization: Bearer $($env:DRAKGG_API_TOKEN)")
        $status = & $curl --silent --show-error --output $bodyFile --write-out '%{http_code}' `
            --header "@$headerFile" `
            --form-string "mcVersion=$McVersion" `
            --form-string "channel=$Channel" `
            --form-string "commit=$Commit" `
            --form-string "changes=$Changes" `
            --form "file=@$Jar;type=application/java-archive" `
            $endpoint
        if ($LASTEXITCODE -ne 0) { throw "curl failed with exit code $LASTEXITCODE" }
        $body = Get-Content -LiteralPath $bodyFile -Raw
    } finally {
        Remove-Item -LiteralPath $headerFile, $bodyFile -Force -ErrorAction SilentlyContinue
    }

    $json = $null
    try { $json = $body | ConvertFrom-Json } catch { }
    if ($status -ne '201' -or -not $json -or -not $json.success) {
        $message = if ($json -and $json.message) { $json.message } else { $body }
        throw "Upload failed (HTTP $status): $message"
    }
    $build = $json.data
    if ($build.sha256 -ne $sha) { throw "The API recorded SHA-256 $($build.sha256), expected $sha." }
    Write-Host "Published $Project $($build.mcVersion) build #$($build.build)." -ForegroundColor Green
    Write-Host "Download  $($ApiUrl.TrimEnd('/'))$($build.downloadHref)"
    exit 0
} catch {
    Write-Host "publish-jar: $($_.Exception.Message)" -ForegroundColor Red
    exit 1
}
