$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$buildRoot = Join-Path $root 'build'
$outputRoot = Join-Path $buildRoot 'output'
$matrixPath = Join-Path $buildRoot 'compatibility.json'
$testRoot = Join-Path $buildRoot 'compatibility-tests'
$modules = @('BreadSteal', 'BreadRanked', 'BreadMoney', 'BreadLands', 'BreadDuel', 'BreadAnarchy', 'BreadOrigins', 'BreadBridge', 'ValeEssentials', 'ValeRefunds', 'KissMarryKill')
$expectedVersions = @('26.3', '26.2', '1.21.11')

if (-not (Test-Path -LiteralPath $matrixPath)) { throw 'Run build.ps1 first so the Paper compatibility matrix exists.' }
foreach ($module in $modules) { if (-not (Test-Path -LiteralPath (Join-Path $outputRoot "$module.jar"))) { throw "Missing $module.jar; run build.ps1 first." } }
$matrix = @(Get-Content -Raw -LiteralPath $matrixPath | ConvertFrom-Json)
if ($matrix.Count -eq 1 -and $matrix[0] -is [Array]) { $matrix = $matrix[0] }
$actualVersions = @($matrix | ForEach-Object { [string] $_.version })
if (($actualVersions -join ',') -ne ($expectedVersions -join ',')) {
    throw "Compatibility matrix does not match the configured targets. Expected $($expectedVersions -join ', '), found $($actualVersions -join ', ')."
}
New-Item -ItemType Directory -Force -Path $testRoot | Out-Null

foreach ($entry in $matrix) {
    $safeVersion = $entry.version -replace '[^0-9A-Za-z._-]', '_'
    $serverRoot = Join-Path $testRoot $safeVersion
    $pluginRoot = Join-Path $serverRoot 'plugins'
    New-Item -ItemType Directory -Force -Path $pluginRoot | Out-Null
    $paperPath = Join-Path $serverRoot 'paper.jar'
    $paperMarker = Join-Path $serverRoot 'paper.marker'
    $expectedMarker = "$($entry.version)|$($entry.build)|$($entry.serverUrl)"
    $needsPaper = -not (Test-Path -LiteralPath $paperPath) -or -not (Test-Path -LiteralPath $paperMarker) -or (Get-Content -Raw -LiteralPath $paperMarker -ErrorAction SilentlyContinue) -ne $expectedMarker
    if ($needsPaper) {
        Write-Host "Downloading Paper $($entry.version) build $($entry.build)..."
        $downloadPath = "$paperPath.download"
        Invoke-WebRequest -Uri $entry.serverUrl -OutFile $downloadPath
        Move-Item -LiteralPath $downloadPath -Destination $paperPath -Force
        Set-Content -LiteralPath $paperMarker -Value $expectedMarker -NoNewline
    }
    Get-ChildItem -LiteralPath $pluginRoot -Filter '*.jar' -File -ErrorAction SilentlyContinue | Remove-Item -Force
    Copy-Item -Path (Join-Path $outputRoot '*.jar') -Destination $pluginRoot -Force
    Set-Content -LiteralPath (Join-Path $serverRoot 'eula.txt') -Value 'eula=true'
    # Use a fresh, low-distance world so the startup check measures plugin loading
    # without relying on a flat-world generator preset.
    Set-Content -LiteralPath (Join-Path $serverRoot 'server.properties') -Value "online-mode=false`nserver-port=0`nview-distance=2`nsimulation-distance=2`nspawn-protection=0`nlevel-name=compatibility-world-normal`nlevel-type=minecraft:normal`ngenerate-structures=false"

    $stdoutPath = Join-Path $serverRoot 'stdout.log'
    $stderrPath = Join-Path $serverRoot 'stderr.log'
    Remove-Item -LiteralPath $stdoutPath, $stderrPath -Force -ErrorAction SilentlyContinue
    $process = Start-Process -FilePath 'java' -ArgumentList @('-jar', 'paper.jar', '--nogui') -WorkingDirectory $serverRoot -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath -WindowStyle Hidden -PassThru

    $ready = $false
    $deadline = [DateTime]::UtcNow.AddSeconds(180)
    while ([DateTime]::UtcNow -lt $deadline) {
        $partialLog = ''
        if (Test-Path -LiteralPath $stdoutPath) { $partialLog += (Get-Content -Raw -LiteralPath $stdoutPath -ErrorAction SilentlyContinue) }
        if (Test-Path -LiteralPath $stderrPath) { $partialLog += (Get-Content -Raw -LiteralPath $stderrPath -ErrorAction SilentlyContinue) }
        if ($partialLog -match 'Done \(') { $ready = $true; break }
        if ($process.HasExited) { break }
        Start-Sleep -Milliseconds 500
    }
    if (-not $ready) {
        if (-not $process.HasExited) { $process.Kill($true) }
        throw "Paper $($entry.version) did not finish startup within 180 seconds."
    }
    # Start-Process intentionally keeps the harness independent of PowerShell
    # runspaces, so its stdin is not exposed. Startup validation is complete;
    # terminate this disposable test server and retain its full logs instead.
    if (-not $process.HasExited) { Stop-Process -Id $process.Id -Force }
    if (-not $process.WaitForExit(10000)) { throw "Paper $($entry.version) did not terminate after startup validation." }
    $logPath = Join-Path $serverRoot 'compatibility.log'
    $stdout = if (Test-Path -LiteralPath $stdoutPath) { Get-Content -Raw -LiteralPath $stdoutPath } else { '' }
    $stderr = if (Test-Path -LiteralPath $stderrPath) { Get-Content -Raw -LiteralPath $stderrPath } else { '' }
    $log = "$stdout`n$stderr"
    Set-Content -LiteralPath $logPath -Value $log -Encoding UTF8
    if ($log -notmatch "Initialized $($modules.Count) plugins") { throw "Paper $($entry.version) did not initialize all $($modules.Count) plugins." }
    if ($log -match '(?i)Error loading plugin|Could not load.*Bread|Exception.*com\.breadsmp') { throw "Plugin error detected on Paper $($entry.version). See $logPath" }
    Write-Host "PASS $($entry.version) / Paper $($entry.build) / resource pack $($entry.resourcePackMajor)"
}

Write-Host "All $($matrix.Count) configured Paper versions passed plugin startup validation."
