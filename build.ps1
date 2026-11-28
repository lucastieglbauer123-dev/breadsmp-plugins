$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$sourceRoot = Join-Path $root 'src'
$resourceRoot = Join-Path $root 'resources'
$buildRoot = Join-Path $root 'build'
$dependencyRoot = Join-Path $buildRoot 'dependencies'
$outputRoot = Join-Path $buildRoot 'output'
$packRoot = Join-Path $root 'resource-packs'
$packGeneratorClasses = Join-Path $buildRoot 'pack-generator-classes'
$compatibilityPath = Join-Path $buildRoot 'compatibility.json'
$moduleNames = @('BreadSteal', 'BreadRanked', 'BreadMoney', 'BreadLands', 'BreadDuel', 'BreadAnarchy', 'BreadOrigins', 'BreadBridge', 'ValeEssentials', 'ValeRefunds', 'KissMarryKill')
$requestedCompatibilityVersions = @('26.3', '26.2', '1.21.11')

function Get-ResourcePackMajor([string] $version) {
    if ($version -like '26.3*') { return 97 }
    if ($version -like '26.2*') { return 88 }
    if ($version -like '26.1*') { return 84 }
    if ($version -like '1.21.11*') { return 75 }
    if ($version -like '1.21.9*' -or $version -like '1.21.10*') { return 69 }
    if ($version -like '1.21.7*' -or $version -like '1.21.8*') { return 64 }
    if ($version -like '1.21.6*') { return 63 }
    if ($version -like '1.21.5*') { return 55 }
    if ($version -like '1.21.4*') { return 46 }
    if ($version -like '1.21.2*' -or $version -like '1.21.3*') { return 42 }
    return 34
}

function Get-CompatibilityMatrix {
    $api = Invoke-RestMethod -Uri 'https://fill.papermc.io/v3/projects/paper/versions' -TimeoutSec 30
    $stable = @()
    foreach ($version in $requestedCompatibilityVersions) {
        $entry = $api.versions | Where-Object { [string] $_.version.id -eq $version } | Select-Object -First 1
        if ($null -eq $entry) { throw "Requested Paper version was not found in the Paper API: $version" }
        $latestStable = $null
        foreach ($buildNumber in @($entry.builds | Sort-Object { [int] $_ } -Descending)) {
            try {
                $candidate = Invoke-RestMethod -Uri "https://fill.papermc.io/v3/projects/paper/versions/$version/builds/$buildNumber" -TimeoutSec 30
                if ($candidate.channel -eq 'STABLE') {
                    $latestStable = $candidate
                    break
                }
            } catch { }
        }
        if ($null -eq $latestStable) { throw "No stable Paper build was found for requested version $version" }
        $stable += [pscustomobject]@{
            version = $version
            build = [int] $latestStable.id
            java = [int] $entry.version.java.version.minimum
            paperApi = if ($version -like '1.*') { "$version-R0.1-SNAPSHOT" } else { "$version.build.$($latestStable.id)" }
            serverUrl = [string] $latestStable.downloads.'server:default'.url
            resourcePackMajor = Get-ResourcePackMajor $version
        }
    }
    return $stable
}

if (Test-Path -LiteralPath $packRoot) { Remove-Item -LiteralPath $packRoot -Recurse -Force }
New-Item -ItemType Directory -Force -Path $dependencyRoot, $outputRoot, $packRoot | Out-Null
Get-ChildItem -LiteralPath $outputRoot -Filter '*-resource-pack.zip' -ErrorAction SilentlyContinue | Remove-Item -Force
Get-ChildItem -LiteralPath $outputRoot -Filter '*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $moduleNames -notcontains $_.BaseName } |
    Remove-Item -Force

Write-Host ("Refreshing Paper compatibility matrix ({0})..." -f ($requestedCompatibilityVersions -join ', '))
$compatibility = @(Get-CompatibilityMatrix)
$compatibility | ConvertTo-Json -Depth 5 | Set-Content -LiteralPath $compatibilityPath -Encoding UTF8
Write-Host (($compatibility | ForEach-Object { "$($_.version) / Paper build $($_.build)" }) -join ', ')

$paperApi = Join-Path $dependencyRoot 'paper-api.jar'
if (-not (Test-Path -LiteralPath $paperApi)) {
    $paperUrl = 'https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/1.21.1-R0.1-SNAPSHOT/paper-api-1.21.1-R0.1-20250328.161643-128.jar'
    Write-Host "Downloading Paper API..."
    Invoke-WebRequest -Uri $paperUrl -OutFile $paperApi
}
$adventureApi = Join-Path $dependencyRoot 'adventure-api.jar'
$miniMessage = Join-Path $dependencyRoot 'adventure-text-minimessage.jar'
$plainSerializer = Join-Path $dependencyRoot 'adventure-text-serializer-plain.jar'
$jetbrainsAnnotations = Join-Path $dependencyRoot 'annotations.jar'
$adventureKey = Join-Path $dependencyRoot 'adventure-key.jar'
$examinationApi = Join-Path $dependencyRoot 'examination-api.jar'
$examinationString = Join-Path $dependencyRoot 'examination-string.jar'
$guava = Join-Path $dependencyRoot 'guava.jar'
$bungeeChat = Join-Path $dependencyRoot 'bungeecord-chat.jar'
if (-not (Test-Path -LiteralPath $adventureApi)) { Invoke-WebRequest -Uri 'https://repo.papermc.io/repository/maven-public/net/kyori/adventure-api/4.17.0/adventure-api-4.17.0.jar' -OutFile $adventureApi }
if (-not (Test-Path -LiteralPath $miniMessage)) { Invoke-WebRequest -Uri 'https://repo.papermc.io/repository/maven-public/net/kyori/adventure-text-minimessage/4.17.0/adventure-text-minimessage-4.17.0.jar' -OutFile $miniMessage }
if (-not (Test-Path -LiteralPath $plainSerializer)) { Invoke-WebRequest -Uri 'https://repo.papermc.io/repository/maven-public/net/kyori/adventure-text-serializer-plain/4.17.0/adventure-text-serializer-plain-4.17.0.jar' -OutFile $plainSerializer }
if (-not (Test-Path -LiteralPath $jetbrainsAnnotations)) { Invoke-WebRequest -Uri 'https://repo1.maven.org/maven2/org/jetbrains/annotations/24.1.0/annotations-24.1.0.jar' -OutFile $jetbrainsAnnotations }
if (-not (Test-Path -LiteralPath $adventureKey)) { Invoke-WebRequest -Uri 'https://repo.papermc.io/repository/maven-public/net/kyori/adventure-key/4.17.0/adventure-key-4.17.0.jar' -OutFile $adventureKey }
if (-not (Test-Path -LiteralPath $examinationApi)) { Invoke-WebRequest -Uri 'https://repo.papermc.io/repository/maven-public/net/kyori/examination-api/1.3.0/examination-api-1.3.0.jar' -OutFile $examinationApi }
if (-not (Test-Path -LiteralPath $examinationString)) { Invoke-WebRequest -Uri 'https://repo.papermc.io/repository/maven-public/net/kyori/examination-string/1.3.0/examination-string-1.3.0.jar' -OutFile $examinationString }
if (-not (Test-Path -LiteralPath $guava)) { Invoke-WebRequest -Uri 'https://repo1.maven.org/maven2/com/google/guava/guava/32.1.2-jre/guava-32.1.2-jre.jar' -OutFile $guava }
if (-not (Test-Path -LiteralPath $bungeeChat)) { Invoke-WebRequest -Uri 'https://repo.papermc.io/repository/maven-public/net/md-5/bungeecord-chat/1.20-R0.2-deprecated+build.18/bungeecord-chat-1.20-R0.2-deprecated+build.18.jar' -OutFile $bungeeChat }
$compilePath = "$paperApi;$adventureApi;$miniMessage;$plainSerializer;$jetbrainsAnnotations;$adventureKey;$examinationApi;$examinationString;$guava;$bungeeChat"

if (Test-Path -LiteralPath $packGeneratorClasses) { Remove-Item -LiteralPath $packGeneratorClasses -Recurse -Force }
New-Item -ItemType Directory -Force -Path $packGeneratorClasses | Out-Null
Write-Host 'Generating resource-pack assets...'
& javac --release 21 -encoding UTF-8 -d $packGeneratorClasses (Join-Path $root 'tools/PixelPackGenerator.java')
if ($LASTEXITCODE -ne 0) { throw "Resource-pack generator compilation failed" }
& java -cp $packGeneratorClasses PixelPackGenerator $packRoot base 34
if ($LASTEXITCODE -ne 0) { throw "Resource-pack generation failed" }
foreach ($entry in $compatibility) {
    & java -cp $packGeneratorClasses PixelPackGenerator $packRoot $entry.version $entry.resourcePackMajor
    if ($LASTEXITCODE -ne 0) { throw "Resource-pack generation failed for $($entry.version)" }
}

foreach ($module in $moduleNames) {
    $classesRoot = Join-Path $buildRoot "classes-$module"
    if (Test-Path -LiteralPath $classesRoot) { Remove-Item -LiteralPath $classesRoot -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $classesRoot | Out-Null
    $moduleSources = @(Get-ChildItem -LiteralPath (Join-Path $sourceRoot $module) -Recurse -Filter '*.java')
    $commonSources = @(Get-ChildItem -LiteralPath (Join-Path $sourceRoot 'common') -Recurse -Filter '*.java')
    $sourceFiles = @($commonSources.FullName) + @($moduleSources.FullName)
    Write-Host "Compiling $module ($($sourceFiles.Count) source files)..."
    & javac --release 21 -encoding UTF-8 -parameters -cp $compilePath -d $classesRoot $sourceFiles
    if ($LASTEXITCODE -ne 0) { throw "javac failed for $module with exit code $LASTEXITCODE" }
    $moduleOutput = Join-Path $outputRoot "$module.jar"
    if (Test-Path -LiteralPath $moduleOutput) { Remove-Item -LiteralPath $moduleOutput -Force }
    $moduleResources = Join-Path $resourceRoot $module
    if (Test-Path -LiteralPath $moduleResources) {
        Copy-Item -Path (Join-Path $moduleResources '*') -Destination $classesRoot -Recurse -Force
    }
    & jar --create --file $moduleOutput -C $classesRoot .
    if ($LASTEXITCODE -ne 0) { throw "jar failed for $module" }
}

foreach ($module in $moduleNames) {
    $packDirectory = Join-Path $packRoot $module
    if (-not (Test-Path -LiteralPath $packDirectory)) {
        Write-Host "No resource-pack assets for $module; skipping pack archive."
        continue
    }
    $packZip = Join-Path $outputRoot "$module-resource-pack.zip"
    if (Test-Path -LiteralPath $packZip) { Remove-Item -LiteralPath $packZip -Force }
    Compress-Archive -Path (Join-Path $packDirectory '*') -DestinationPath $packZip -CompressionLevel Optimal
    foreach ($entry in $compatibility) {
        $variantPack = Join-Path $packRoot (Join-Path $entry.version $module)
        $variantZip = Join-Path $outputRoot "$module-$($entry.version)-resource-pack.zip"
        if (Test-Path -LiteralPath $variantZip) { Remove-Item -LiteralPath $variantZip -Force }
        Compress-Archive -Path (Join-Path $variantPack '*') -DestinationPath $variantZip -CompressionLevel Optimal
    }
}

Write-Host "Built jars:"
Get-ChildItem -LiteralPath $outputRoot -Filter '*.jar' | Select-Object Name, Length
Write-Host "Built resource packs:"
Get-ChildItem -LiteralPath $outputRoot -Filter '*-resource-pack.zip' | Select-Object Name, Length
