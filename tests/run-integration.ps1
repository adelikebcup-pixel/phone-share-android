param(
    [string]$Jdk = 'C:\Users\Administrator\.cache\codex-runtimes\jdk17-portable\extracted\jdk-17.0.20.1+1',
    [string]$JsonJar = '',
    [switch]$Preview,
    [int]$PreviewPort = 18080,
    [switch]$PrepareMediaFixtures
)
$ErrorActionPreference = 'Stop'
$testRoot = $PSScriptRoot
$projectRoot = Split-Path -Parent $testRoot
$java = Join-Path $Jdk 'bin\java.exe'
$javac = Join-Path $Jdk 'bin\javac.exe'
if (-not (Test-Path -LiteralPath $javac)) { throw "JDK compiler missing: $javac" }
if (-not $JsonJar) {
    $jsonCache = Join-Path $env:USERPROFILE '.gradle\caches\modules-2\files-2.1\org.json\json'
    $JsonJar = (Get-ChildItem -LiteralPath $jsonCache -Recurse -File -Filter 'json-20240303.jar' | Select-Object -First 1).FullName
    if (-not $JsonJar) { $JsonJar = (Get-ChildItem -LiteralPath $jsonCache -Recurse -File -Filter 'json-*.jar' | Select-Object -First 1).FullName }
}
if (-not $JsonJar -or -not (Test-Path -LiteralPath $JsonJar)) { throw 'Pass -JsonJar with an org.json runtime JAR.' }
$runRoot = Join-Path $testRoot ('runs\run-' + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff'))
$classRoot = Join-Path $runRoot 'classes'
New-Item -ItemType Directory -Path $classRoot -Force | Out-Null
$sourceRoot = Join-Path $projectRoot 'app\src\main\java\com\localshare\phone'
$sources = @(
    (Join-Path $sourceRoot 'ShareStore.java'),
    (Join-Path $sourceRoot 'FileRepository.java'),
    (Join-Path $sourceRoot 'HttpServer.java')
)
if (Test-Path -LiteralPath (Join-Path $sourceRoot 'ThumbnailProvider.java')) { $sources += (Join-Path $sourceRoot 'ThumbnailProvider.java') }
$sources += @(Get-ChildItem -LiteralPath (Join-Path $testRoot 'stubs') -Recurse -File -Filter '*.java' | ForEach-Object { $_.FullName })
$sources += @(Get-ChildItem -LiteralPath (Join-Path $testRoot 'src') -Recurse -File -Filter '*.java' | ForEach-Object { $_.FullName })
$sourceList = Join-Path $runRoot 'sources.txt'
[IO.File]::WriteAllLines($sourceList, @($sources | ForEach-Object { '"' + $_.Replace('\', '/') + '"' }), [Text.UTF8Encoding]::new($false))
& $javac '-encoding' 'UTF-8' '--release' '8' '-classpath' $JsonJar '-d' $classRoot ('@' + $sourceList)
if ($LASTEXITCODE -ne 0) { throw "JVM test compilation failed with exit $LASTEXITCODE" }
$main = if ($PrepareMediaFixtures) { 'com.localshare.phone.ImageFixtureGenerator' } elseif ($Preview) { 'com.localshare.phone.PreviewServer' } else { 'com.localshare.phone.IntegrationHarness' }
& $java '-Djava.net.preferIPv4Stack=true' '-ea' '-classpath' ($classRoot + ';' + $JsonJar) $main $projectRoot $runRoot $PreviewPort
$testExit = $LASTEXITCODE
if ($testExit -ne 0) { throw "Integration suite failed with exit $testExit. Results: $runRoot" }
Write-Output ('INTEGRATION_RESULTS: ' + $runRoot)
