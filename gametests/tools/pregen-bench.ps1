#Requires -Version 5.1

<#
.SYNOPSIS
    Measures how many chunks per second a FastPaper jar generates.

.DESCRIPTION
    Starts the jar on 127.0.0.1 in a folder of its own with a new world and a
    fixed seed, generates a square of chunks with /pregen or with Chunky, and
    prints the chunks per second.

    The rate is measured the same way for both: from the progress lines on the
    console, leaving out the first -WarmupSeconds. The run ends when the area
    is done, after -MaxSeconds, or as soon as the server exits or stops making
    progress. The server is always ended, and only the one this script started.

    With the defaults a run takes about a minute.

    Exit code: 0 measured, 1 the server failed or stalled, 2 the test could
    not run.

.PARAMETER Jar
    Server jar. Default: the newest *-server.jar in <repo>\deploy.

.PARAMETER ChunkyJar
    Chunky plugin jar. Generates with Chunky instead of /pregen.

.PARAMETER Radius
    Radius of the square around 0, 0 in blocks. Default 800 (about 10,000 chunks).

.PARAMETER World
    World to generate. Default minecraft:overworld.

.PARAMETER Seed
    World seed. Default fastpaper-bench.

.PARAMETER WarmupSeconds
    Time after the start of generation that is not measured. Default 10.

.PARAMETER MaxSeconds
    Longest time to generate. 0 always finishes the area. Default 40.

.PARAMETER WorkerThreads
    Chunk worker threads. 0 (default) lets the server choose.

.PARAMETER Cpus
    Logical CPUs the server may use, to imitate a small host. 0 (default)
    means all. The JVM sees this many. Code that asks Windows for the core
    count still sees the whole machine, so pass -WorkerThreads as well.

.PARAMETER Memory
    Heap size. Default 3G.

.PARAMETER JvmArgs
    More JVM arguments, separated by spaces, for example
    "-Dfastpaper.directSectionNbt=false -XX:+UseZGC".

.PARAMETER Port
    Server port. Default 25625. Runs with different ports can go side by side.

.PARAMETER Java
    Java executable. Default "java" from PATH.

.PARAMETER WorkDir
    Server folder. Default <repo>\paper-server\build\pregen-bench\<port>.
    A folder that already has files in it and was not created by this script
    is refused.

.PARAMETER DryRun
    Print what would run without writing or starting anything.

.EXAMPLE
    PS> .\gametests\tools\pregen-bench.ps1
    Measures /pregen in the newest jar in deploy\.

.EXAMPLE
    PS> .\gametests\tools\pregen-bench.ps1 -ChunkyJar C:\Jars\Chunky.jar
    Measures Chunky on the same area and seed.

.EXAMPLE
    PS> .\gametests\tools\pregen-bench.ps1 -Cpus 2 -WorkerThreads 1
    Imitates a host with 2 CPUs.

.EXAMPLE
    PS> .\gametests\tools\pregen-bench.ps1 -JvmArgs "-Dfastpaper.directSectionNbt=false"
    Measures with one optimization turned off.
#>
[CmdletBinding()]
param(
    [string]$Jar,
    [string]$ChunkyJar,
    [ValidateRange(64, 100000)]
    [int]$Radius = 800,
    [string]$World = 'minecraft:overworld',
    [string]$Seed = 'fastpaper-bench',
    [ValidateRange(0, 3600)]
    [int]$WarmupSeconds = 10,
    [ValidateRange(0, 86400)]
    [int]$MaxSeconds = 40,
    [ValidateRange(0, 256)]
    [int]$WorkerThreads = 0,
    [ValidateRange(0, 62)]
    [int]$Cpus = 0,
    [ValidatePattern('^\d+[MmGg]$')]
    [string]$Memory = '3G',
    [string]$JvmArgs = '',
    [ValidateRange(1, 65535)]
    [int]$Port = 25625,
    [string]$Java = 'java',
    [string]$WorkDir,
    [switch]$DryRun
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$markerName = '.pregen-bench'
$bootTimeoutSeconds = 150
$stallSeconds = 30
# Folders the server unpacks itself into; keeping them makes later starts faster.
$kept = @('cache', 'libraries', 'versions', $markerName)
$exitCode = 2
$process = $null
$log = $null

function Format-Argument([string]$Value) {
    if ($Value -match '[\s"]') { return '"' + $Value.Replace('"', '\"') + '"' }
    return $Value
}

function Write-TextFile([string]$Path, [string[]]$Lines) {
    [IO.File]::WriteAllText($Path, ($Lines -join "`n") + "`n", (New-Object Text.UTF8Encoding $false))
}

function Resolve-File([string]$Path, [string]$What) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "$What not found: $Path" }
    return (Resolve-Path -LiteralPath $Path).Path
}

# Returns the next console line, or $null when none arrives within the time given.
function Read-ConsoleLine([int]$Milliseconds) {
    if ($null -eq $script:pendingRead) { $script:pendingRead = $script:process.StandardOutput.ReadLineAsync() }
    if (-not $script:pendingRead.Wait($Milliseconds)) { return $null }
    $line = $script:pendingRead.Result
    $script:pendingRead = $null
    if ($null -eq $line) {
        $script:consoleClosed = $true
        return $null
    }
    $script:log.WriteLine($line)
    return $line
}

function Send-Command([string]$Command) {
    $script:process.StandardInput.WriteLine($Command)
    $script:process.StandardInput.Flush()
}

try {
    if (-not $Jar) {
        $newest = Get-ChildItem -Path (Join-Path $root 'deploy') -Filter '*-server.jar' -File -ErrorAction SilentlyContinue |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $newest) { throw 'No *-server.jar in deploy. Run scripts\build-deploy first, or pass -Jar.' }
        $Jar = $newest.FullName
    }
    $Jar = Resolve-File $Jar 'Jar'
    $engine = 'pregen'
    if ($ChunkyJar) {
        $ChunkyJar = Resolve-File $ChunkyJar 'Chunky jar'
        $engine = 'chunky'
    }
    $javaCommand = Get-Command $Java -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $javaCommand) { throw "'$Java' not found." }
    if ($Cpus -gt [Environment]::ProcessorCount) { throw "This computer has $([Environment]::ProcessorCount) logical CPUs." }

    if (-not $WorkDir) { $WorkDir = Join-Path $root "paper-server\build\pregen-bench\$Port" }
    $WorkDir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($WorkDir)
    $marker = Join-Path $WorkDir $markerName
    if ((Test-Path -LiteralPath $WorkDir) -and -not (Test-Path -LiteralPath $marker) -and (Get-ChildItem -LiteralPath $WorkDir -Force | Select-Object -First 1)) {
        throw "$WorkDir has files in it and was not created by this script. Pass another -WorkDir."
    }

    $javaArgs = @("-Xms$Memory", "-Xmx$Memory", '-XX:+AlwaysPreTouch', '--add-modules=jdk.incubator.vector', '-Dcom.mojang.eula.agree=true',
        '-Dterminal.jline=false', '-Dterminal.ansi=false', '-Dfastpaper.pregen.logIntervalSeconds=5')
    if ($WorkerThreads -gt 0) { $javaArgs += "-DPaper.WorkerThreadCount=$WorkerThreads" }
    if ($Cpus -gt 0) { $javaArgs += "-XX:ActiveProcessorCount=$Cpus" }
    $javaArgs += @($JvmArgs -split '\s+' | Where-Object { $_ })
    $javaArgs += @('-jar', $Jar, '--nogui')
    $arguments = ($javaArgs | ForEach-Object { Format-Argument $_ }) -join ' '

    if ($engine -eq 'chunky') {
        $commands = @("chunky world $World", 'chunky shape square', 'chunky center 0 0', "chunky radius $Radius", 'chunky start')
        $progress = 'Processed: ([\d,]+) chunks'
        $finished = 'Task finished for'
    } else {
        $commands = @("pregen start $World 0 0 $Radius square")
        $progress = '\[Pregen\] .*?: ([\d,]+) of [\d,]+ chunks'
        $finished = '\[Pregen\] .*?: finished\.'
    }

    $workerText = if ($WorkerThreads -gt 0) { "$WorkerThreads" } else { 'automatic' }
    $cpuText = if ($Cpus -gt 0) { "$Cpus" } else { 'all' }
    Write-Host "Jar      $Jar"
    Write-Host "Server   $WorkDir (127.0.0.1:$Port, $Memory heap, workers: $workerText, CPUs: $cpuText)"
    Write-Host "Area     $World, radius $Radius, seed $Seed, with $engine"
    if ($Cpus -gt 0 -and $WorkerThreads -eq 0) {
        Write-Host 'Note     The server may size its thread pools for the whole computer. Pass -WorkerThreads to imitate a small host.' -ForegroundColor Yellow
    }
    if ($DryRun) {
        Write-Host "> $($javaCommand.Source) $arguments" -ForegroundColor Cyan
        $commands | ForEach-Object { Write-Host "  console: $_" -ForegroundColor Cyan }
        exit 0
    }

    $listener = New-Object Net.Sockets.TcpListener ([Net.IPAddress]::Loopback), $Port
    try { $listener.Start() } catch { throw "Port $Port is in use. Pass another -Port." } finally { $listener.Stop() }

    New-Item -ItemType Directory -Path $WorkDir -Force | Out-Null
    Write-TextFile $marker @('Server folder of gametests/tools/pregen-bench.ps1; its contents are replaced by each run.')
    Get-ChildItem -LiteralPath $WorkDir -Force | Where-Object { $kept -notcontains $_.Name } | Remove-Item -Recurse -Force
    Write-TextFile (Join-Path $WorkDir 'eula.txt') @('eula=true')
    Write-TextFile (Join-Path $WorkDir 'server.properties') @('online-mode=false', 'server-ip=127.0.0.1', "server-port=$Port",
        "level-seed=$Seed", 'level-name=world', 'view-distance=4', 'simulation-distance=4', 'max-players=1')
    if ($engine -eq 'chunky') {
        New-Item -ItemType Directory -Path (Join-Path $WorkDir 'plugins\Chunky') -Force | Out-Null
        Copy-Item -LiteralPath $ChunkyJar -Destination (Join-Path $WorkDir 'plugins\Chunky.jar')
        Write-TextFile (Join-Path $WorkDir 'plugins\Chunky\config.yml') @('version: 2', 'language: en', 'continue-on-restart: false',
            'force-load-existing-chunks: false', 'silent: false', 'update-interval: 1')
    }

    $startInfo = New-Object Diagnostics.ProcessStartInfo
    $startInfo.FileName = $javaCommand.Source
    $startInfo.Arguments = $arguments
    $startInfo.WorkingDirectory = $WorkDir
    $startInfo.UseShellExecute = $false
    $startInfo.RedirectStandardInput = $true
    $startInfo.RedirectStandardOutput = $true

    $logFile = Join-Path $WorkDir 'console.log'
    $log = New-Object IO.StreamWriter $logFile, $false
    $log.AutoFlush = $true
    $pendingRead = $null
    $consoleClosed = $false
    # A new process inherits the affinity of its parent, so the limit holds from the JVM's first instruction.
    $self = [Diagnostics.Process]::GetCurrentProcess()
    $ownAffinity = $self.ProcessorAffinity
    try {
        if ($Cpus -gt 0) { $self.ProcessorAffinity = [IntPtr](([long]1 -shl $Cpus) - 1) }
        $process = [Diagnostics.Process]::Start($startInfo)
    } finally {
        if ($Cpus -gt 0) { $self.ProcessorAffinity = $ownAffinity }
    }

    $exitCode = 1
    $clock = [Diagnostics.Stopwatch]::StartNew()
    $ready = $false
    while (-not $ready) {
        $line = Read-ConsoleLine 250
        if ($line -match 'Done \([\d.,]+s\)') { $ready = $true }
        elseif ($line -match 'worker threads') { Write-Host "Workers  $line" }
        elseif ($consoleClosed -or $process.HasExited) { throw "The server ended while starting. See $logFile" }
        elseif ($clock.Elapsed.TotalSeconds -gt $bootTimeoutSeconds) { throw "The server did not start within $bootTimeoutSeconds s. See $logFile" }
    }
    Write-Host ("Started  after {0:N0} s" -f $clock.Elapsed.TotalSeconds)

    $commands | ForEach-Object { Send-Command $_ }
    $clock.Restart()
    $samples = New-Object Collections.Generic.List[object]
    $lastProgress = 0.0
    $done = $false
    while (-not $done) {
        $line = Read-ConsoleLine 250
        $seconds = $clock.Elapsed.TotalSeconds
        if ($null -ne $line) {
            if ($line -match $finished) {
                $done = $true
            } elseif ($line -match $progress) {
                $count = [long]($Matches[1] -replace ',', '')
                # A repeated count only shows that the server is still saving.
                if ($samples.Count -eq 0 -or $count -gt $samples[$samples.Count - 1].Chunks) {
                    $lastProgress = $seconds
                    $samples.Add([pscustomobject]@{ Seconds = $seconds; Chunks = $count })
                }
            } elseif ($line -match 'Unknown or incomplete command|Incorrect argument') {
                throw "The server refused a command: $line"
            } elseif ($line -match '\[Pregen\] .*paused') {
                Write-Host "Warning  $line" -ForegroundColor Yellow
            }
        } elseif ($consoleClosed -or $process.HasExited) {
            throw "The server ended while generating. See $logFile"
        }
        if (-not $done -and $seconds - $lastProgress -gt $stallSeconds) { throw "No progress for $stallSeconds s. See $logFile" }
        if (-not $done -and $MaxSeconds -gt 0 -and $seconds -ge $MaxSeconds) { break }
    }
    $elapsed = $clock.Elapsed.TotalSeconds

    $steady = @($samples | Where-Object { $_.Seconds -ge $WarmupSeconds })
    if ($steady.Count -lt 2) {
        throw "Too few progress lines after the first $WarmupSeconds s to measure. Use a larger -Radius or a longer -MaxSeconds."
    }
    $first = $steady[0]
    $last = $steady[$steady.Count - 1]
    $rate = ($last.Chunks - $first.Chunks) / ($last.Seconds - $first.Seconds)
    $process.Refresh()
    $cpuSeconds = if ($process.HasExited) { $null } else { [math]::Round($process.TotalProcessorTime.TotalSeconds, 1) }
    $result = [ordered]@{
        engine = $engine; chunksPerSecond = [math]::Round($rate, 1); measuredChunks = $last.Chunks - $first.Chunks
        measuredSeconds = [math]::Round($last.Seconds - $first.Seconds, 1); areaFinished = $done; generationSeconds = [math]::Round($elapsed, 1)
        cpuSeconds = $cpuSeconds; workers = $workerText; cpus = $cpuText; memory = $Memory; jvmArgs = $JvmArgs; jar = $Jar
    }
    Write-TextFile (Join-Path $WorkDir 'result.json') @(($result | ConvertTo-Json))
    Write-Host ("{0}: {1:N1} chunks/s ({2:N0} chunks in {3:N1} s, after {4:N0} s of warmup)" -f $engine, $rate,
        $result.measuredChunks, $result.measuredSeconds, $first.Seconds) -ForegroundColor Green
    if (-not $done) { Write-Host "Stopped after $MaxSeconds s, before the area was finished. -MaxSeconds 0 finishes it." }
    $exitCode = 0
} catch {
    Write-Host "pregen-bench: $($_.Exception.Message)" -ForegroundColor Red
} finally {
    if ($process) {
        # The world is thrown away, so there is nothing to save.
        if (-not $process.HasExited) {
            try { $process.Kill() } catch { Write-Host "Could not end the server (process $($process.Id)): $($_.Exception.Message)" -ForegroundColor Red }
            [void]$process.WaitForExit(15000)
        }
        $process.Dispose()
    }
    if ($log) { $log.Dispose() }
}
exit $exitCode
