#Requires -Version 5.1

# Shared by build-deploy and publish-server: keeps the newest server jars in deploy\cache, and finds the one
# built from the same code as the current commit, so a tested jar is published without building it again.

$script:CachedJarsKept = 5

# Everything counts as server code except what cannot end up in the jar.
$script:ServerCode = @('.', ':(exclude,glob)**/*.md', ':(exclude)docs', ':(exclude)scripts', ':(exclude)gametests',
    ':(exclude)fastpaper-loader', ':(exclude).github')

function Get-JarCacheFolder([string]$Root) {
    Join-Path $Root 'deploy\cache'
}

# Whether the working tree or the generated Minecraft tree holds server code that is in no commit.
function Test-UncommittedServerCode([string]$Root) {
    $dirty = & git -C $Root status --porcelain --untracked-files=all -- $script:ServerCode
    if ($LASTEXITCODE -ne 0 -or $dirty) { return $true }
    foreach ($name in 'java', 'resources') {
        $tree = Join-Path $Root "paper-server\src\minecraft\$name"
        # Without its own .git, git would answer for the FastPaper repository instead.
        if (-not (Test-Path -LiteralPath (Join-Path $tree '.git'))) { continue }
        $dirty = & git -C $tree status --porcelain
        if ($LASTEXITCODE -ne 0 -or $dirty) { return $true }
    }
    return $false
}

# The commit in a jar's name (fastpaper-<mc>-<short hash>-server.jar), or $null when the repository lacks it.
function Get-JarCommit([string]$Root, [string]$Name) {
    $match = [regex]::Match($Name, '-([0-9a-f]{7,40})-server\.jar$')
    if (-not $match.Success) { return $null }
    $commit = & git -C $Root rev-parse --verify --quiet "$($match.Groups[1].Value)^{commit}"
    if ($LASTEXITCODE -ne 0 -or -not $commit) { return $null }
    return "$commit".Trim()
}

# Whether a commit holds the same server code as HEAD.
function Test-SameServerCode([string]$Root, [string]$Commit) {
    & git -C $Root diff --quiet $Commit HEAD -- $script:ServerCode
    return $LASTEXITCODE -eq 0
}

# Caches a jar that was built from committed code. Returns the cached path, or $null when it was not cached.
function Save-CachedJar([string]$Root, [string]$Jar) {
    $commit = Get-JarCommit $Root (Split-Path -Leaf $Jar)
    if (-not $commit -or (Test-UncommittedServerCode $Root) -or -not (Test-SameServerCode $Root $commit)) { return $null }
    $folder = Get-JarCacheFolder $Root
    if (-not (Test-Path -LiteralPath $folder)) { New-Item -ItemType Directory -Path $folder | Out-Null }
    $target = Join-Path $folder (Split-Path -Leaf $Jar)
    Copy-Item -LiteralPath $Jar -Destination $target -Force
    (Get-Item -LiteralPath $target).LastWriteTime = Get-Date
    Get-ChildItem -LiteralPath $folder -Filter '*-server.jar' -File | Sort-Object LastWriteTime -Descending |
        Select-Object -Skip $script:CachedJarsKept | ForEach-Object { Remove-Item -LiteralPath $_.FullName -Force }
    return $target
}

# The newest cached jar with the same server code as HEAD, or $null.
function Find-CachedJar([string]$Root) {
    if (Test-UncommittedServerCode $Root) { return $null }
    $jars = Get-ChildItem -LiteralPath (Get-JarCacheFolder $Root) -Filter '*-server.jar' -File -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending
    foreach ($jar in $jars) {
        $commit = Get-JarCommit $Root $jar.Name
        if ($commit -and (Test-SameServerCode $Root $commit)) { return $jar.FullName }
    }
    return $null
}
