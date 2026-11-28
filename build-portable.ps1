param(
    [string]$AndroidSdk = "$env:LOCALAPPDATA\Android\Sdk",
    [string]$Jdk = "$env:USERPROFILE\.cache\codex-runtimes\jdk17-portable\extracted\jdk-17.0.20.1+1"
)
# Direct Android SDK build, independent of Gradle's background daemon.
$ErrorActionPreference = 'Stop'
$workspace = $PSScriptRoot
$env:JAVA_HOME = $Jdk
$env:PATH = (Join-Path $Jdk 'bin') + ';' + $env:PATH
$sdkTools = Join-Path $AndroidSdk 'build-tools\36.0.0'
$androidJar = Join-Path $AndroidSdk 'platforms\android-36\android.jar'
$zxing = Join-Path $workspace 'app\libs\zxing-core-3.5.3.jar'
foreach ($required in @($androidJar, $zxing, (Join-Path $Jdk 'bin\javac.exe'), (Join-Path $sdkTools 'aapt2.exe'))) {
    if (-not (Test-Path -LiteralPath $required)) { throw "缺少构建工具或依赖：$required" }
}
$buildPath = Join-Path $workspace '.build\portable'
$classes = Join-Path $buildPath 'classes'
$generated = Join-Path $buildPath 'generated'
$dex = Join-Path $buildPath 'dex'
$output = Join-Path $workspace 'dist'
foreach ($directory in @($buildPath, $classes, $generated, $dex, $output, (Join-Path $workspace '.tools'))) {
    New-Item -ItemType Directory -Force -Path $directory | Out-Null
}
function Invoke-Checked([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments
    if ($LASTEXITCODE -ne 0) { throw "构建失败：$Executable，退出码 $LASTEXITCODE" }
}
$resources = Join-Path $buildPath 'resources.zip'
$resourceApk = Join-Path $buildPath 'resources.apk'
Invoke-Checked (Join-Path $sdkTools 'aapt2.exe') @('compile', '--dir', (Join-Path $workspace 'app\src\main\res'), '-o', $resources)
Invoke-Checked (Join-Path $sdkTools 'aapt2.exe') @('link', '-o', $resourceApk, '-I', $androidJar, '--manifest', (Join-Path $workspace 'app\src\main\AndroidManifest.xml'), '--java', $generated, '--min-sdk-version', '26', '--target-sdk-version', '35', $resources)
$sources = @(Get-ChildItem -LiteralPath (Join-Path $workspace 'app\src\main\java') -Recurse -Filter '*.java') + @(Get-ChildItem -LiteralPath $generated -Recurse -Filter '*.java')
$sourceList = Join-Path $buildPath 'sources.txt'
[IO.File]::WriteAllLines($sourceList, @($sources | ForEach-Object { '"' + $_.FullName.Replace('\', '/') + '"' }), (New-Object System.Text.UTF8Encoding($false)))
Invoke-Checked (Join-Path $Jdk 'bin\javac.exe') @('-encoding', 'UTF-8', '-source', '8', '-target', '8', '-classpath', ($androidJar + ';' + $zxing), '-d', $classes, ('@' + $sourceList))
$classesJar = Join-Path $buildPath 'classes.jar'
Invoke-Checked (Join-Path $Jdk 'bin\jar.exe') @('cf', $classesJar, '-C', $classes, '.')
Invoke-Checked (Join-Path $sdkTools 'd8.bat') @('--lib', $androidJar, '--min-api', '26', '--output', $dex, $classesJar, $zxing)
$unsigned = Join-Path $buildPath 'unsigned.apk'
Copy-Item -LiteralPath $resourceApk -Destination $unsigned -Force
Invoke-Checked (Join-Path $Jdk 'bin\jar.exe') @('uf', $unsigned, '-C', $dex, 'classes.dex')
# jar uses portable slash paths for all nested assets on Windows.
Invoke-Checked (Join-Path $Jdk 'bin\jar.exe') @('uf', $unsigned, '-C', (Join-Path $workspace 'app\src\main'), 'assets')
$aligned = Join-Path $buildPath 'aligned.apk'
Invoke-Checked (Join-Path $sdkTools 'zipalign.exe') @('-f', '4', $unsigned, $aligned)
$keyPath = Join-Path $workspace '.tools\localshare-test.keystore'
if (-not (Test-Path -LiteralPath $keyPath)) {
    Invoke-Checked (Join-Path $Jdk 'bin\keytool.exe') @('-genkeypair', '-keystore', $keyPath, '-alias', 'localshare', '-storepass', 'android', '-keypass', 'android', '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-dname', 'CN=PhoneShare Local Test,O=LocalShare,C=CN')
}
$apk = Join-Path $output '手机共享-1.0.2.apk'
Invoke-Checked (Join-Path $sdkTools 'apksigner.bat') @('sign', '--ks', $keyPath, '--ks-key-alias', 'localshare', '--ks-pass', 'pass:android', '--key-pass', 'pass:android', '--out', $apk, $aligned)
Invoke-Checked (Join-Path $sdkTools 'apksigner.bat') @('verify', '--verbose', $apk)
Invoke-Checked (Join-Path $sdkTools 'zipalign.exe') @('-c', '4', $apk)
Get-FileHash -LiteralPath $apk -Algorithm SHA256
