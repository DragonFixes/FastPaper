#Requires -Version 5.1

<#
.SYNOPSIS
    Moves the generated build folders to a faster drive and links them back.

.DESCRIPTION
    A build writes thousands of small files, which takes minutes on a hard drive.
    This script moves the git-ignored, generated folders (the patched Minecraft
    tree and Gradle's build output) to another drive and
    leaves a directory junction at each old path, so every tool keeps using the
    same paths. The repository itself, with its history and patches, stays where
    it is.

    Each folder is copied, the copy's file count and size are checked, and only
    then is the original deleted. A folder that does not exist yet is linked to a
    new, empty one, and folders that are already linked are skipped, so the script
    can be run again. Close running builds first; it refuses to start
    during a build-deploy. Exits non-zero on failure.

.PARAMETER Path
    Folder on the fast drive. Default: %LOCALAPPDATA%\FastPaper\build-dirs.

.PARAMETER Undo
    Copy the folders back into the repository and remove the links.

.PARAMETER DryRun
    Show what would be moved without changing anything.

.PARAMETER Force
    Skip the confirmation prompt.

.EXAMPLE
    PS> .\scripts\fast-build-dirs.ps1 -DryRun
    Shows which folders would move, and where to.

.EXAMPLE
    PS> .\scripts\fast-build-dirs.ps1 -Force
    Moves the folders without asking.

.EXAMPLE
    PS> .\scripts\fast-build-dirs.ps1 -Undo
    Moves the folders back into the repository.
#>
[CmdletBinding()]
param(
    [string]$Path = (Join-Path $env:LOCALAPPDATA 'FastPaper\build-dirs'),
    [switch]$Undo,
    [switch]$DryRun,
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
. (Join-Path $PSScriptRoot 'lib\PatchState.ps1')

$folders = @('paper-server\src\minecraft', 'paper-server\build', 'paper-api\build')

function Get-Link([string]$Folder) {
    $item = Get-Item -LiteralPath $Folder -Force -ErrorAction SilentlyContinue
    if ($item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { return @($item.Target)[0] }
    return $null
}

function Get-Contents([string]$Folder) {
    $sum = Get-ChildItem -LiteralPath $Folder -Recurse -Force -File | Measure-Object -Property Length -Sum
    return "$($sum.Count) files, $([long]$sum.Sum) bytes"
}

# Copies a folder and throws unless the copy holds the same number of files and bytes.
function Copy-Folder([string]$From, [string]$To) {
    if ((Test-Path -LiteralPath $To) -and (Get-ChildItem -LiteralPath $To -Force | Select-Object -First 1)) {
        throw "$To is not empty. Check what it holds, then delete it and run this again."
    }
    & robocopy $From $To /E /COPY:DAT /DCOPY:DAT /MT:16 /R:1 /W:1 /NFL /NDL /NJH /NJS /NP | Out-Null
    if ($LASTEXITCODE -ge 8) { throw "Copying $From failed (robocopy exit $LASTEXITCODE). The original is untouched." }
    $before = Get-Contents $From
    $after = Get-Contents $To
    if ($before -ne $after) { throw "The copy of $From differs ($before, copy has $after). The original is untouched." }
    return $after
}

$lock = $null
try {
    if (-not $DryRun) { $lock = Enter-BuildLock $root }

    $work = @()
    foreach ($folder in $folders) {
        $here = Join-Path $root $folder
        $link = Get-Link $here
        if ($Undo) {
            if ($link) { $work += [pscustomobject]@{ Here = $here; There = $link } }
        } elseif ($link) {
            Write-Host "Already linked: $folder -> $link"
        } elseif (Test-Path -LiteralPath $here) {
            $work += [pscustomobject]@{ Here = $here; There = Join-Path $Path ($folder -replace '\\', '-') }
        } else {
            $work += [pscustomobject]@{ Here = $here; There = Join-Path $Path ($folder -replace '\\', '-'); New = $true }
        }
    }
    if (-not $work) { Write-Host 'Nothing to do.'; exit 0 }

    foreach ($item in $work) {
        if ($Undo) { Write-Host "Move back: $($item.There) -> $($item.Here)" }
        elseif ($item.New) { Write-Host "New, empty: $($item.Here) -> $($item.There)" }
        else { Write-Host "Move: $($item.Here) -> $($item.There)" }
    }
    if ($DryRun) { exit 0 }
    if (-not $Force -and (Read-Host 'Move these folders? (y/N)') -notmatch '^y(es)?$') { Write-Host 'Cancelled.'; exit 1 }

    foreach ($item in $work) {
        if ($item.New) {
            if ((Test-Path -LiteralPath $item.There) -and (Get-ChildItem -LiteralPath $item.There -Force | Select-Object -First 1)) {
                throw "$($item.There) is not empty. Check what it holds, then delete it and run this again."
            }
            New-Item -ItemType Directory -Path $item.There, (Split-Path $item.Here) -Force | Out-Null
            New-Item -ItemType Junction -Path $item.Here -Target $item.There | Out-Null
            Write-Host "Linked $($item.Here)" -ForegroundColor Green
            continue
        }
        # Swapping the folder and the link are two renames, so a failure can be put back.
        $aside = "$($item.Here).moving"
        if (Test-Path -LiteralPath $aside) { throw "$aside is left over from an earlier run. Check it first." }
        if ($Undo) {
            $contents = Copy-Folder $item.There $aside
            [IO.Directory]::Delete($item.Here)
            Rename-Item -LiteralPath $aside -NewName (Split-Path $item.Here -Leaf)
            Remove-Item -LiteralPath $item.There -Recurse -Force
        } else {
            $contents = Copy-Folder $item.Here $item.There
            Rename-Item -LiteralPath $item.Here -NewName (Split-Path $aside -Leaf)
            try {
                New-Item -ItemType Junction -Path $item.Here -Target $item.There | Out-Null
            } catch {
                Rename-Item -LiteralPath $aside -NewName (Split-Path $item.Here -Leaf)
                throw
            }
            Remove-Item -LiteralPath $aside -Recurse -Force
        }
        Write-Host "Moved $($item.Here) ($contents)" -ForegroundColor Green
    }
    exit 0
} catch {
    Write-Error $_ -ErrorAction Continue
    exit 1
} finally {
    if ($lock) { $lock.Dispose() }
}
