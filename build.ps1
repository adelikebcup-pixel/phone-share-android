param(
    [string]$AndroidSdk = "$env:LOCALAPPDATA\Android\Sdk",
    [string]$Jdk = "$env:USERPROFILE\.cache\codex-runtimes\jdk17-portable\extracted\jdk-17.0.20.1+1",
    [switch]$Offline,
    [switch]$UseGradle
)
$ErrorActionPreference = 'Stop'
if (-not $UseGradle) {
    & (Join-Path $PSScriptRoot 'build-portable.ps1') -AndroidSdk $AndroidSdk -Jdk $Jdk
    return
}
if (-not (Test-Path -LiteralPath (Join-Path $Jdk 'bin\java.exe'))) { throw '请通过 -Jdk 指定 JDK 17 或更高版本的目录。' }
if (-not (Test-Path -LiteralPath (Join-Path $AndroidSdk 'platforms\android-36\android.jar'))) { throw '请安装 Android SDK Platform 36，或通过 -AndroidSdk 指定 SDK 目录。' }
$env:JAVA_HOME = $Jdk
$env:ANDROID_HOME = $AndroidSdk
$env:PATH = (Join-Path $Jdk 'bin') + ';' + $env:PATH
$taskArguments = @('--console=plain', 'assembleDebug')
if ($Offline) { $taskArguments += '--offline' }
Push-Location $PSScriptRoot
try {
    & .\gradlew.bat @taskArguments
    if ($LASTEXITCODE -ne 0) { throw 'Gradle 构建失败，请查看上方错误。' }
    New-Item -ItemType Directory -Force -Path 'dist' | Out-Null
    Copy-Item -LiteralPath 'app\build\outputs\apk\debug\app-debug.apk' -Destination 'dist\手机共享-1.0.2.apk' -Force
    Get-FileHash -LiteralPath 'dist\手机共享-1.0.2.apk' -Algorithm SHA256
} finally { Pop-Location }
