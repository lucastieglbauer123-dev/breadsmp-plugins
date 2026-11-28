$ErrorActionPreference = 'Stop'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$output = Join-Path $root 'build/output'
$matrixPath = Join-Path $root 'build/compatibility.json'
$modules = @('BreadSteal', 'BreadRanked', 'BreadMoney', 'BreadLands', 'BreadDuel', 'BreadAnarchy', 'BreadOrigins', 'BreadBridge', 'ValeEssentials', 'ValeRefunds', 'KissMarryKill')
$packModules = @('BreadSteal', 'BreadRanked', 'BreadMoney', 'BreadLands', 'BreadDuel', 'BreadAnarchy', 'BreadOrigins')
Add-Type -AssemblyName System.IO.Compression.FileSystem

foreach ($module in $modules) {
    $jarPath = Join-Path $output "$module.jar"
    if (-not (Test-Path -LiteralPath $jarPath)) { throw "Missing $jarPath" }

    $jar = [System.IO.Compression.ZipFile]::OpenRead($jarPath)
    try {
        $names = [System.Collections.Generic.HashSet[string]]::new()
        foreach ($entry in $jar.Entries) { [void] $names.Add($entry.FullName) }
        foreach ($required in @('plugin.yml', 'config.yml')) { if (-not $names.Contains($required)) { throw "$module is missing $required" } }
        $pluginEntry = $jar.GetEntry('plugin.yml')
        $reader = [System.IO.StreamReader]::new($pluginEntry.Open())
        try { $pluginText = $reader.ReadToEnd() } finally { $reader.Dispose() }
        $mainMatch = [regex]::Match($pluginText, '(?m)^main:\s*(\S+)\s*$')
        if (-not $mainMatch.Success) { throw "$module has no main class" }
        $mainClass = $mainMatch.Groups[1].Value.Replace('.', '/') + '.class'
        if (-not $names.Contains($mainClass)) { throw "$module is missing main class $mainClass" }
    } finally { $jar.Dispose() }

    if ($packModules -notcontains $module) {
        Write-Host "Verified $module.jar (no resource pack required)"
        continue
    }
    $packNamesToCheck = @("$module-resource-pack.zip")
    if (Test-Path -LiteralPath $matrixPath) {
        $compatibilities = @(Get-Content -Raw -LiteralPath $matrixPath | ConvertFrom-Json)
        if ($compatibilities.Count -eq 1 -and $compatibilities[0] -is [Array]) { $compatibilities = $compatibilities[0] }
        foreach ($compatibility in $compatibilities) { $packNamesToCheck += "$module-$($compatibility.version)-resource-pack.zip" }
    }
    foreach ($packName in $packNamesToCheck) {
        $packPath = Join-Path $output $packName
        if (-not (Test-Path -LiteralPath $packPath)) { throw "Missing $packPath" }
        $pack = [System.IO.Compression.ZipFile]::OpenRead($packPath)
        try {
            $packNames = [System.Collections.Generic.HashSet[string]]::new()
            foreach ($entry in $pack.Entries) { [void] $packNames.Add($entry.FullName) }
            if (-not $packNames.Contains('pack.mcmeta')) { throw "$packName is missing pack.mcmeta" }
            if (-not ($packNames | Where-Object { $_ -match '\.png$' })) { throw "$packName has no PNG texture" }
            if (-not ($packNames | Where-Object { $_ -match '^assets/minecraft/models/item/.+\.json$' })) { throw "$packName has no item model override" }
        } finally { $pack.Dispose() }
    }
    Write-Host "Verified $module.jar and $($packNamesToCheck.Count) resource packs"
}

Write-Host 'All plugin artifacts verified.'
