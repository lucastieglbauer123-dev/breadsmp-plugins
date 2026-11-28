$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$dependencyRoot = Join-Path $root 'build/dependencies'
$outputRoot = Join-Path $root 'build/output'
$classesRoot = Join-Path $root 'build/classes-BreadBridge-1.21.11'
$paperApi = Join-Path $dependencyRoot 'paper-api-1.21.11.jar'
$adventureApi = Join-Path $dependencyRoot 'adventure-api-4.26.1.jar'
$miniMessage = Join-Path $dependencyRoot 'adventure-text-minimessage-4.26.1.jar'
$plainSerializer = Join-Path $dependencyRoot 'adventure-text-serializer-plain-4.26.1.jar'
$adventureKey = Join-Path $dependencyRoot 'adventure-key-4.26.1.jar'
$examinationApi = Join-Path $dependencyRoot 'examination-api-1.3.0.jar'
$examinationString = Join-Path $dependencyRoot 'examination-string-1.3.0.jar'
$jetbrainsAnnotations = Join-Path $dependencyRoot 'annotations.jar'
$outputJar = Join-Path $outputRoot 'BreadBridge.jar'
$stagedJar = Join-Path $outputRoot "BreadBridge.$PID.staged.jar"

New-Item -ItemType Directory -Force -Path $dependencyRoot, $outputRoot | Out-Null

if (-not (Test-Path -LiteralPath $paperApi)) {
    $url = 'https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/1.21.11-R0.1-SNAPSHOT/paper-api-1.21.11-R0.1-20260511.115010-91.jar'
    Invoke-WebRequest -Uri $url -OutFile $paperApi -TimeoutSec 60
}
if (-not (Test-Path -LiteralPath $plainSerializer)) {
    $url = 'https://repo.papermc.io/repository/maven-public/net/kyori/adventure-text-serializer-plain/4.26.1/adventure-text-serializer-plain-4.26.1.jar'
    Invoke-WebRequest -Uri $url -OutFile $plainSerializer -TimeoutSec 60
}
$adventureArtifacts = @(
    @{ Path = $adventureApi; Url = 'https://repo.papermc.io/repository/maven-public/net/kyori/adventure-api/4.26.1/adventure-api-4.26.1.jar' },
    @{ Path = $miniMessage; Url = 'https://repo.papermc.io/repository/maven-public/net/kyori/adventure-text-minimessage/4.26.1/adventure-text-minimessage-4.26.1.jar' },
    @{ Path = $adventureKey; Url = 'https://repo.papermc.io/repository/maven-public/net/kyori/adventure-key/4.26.1/adventure-key-4.26.1.jar' },
    @{ Path = $examinationApi; Url = 'https://repo.papermc.io/repository/maven-public/net/kyori/examination-api/1.3.0/examination-api-1.3.0.jar' },
    @{ Path = $examinationString; Url = 'https://repo.papermc.io/repository/maven-public/net/kyori/examination-string/1.3.0/examination-string-1.3.0.jar' }
)
foreach ($artifact in $adventureArtifacts) {
    if (-not (Test-Path -LiteralPath $artifact.Path)) {
        Invoke-WebRequest -Uri $artifact.Url -OutFile $artifact.Path -TimeoutSec 60
    }
}

$compileJars = @($paperApi, $adventureApi, $miniMessage, $plainSerializer, $adventureKey, $examinationApi, $examinationString, $jetbrainsAnnotations)
$compileJars += @('guava.jar', 'bungeecord-chat.jar') | ForEach-Object { Join-Path $dependencyRoot $_ }
$compilePath = ($compileJars -join ';')
$commonSources = @(Get-ChildItem -LiteralPath (Join-Path $root 'src/common') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
$bridgeSources = @(Get-ChildItem -LiteralPath (Join-Path $root 'src/BreadBridge') -Recurse -Filter '*.java' | ForEach-Object { $_.FullName })
$sources = @($commonSources) + @($bridgeSources)

if (Test-Path -LiteralPath $classesRoot) {
    $resolvedClasses = (Resolve-Path -LiteralPath $classesRoot).Path
    $resolvedBuild = (Resolve-Path -LiteralPath (Join-Path $root 'build')).Path
    if (-not $resolvedClasses.StartsWith($resolvedBuild, [StringComparison]::OrdinalIgnoreCase)) {
        throw "Refusing to clear unexpected classes path: $resolvedClasses"
    }
    Remove-Item -LiteralPath $resolvedClasses -Recurse -Force
}
New-Item -ItemType Directory -Force -Path $classesRoot | Out-Null

Write-Host "Compiling BreadBridge for Paper 1.21.11 ($($sources.Count) Java files)..."
& javac --release 21 -encoding UTF-8 -parameters -cp $compilePath -d $classesRoot $sources
if ($LASTEXITCODE -ne 0) { throw "javac failed for BreadBridge with exit code $LASTEXITCODE" }

$resources = Join-Path $root 'resources/BreadBridge'
Copy-Item -Path (Join-Path $resources '*') -Destination $classesRoot -Recurse -Force
if (Test-Path -LiteralPath $stagedJar) { Remove-Item -LiteralPath $stagedJar -Force }
& jar --create --file $stagedJar -C $classesRoot .
if ($LASTEXITCODE -ne 0) { throw 'jar failed for BreadBridge' }

Move-Item -LiteralPath $stagedJar -Destination $outputJar -Force
Write-Host "Built $outputJar ($((Get-Item -LiteralPath $outputJar).Length) bytes)."
