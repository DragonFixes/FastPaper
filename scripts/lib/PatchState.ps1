#Requires -Version 5.1

# Shared by build-deploy, apply-patches and fast-build-dirs: remembers which patches the
# generated Minecraft tree was built from, and allows one build per repository at a time.

# Everything applyPatches reads. A change to any of these needs a new apply.
$script:PatchInputs = @('paper-server/patches', 'build-data', 'paper-server/build.gradle.kts', 'build.gradle.kts',
    'settings.gradle.kts', 'gradle.properties', 'gradle')

function Get-PatchStampFile([string]$Root) {
    # Inside the generated repository's .git, so it disappears together with the tree it describes.
    Join-Path $Root 'paper-server\src\minecraft\java\.git\fastpaper-applied-patches'
}

# Returns a description of the patches and of the generated tree, or $null when either has
# uncommitted changes or is missing, in which case the patches have to be applied.
function Get-PatchState([string]$Root) {
    $state = @()
    $dirty = & git -C $Root status --porcelain --untracked-files=all -- $script:PatchInputs
    if ($LASTEXITCODE -ne 0 -or $dirty) { return $null }
    $files = & git -C $Root ls-files -s -- $script:PatchInputs
    if ($LASTEXITCODE -ne 0 -or -not $files) { return $null }
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $bytes = [Text.Encoding]::UTF8.GetBytes(($files -join "`n"))
        $state += 'inputs ' + [BitConverter]::ToString($sha.ComputeHash($bytes)).Replace('-', '')
    } finally { $sha.Dispose() }

    foreach ($name in 'java', 'resources') {
        $tree = Join-Path $Root "paper-server\src\minecraft\$name"
        # Without its own .git, git would answer for the FastPaper repository instead.
        if (-not (Test-Path -LiteralPath (Join-Path $tree '.git'))) { return $null }
        foreach ($unfinished in 'index.lock', 'rebase-apply', 'rebase-merge') {
            if (Test-Path -LiteralPath (Join-Path $tree ".git\$unfinished")) { return $null }
        }
        $dirty = & git -C $tree status --porcelain
        if ($LASTEXITCODE -ne 0 -or $dirty) { return $null }
        $head = & git -C $tree rev-parse HEAD
        if ($LASTEXITCODE -ne 0) { return $null }
        $state += "$name $head"
    }
    return ($state -join "`n")
}

function Test-PatchesApplied([string]$Root) {
    $stamp = Get-PatchStampFile $Root
    if (-not (Test-Path -LiteralPath $stamp)) { return $false }
    $state = Get-PatchState $Root
    if (-not $state) { return $false }
    return ([IO.File]::ReadAllText($stamp) -ceq $state)
}

function Clear-PatchStamp([string]$Root) {
    $stamp = Get-PatchStampFile $Root
    if (Test-Path -LiteralPath $stamp) { Remove-Item -LiteralPath $stamp -Force }
}

function Save-PatchStamp([string]$Root) {
    $state = Get-PatchState $Root
    if ($state) { [IO.File]::WriteAllText((Get-PatchStampFile $Root), $state) }
}

# Two builds in one repository rewrite the same files. The lock is released when the
# returned stream is closed or the process ends.
function Enter-BuildLock([string]$Root) {
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $hash = $sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($Root.TrimEnd('\').ToLowerInvariant()))
    } finally { $sha.Dispose() }
    $name = 'fastpaper-build-' + [BitConverter]::ToString($hash, 0, 6).Replace('-', '') + '.lock'
    try {
        return [IO.File]::Open((Join-Path ([IO.Path]::GetTempPath()) $name), 'OpenOrCreate', 'ReadWrite', 'None')
    } catch [IO.IOException] {
        throw 'Another FastPaper build is already running in this repository. Wait for it to finish, or stop it first.'
    }
}
