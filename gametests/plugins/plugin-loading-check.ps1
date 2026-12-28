#Requires -Version 5.1

<#
.SYNOPSIS
    Checks how a FastPaper jar loads and enables plugins.

.DESCRIPTION
    Compiles the small plugins in src\ against the API of the jar under test,
    starts the jar on 127.0.0.1 with them and checks the results they write:
    dependency order, undeclared lookups, main-thread API in onEnable,
    listener order, shared registries, libraries and the class cache.

    By default it starts the jar with async enabling (cold, warm and with a
    damaged class cache) and without it (cold and warm), at most two servers
    at a time, and compares the two. The plugins stop the server once they
    have reported. A server that hangs is ended after -TimeoutSeconds and its
    threads are written next to its log. Only servers started by this script
    are ever stopped.

    Needs a JDK 25 and node, and internet access for one small Maven library.

    Exit code: 0 passed, 1 a check failed, 2 the test could not run.

.PARAMETER Jar
    Server jar. Default: the newest *-server.jar in <repo>\deploy.

.PARAMETER Mode
    both (default), async or serial (plugins.async.try-all off).

.PARAMETER Repeat
    Async starts to run in total, to look for races. The extra ones add
    random delays to the plugins. Default 1.

.PARAMETER Port
    First server port; the next one is used too. Default 25615.

.PARAMETER Memory
    Heap size of each server. Default 2G.

.PARAMETER TimeoutSeconds
    How long one server may take from start to exit. Default 120.

.PARAMETER WorkDir
    Folder for the servers. Default <repo>\paper-server\build\plugin-loading-check.
    A folder that already has files in it and was not created by this script
    is refused.

.PARAMETER JavaHome
    JDK to use. Default: java and javac from PATH.

.PARAMETER DryRun
    Print what would run without writing or starting anything.

.EXAMPLE
    PS> .\gametests\plugins\plugin-loading-check.ps1
    Checks the newest jar in deploy\ in both modes.

.EXAMPLE
    PS> .\gametests\plugins\plugin-loading-check.ps1 -Mode async -Repeat 10
    Looks for races in async enabling.

.EXAMPLE
    PS> .\gametests\plugins\plugin-loading-check.ps1 -Jar old.jar -Mode serial
    Checks the test plugins themselves on a jar without async enabling.
#>
[CmdletBinding()]
param(
    [string]$Jar,
    [ValidateSet('both', 'async', 'serial')]
    [string]$Mode = 'both',
    [ValidateRange(1, 1000)]
    [int]$Repeat = 1,
    [ValidateRange(1, 65534)]
    [int]$Port = 25615,
    [string]$Memory = '2G',
    [ValidateRange(20, 3600)]
    [int]$TimeoutSeconds = 120,
    [string]$WorkDir,
    [string]$JavaHome,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$exitCode = 2

function Assert-PortFree([int]$Number) {
    $listener = New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback), $Number
    try { $listener.Start() } catch { throw "Port $Number is in use. Pass another -Port." } finally { $listener.Stop() }
}

function Find-Tool([string]$Name) {
    $path = if ($JavaHome -and $Name -ne 'node') { Join-Path $JavaHome "bin\$Name.exe" } else { $Name }
    $command = Get-Command $path -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $command) { throw "'$path' not found." }
    return $command.Source
}

try {
    if (-not $Jar) {
        $newest = Get-ChildItem -Path (Join-Path $root 'deploy') -Filter '*-server.jar' -File -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $newest) { throw 'No *-server.jar in deploy. Run scripts\build-deploy first, or pass -Jar.' }
        $Jar = $newest.FullName
    }
    if (-not (Test-Path -LiteralPath $Jar -PathType Leaf)) { throw "Jar not found: $Jar" }
    $Jar = (Resolve-Path -LiteralPath $Jar).Path

    if (-not $WorkDir) { $WorkDir = Join-Path $root 'paper-server\build\plugin-loading-check' }
    $WorkDir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($WorkDir)
    $marker = Join-Path $WorkDir '.plugin-loading-check'
    if ((Test-Path -LiteralPath $WorkDir) -and -not (Test-Path -LiteralPath $marker) -and (Get-ChildItem -LiteralPath $WorkDir -Force | Select-Object -First 1)) {
        throw "$WorkDir has files in it and was not created by this script. Pass another -WorkDir."
    }

    $node = Find-Tool 'node'
    $nodeArgs = @((Join-Path $PSScriptRoot 'plugin-loading-check.mjs'), '--jar', $Jar, '--work-dir', $WorkDir,
        '--java', (Find-Tool 'java'), '--javac', (Find-Tool 'javac'), '--mode', $Mode, '--repeat', $Repeat,
        '--port', $Port, '--memory', $Memory, '--timeout', $TimeoutSeconds)
    Write-Host "Jar      $Jar"
    Write-Host "Servers  $WorkDir (127.0.0.1:$Port and $($Port + 1), $Memory each)"
    Write-Host "Mode     $Mode, $Repeat async start(s)"
    if ($DryRun) {
        Write-Host "> $node $($nodeArgs -join ' ')" -ForegroundColor Cyan
        exit 0
    }

    Assert-PortFree $Port
    Assert-PortFree ($Port + 1)
    New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
    [IO.File]::WriteAllText($marker, "Test server folder of gametests/plugins/plugin-loading-check.ps1; its contents are replaced by each run.`n")
    & $node @nodeArgs
    $exitCode = $LASTEXITCODE
} catch {
    Write-Host "plugin-loading-check: $($_.Exception.Message)" -ForegroundColor Red
    $exitCode = 2
}
exit $exitCode
