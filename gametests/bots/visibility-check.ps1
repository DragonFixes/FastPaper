#Requires -Version 5.1

<#
.SYNOPSIS
    Runs the visibility anti-xray network test against a FastPaper jar.

.DESCRIPTION
    Writes server.properties and config\leaf-global.yml into a work folder of
    its own, starts the jar there bound to 127.0.0.1, runs
    visibility-check.mjs against it, and stops the server again, also after a
    failure or Ctrl+C. Only the server started by this script is stopped.

    Exit code: 0 passed, 1 a check failed, 2 the test could not run.

.PARAMETER Jar
    Server jar. Default: the newest *-server.jar in <repo>\deploy.

.PARAMETER Mode
    scenes (default): builds known scenes in a flat world and checks every
    block, block entity, entity and light section the client is sent.
    walk: flies through the caves of a normal world and counts ghost blocks.
    stats: prints the bytes of chunk data received in a normal world.

.PARAMETER FeatureOff
    Turns misc.visibility-anti-xray off. scenes and walk then require every
    block to be real, which checks the test itself; stats gives the numbers
    to compare with.

.PARAMETER Port
    Server port. Default 25595.

.PARAMETER RconPort
    RCON port. Default: Port + 1.

.PARAMETER Memory
    Heap size for -Xms and -Xmx. Default 2G.

.PARAMETER WorkDir
    Server folder. Default <repo>\paper-server\build\visibility-check. Its
    worlds are deleted before each run. A folder that already has files in it
    and was not created by this script is refused.

.PARAMETER KeepWorld
    Do not delete the worlds first. Not for scenes, which need a fresh one.

.PARAMETER RehideSeconds
    rehide-after-seconds for the test server. Default 5, to keep it short.

.PARAMETER RevealMs
    How long the room behind a broken wall may take to appear. Default 1000.

.PARAMETER Seed
    Seed for the places visited by walk. Default 1.

.PARAMETER Sites
    Caves visited by walk. Default 10.

.PARAMETER Hops
    Flights per cave in walk. Default 6.

.PARAMETER Java
    Java executable. Default "java" from PATH.

.PARAMETER DryRun
    Print what would run without writing, deleting or starting anything.

.EXAMPLE
    PS> .\gametests\bots\visibility-check.ps1
    Checks the newest jar in deploy\ with the scenes.

.EXAMPLE
    PS> .\gametests\bots\visibility-check.ps1 -Jar deploy\fastpaper.jar -Mode walk -Sites 20

.EXAMPLE
    PS> .\gametests\bots\visibility-check.ps1 -Mode stats
    PS> .\gametests\bots\visibility-check.ps1 -Mode stats -FeatureOff
    Compares the chunk data sent with the feature on and off.
#>
[CmdletBinding()]
param(
    [string]$Jar,
    [ValidateSet('scenes', 'walk', 'stats')]
    [string]$Mode = 'scenes',
    [switch]$FeatureOff,
    [ValidateRange(1, 65534)]
    [int]$Port = 25595,
    [int]$RconPort = 0,
    [string]$Memory = '2G',
    [string]$WorkDir,
    [switch]$KeepWorld,
    [int]$RehideSeconds = 5,
    [int]$RevealMs = 1000,
    [int]$Seed = 1,
    [int]$Sites = 10,
    [int]$Hops = 6,
    [string]$Java = 'java',
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$bot = Join-Path $PSScriptRoot 'visibility-check.mjs'
$bootTimeoutSeconds = 600
$server = $null
$exitCode = 2

function Write-TextFile([string]$Path, [string[]]$Lines) {
    # UTF-8 without a byte order mark, which Windows PowerShell's Set-Content cannot write.
    [IO.File]::WriteAllText($Path, ($Lines -join "`n") + "`n", (New-Object Text.UTF8Encoding $false))
}

function Assert-PortFree([int]$Number) {
    $listener = New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback), $Number
    try { $listener.Start() } catch { throw "Port $Number is in use. Pass another -Port." } finally { $listener.Stop() }
}

# The server may still have the log open for writing.
function Read-SharedFile([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path)) { return '' }
    $stream = New-Object IO.FileStream $Path, ([IO.FileMode]::Open), ([IO.FileAccess]::Read), ([IO.FileShare]::ReadWrite)
    $reader = New-Object IO.StreamReader $stream
    try { return $reader.ReadToEnd() } finally { $reader.Dispose() }
}

try {
    if (-not $RconPort) { $RconPort = $Port + 1 }
    if ($KeepWorld -and $Mode -eq 'scenes') { throw '-KeepWorld does not work with -Mode scenes, which builds in a fresh world.' }
    if (-not $Jar) {
        $newest = Get-ChildItem -Path (Join-Path $root 'deploy') -Filter '*-server.jar' -File -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $newest) { throw 'No *-server.jar in deploy. Run scripts\build-deploy first, or pass -Jar.' }
        $Jar = $newest.FullName
    }
    if (-not (Test-Path -LiteralPath $Jar -PathType Leaf)) { throw "Jar not found: $Jar" }
    $Jar = (Resolve-Path -LiteralPath $Jar).Path
    foreach ($tool in $Java, 'node') {
        if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) { throw "'$tool' not found." }
    }

    if (-not $WorkDir) { $WorkDir = Join-Path $root 'paper-server\build\visibility-check' }
    $WorkDir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($WorkDir)
    $marker = Join-Path $WorkDir '.visibility-check'
    if ((Test-Path -LiteralPath $WorkDir) -and -not (Test-Path -LiteralPath $marker) -and (Get-ChildItem -LiteralPath $WorkDir -Force | Select-Object -First 1)) {
        throw "$WorkDir has files in it and was not created by this script. Pass another -WorkDir."
    }

    $feature = if ($FeatureOff) { 'off' } else { 'on' }
    $javaArgs = @("-Xms$Memory", "-Xmx$Memory", '-Dcom.mojang.eula.agree=true', '-Ddisable.watchdog=true',
        '-jar', "`"$Jar`"", '--nogui', '--noconsole')
    $botArgs = @($bot, '--port', $Port, '--rcon-port', $RconPort, '--feature', $feature, '--rehide', $RehideSeconds,
        '--reveal-ms', $RevealMs, '--seed', $Seed, '--sites', $Sites, '--hops', $Hops)
    if ($Mode -ne 'scenes') { $botArgs += "--$Mode" }

    Write-Host "Jar      $Jar"
    Write-Host "Server   $WorkDir (127.0.0.1:$Port, RCON $RconPort, $Memory)"
    Write-Host "Mode     $Mode, visibility-anti-xray $feature"
    if ($DryRun) {
        Write-Host "> $Java $($javaArgs -join ' ')" -ForegroundColor Cyan
        Write-Host "> node $($botArgs -join ' ')" -ForegroundColor Cyan
        exit 0
    }

    Assert-PortFree $Port
    Assert-PortFree $RconPort
    New-Item -ItemType Directory -Path (Join-Path $WorkDir 'config') -Force | Out-Null
    Write-TextFile $marker @('Test server folder of gametests/bots/visibility-check.ps1; its worlds are deleted before each run.')
    if (-not $KeepWorld) {
        foreach ($world in 'world', 'world_nether', 'world_the_end') {
            $path = Join-Path $WorkDir $world
            if (Test-Path -LiteralPath $path) { Remove-Item -LiteralPath $path -Recurse -Force }
        }
    }

    $password = [Guid]::NewGuid().ToString('N')
    $properties = @(
        'online-mode=false', 'server-ip=127.0.0.1', "server-port=$Port",
        'enable-rcon=true', 'rcon.ip=127.0.0.1', "rcon.port=$RconPort", "rcon.password=$password", 'broadcast-rcon-to-ops=false',
        'enable-query=false', 'white-list=false', 'max-players=4', 'allow-flight=true', 'spawn-protection=0',
        'difficulty=peaceful', 'gamemode=survival', 'force-gamemode=true', 'motd=visibility-check'
    )
    if ($Mode -eq 'scenes') {
        # y -64 bedrock, -63..-1 deepslate, 0..59 stone, 60..63 dirt. The void biome keeps animals and grass away.
        $properties += @(
            'level-type=minecraft\:flat', 'level-seed=visibility', 'generate-structures=false',
            ('generator-settings={"layers"\:[{"block"\:"minecraft\:bedrock","height"\:1},{"block"\:"minecraft\:deepslate","height"\:63},' +
                '{"block"\:"minecraft\:stone","height"\:60},{"block"\:"minecraft\:dirt","height"\:4}],"biome"\:"minecraft\:the_void"}'),
            'view-distance=6', 'simulation-distance=4'
        )
    } else {
        $properties += @('level-seed=visibility-walk', 'generate-structures=true', 'view-distance=8', 'simulation-distance=4')
    }
    Write-TextFile (Join-Path $WorkDir 'server.properties') $properties
    Write-TextFile (Join-Path $WorkDir 'eula.txt') @('eula=true')
    # Every other key gets its default from the server.
    Write-TextFile (Join-Path $WorkDir 'config\leaf-global.yml') @(
        'misc:', '  visibility-anti-xray:', "    enabled: $((-not $FeatureOff).ToString().ToLowerInvariant())",
        "    rehide-after-seconds: $RehideSeconds"
    )
    & node $bot --write-datapack (Join-Path $WorkDir 'world')
    if ($LASTEXITCODE -ne 0) { throw 'Could not write the datapack.' }

    $out = Join-Path $WorkDir 'server.log'
    $err = Join-Path $WorkDir 'server-errors.log'
    $server = Start-Process -FilePath $Java -ArgumentList $javaArgs -WorkingDirectory $WorkDir -NoNewWindow -PassThru `
        -RedirectStandardOutput $out -RedirectStandardError $err
    # The exit code can only be read later if the process handle was opened while it ran.
    [void]$server.Handle
    Write-Host "Starting the server (pid $($server.Id), log $out)"
    $deadline = (Get-Date).AddSeconds($bootTimeoutSeconds)
    while ((Read-SharedFile $out) -notmatch 'Done \(') {
        if ($server.HasExited) { throw "The server exited while starting. See $out and $err" }
        if ((Get-Date) -gt $deadline) { throw "The server did not start within $bootTimeoutSeconds seconds. See $out" }
        Start-Sleep -Seconds 1
    }

    $env:VISIBILITY_RCON_PASSWORD = $password
    & node @botArgs
    $exitCode = $LASTEXITCODE

    $problems = @((Read-SharedFile $out) -split "`n" | Where-Object { $_ -match '/(ERROR|FATAL)\]|[Vv]isibility.*(Exception|Error)' })
    if ($problems.Count -gt 0) {
        Write-Host "`nErrors in the server log ($($problems.Count) lines, see $out):" -ForegroundColor Yellow
        $problems | Select-Object -First 10 | ForEach-Object { Write-Host "  $($_.TrimEnd())" }
    }
} catch {
    Write-Host "visibility-check: $($_.Exception.Message)" -ForegroundColor Red
    $exitCode = 2
} finally {
    if ($server) {
        if ($server.HasExited) { Write-Host "The server ended on its own, exit code $($server.ExitCode)" }
        if (-not $server.HasExited -and $env:VISIBILITY_RCON_PASSWORD) {
            Write-Host 'Stopping the server'
            try { & node $bot --rcon-port $RconPort --rcon stop 2>&1 | Out-Null } catch { }
            [void]$server.WaitForExit(60000)
        }
        if (-not $server.HasExited) {
            Write-Host 'The server did not stop on its own; ending its process'
            try { $server.Kill(); [void]$server.WaitForExit(10000) } catch { }
        }
    }
    Remove-Item Env:\VISIBILITY_RCON_PASSWORD -ErrorAction SilentlyContinue
}
exit $exitCode
