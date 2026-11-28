param(
    [string]$Serial = 'emulator-5580',
    [string]$AndroidSdk = 'C:\Users\Administrator\AppData\Local\Android\Sdk',
    [string]$Apk = '',
    [string]$OutputDirectory = '',
    [switch]$SkipInstall
)
$ErrorActionPreference = 'Stop'
if ($Serial -notmatch '^emulator-[0-9]+$') { throw 'This test is restricted to an emulator serial; physical devices are rejected.' }
$projectRoot = Split-Path -Parent $PSScriptRoot
if (-not $Apk) { $Apk = Join-Path $projectRoot 'dist\手机共享-1.0.2.apk' }
if (-not $OutputDirectory) { $OutputDirectory = Join-Path $PSScriptRoot ('runs\native-' + [DateTime]::UtcNow.ToString('yyyyMMdd-HHmmss-fff')) }
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$testAdb = Join-Path $AndroidSdk 'platform-tools\adb.exe'
function Invoke-TestAdb([string[]]$TestArguments) {
    $result = & $testAdb '-s' $Serial @TestArguments
    if ($LASTEXITCODE -ne 0) { throw ('adb test step failed: ' + ($TestArguments -join ' ')) }
    return $result
}
function Assert-Test([bool]$Condition, [string]$Message) { if (-not $Condition) { throw $Message } }
if (-not $SkipInstall) { Invoke-TestAdb @('install', '-r', $Apk) }
Invoke-TestAdb @('shell', 'pm', 'grant', 'com.localshare.phone', 'android.permission.READ_EXTERNAL_STORAGE') | Out-Null
Invoke-TestAdb @('shell', 'pm', 'grant', 'com.localshare.phone', 'android.permission.WRITE_EXTERNAL_STORAGE') | Out-Null
Invoke-TestAdb @('root') | Out-Null
Invoke-TestAdb @('wait-for-device') | Out-Null
$started = Invoke-TestAdb @('shell', 'am', 'start', '-W', '-n', 'com.localshare.phone/.MainActivity')
Assert-Test (($started -join "`n") -match 'Status: ok') 'Native activity did not start.'
$service = Invoke-TestAdb @('shell', 'dumpsys', 'activity', 'services', 'com.localshare.phone')
[IO.File]::WriteAllLines((Join-Path $OutputDirectory 'service.txt'), [string[]]$service, [Text.UTF8Encoding]::new($false))
Assert-Test (($service -join "`n") -match 'isForeground=true') 'Sharing did not start as a foreground service.'
Invoke-TestAdb @('forward', 'tcp:18081', 'tcp:8080') | Out-Null
$testHeaders = @{ Host = '127.0.0.1:8080' }
$testBaseUrl = 'http://127.0.0.1:18081'
$public = Invoke-RestMethod -Uri ($testBaseUrl + '/api/public') -Headers $testHeaders
Assert-Test ($public.maxDownloadBytes -eq 5368709120) 'Native server default cap differs from 5 GiB.'
$testPackageInfo = (Invoke-TestAdb @('shell', 'dumpsys', 'package', 'com.localshare.phone')) -join "`n"
$testVersionName = [regex]::Match($testPackageInfo, 'versionName=([^\s]+)').Groups[1].Value
Assert-Test ($testVersionName.Length -gt 0) 'Installed package did not report its version.'
$testTileAssetCheck = 'not applicable'
if ($testVersionName -eq '1.0.2') {
    $testInstalledPage = Invoke-WebRequest -Uri ($testBaseUrl + '/') -Headers $testHeaders
    Assert-Test ($testInstalledPage.Content.Contains('id="view-grid"') -and $testInstalledPage.Content.Contains('id="tile-size"')) 'Installed 1.0.2 APK did not serve its tile controls.'
    $testTileAssetCheck = 'passed'
}
[xml]$preferences = (Invoke-TestAdb @('shell', 'cat', '/data/user/0/com.localshare.phone/shared_prefs/localshare.xml')) -join "`n"
$testAdminPassword = [string]($preferences.map.string | Where-Object { $_.name -eq 'adminPassword' }).'#text'
Assert-Test ($testAdminPassword.Length -ge 8) 'Native administrator password was not initialized.'
$testSession = [Microsoft.PowerShell.Commands.WebRequestSession]::new()
Invoke-RestMethod -Uri ($testBaseUrl + '/api/admin/login') -Method Post -Headers $testHeaders -ContentType 'application/json' -Body (@{ password=$testAdminPassword } | ConvertTo-Json -Compress) -WebSession $testSession | Out-Null
$testAdminPassword = $null
Invoke-TestAdb @('shell', 'mkdir', '-p', '/sdcard/LocalShareVerification/nested') | Out-Null
$seed = Join-Path $OutputDirectory 'needle-native.txt'
[IO.File]::WriteAllText($seed, 'native recursive search content', [Text.UTF8Encoding]::new($false))
Invoke-TestAdb @('push', $seed, '/sdcard/LocalShareVerification/nested/needle-native.txt') | Out-Null
$settings = Invoke-RestMethod -Uri ($testBaseUrl + '/api/admin/settings') -Headers $testHeaders -WebSession $testSession
$share = $settings.shares | Where-Object { $_.path -eq '/storage/emulated/0/LocalShareVerification' } | Select-Object -First 1
if (-not $share) {
    $share = Invoke-RestMethod -Uri ($testBaseUrl + '/api/admin/share') -Method Post -Headers $testHeaders -ContentType 'application/json' -Body (@{ path='/sdcard/LocalShareVerification'; password='' } | ConvertTo-Json -Compress) -WebSession $testSession
}
$testShareId = $share.id
$found = Invoke-RestMethod -Uri ($testBaseUrl + '/api/list?share=' + $testShareId + '&path=&search=needle-native') -Headers $testHeaders
Assert-Test ([bool]($found.items | Where-Object { $_.path -eq 'nested/needle-native.txt' })) 'Native recursive search did not find the seeded child file.'
$upload = Join-Path $OutputDirectory 'upload-native.bin'
[IO.File]::WriteAllBytes($upload, [byte[]](0..255))
$uploadUrl = $testBaseUrl + '/api/upload?share=' + $testShareId + '&path=&name=upload-native.bin&overwrite=1'
Invoke-RestMethod -Uri $uploadUrl -Method Post -Headers $testHeaders -ContentType 'application/octet-stream' -InFile $upload -WebSession $testSession | Out-Null
$rangeHeaders = @{ Host='127.0.0.1:8080'; Range='bytes=10-19' }
$rangePath = Join-Path $OutputDirectory 'range-native.bin'
$range = Invoke-WebRequest -Uri ($testBaseUrl + '/api/file?share=' + $testShareId + '&path=upload-native.bin') -Headers $rangeHeaders -OutFile $rangePath -PassThru
Assert-Test ($range.StatusCode -eq 206) 'Native media range did not return 206.'
Assert-Test (([IO.File]::ReadAllBytes($rangePath) -join ',') -eq ((10..19) -join ',')) 'Native media range returned incorrect bytes.'
Assert-Test (($range.Headers['Content-Security-Policy'] -join ',') -match 'sandbox') 'Latest native binary did not return the inline-file sandbox policy.'
$organizePreview = Invoke-RestMethod -Uri ($testBaseUrl + '/api/organize') -Method Post -Headers $testHeaders -ContentType 'application/json' -Body (@{ shareId=$testShareId; path=''; preview=$true } | ConvertTo-Json -Compress) -WebSession $testSession
Assert-Test ($organizePreview.preview -eq $true) 'Latest native classify preview API failed.'
Assert-Test ($organizePreview.count -gt 0) 'Native classification preview did not include current files.'
$fixtureDirectory = Join-Path $PSScriptRoot 'fixtures'
foreach ($fixture in @('thumbnail-test.png', 'orientation-6.jpg', 'playback-test.mp4')) {
    Assert-Test (Test-Path -LiteralPath (Join-Path $fixtureDirectory $fixture)) ('Missing generated test fixture: ' + $fixture)
}
Invoke-TestAdb @('shell', 'mkdir', '-p', '/sdcard/LocalShareVerification/media/deep', '/sdcard/LocalShareVerification/programs/deep') | Out-Null
Invoke-TestAdb @('push', (Join-Path $fixtureDirectory 'thumbnail-test.png'), '/sdcard/LocalShareVerification/thumbnail-test.png') | Out-Null
Invoke-TestAdb @('push', (Join-Path $fixtureDirectory 'orientation-6.jpg'), '/sdcard/LocalShareVerification/media/deep/orientation-6.jpg') | Out-Null
Invoke-TestAdb @('push', (Join-Path $fixtureDirectory 'playback-test.mp4'), '/sdcard/LocalShareVerification/playback-test.mp4') | Out-Null
Invoke-TestAdb @('push', (Join-Path $fixtureDirectory 'playback-test.mp4'), '/sdcard/LocalShareVerification/media/deep/second-video.mp4') | Out-Null
$exeFixture = Join-Path $OutputDirectory 'category-fixture.exe'
[IO.File]::WriteAllText($exeFixture, 'Category test fixture; not an executable.', [Text.UTF8Encoding]::new($false))
Invoke-TestAdb @('push', $exeFixture, '/sdcard/LocalShareVerification/programs/deep/installer.EXE') | Out-Null
Invoke-TestAdb @('push', $exeFixture, '/sdcard/LocalShareVerification/programs/deep/setup.exe') | Out-Null
$exeList = Invoke-RestMethod -Uri ($testBaseUrl + '/api/list?share=' + $testShareId + '&path=&type=exe&sort=name&order=asc') -Headers $testHeaders
Assert-Test ($exeList.items.Count -eq 2) 'Native recursive EXE category did not include the two deep fixture files.'
Assert-Test (-not [bool]($exeList.items | Where-Object isDirectory -eq $true)) 'Native category mixed folders into file results.'
Assert-Test ([bool]($exeList.items | Where-Object path -eq 'programs/deep/installer.EXE')) 'Native EXE category failed uppercase extension.'
$intersection = Invoke-RestMethod -Uri ($testBaseUrl + '/api/list?share=' + $testShareId + '&path=&type=exe&search=setup') -Headers $testHeaders
Assert-Test ($intersection.items.Count -eq 1 -and $intersection.items[0].path -eq 'programs/deep/setup.exe') 'Native type and search did not intersect.'
Add-Type -AssemblyName System.Drawing
$thumbnailResults = @()
foreach ($media in @(
    @{ path='thumbnail-test.png'; portrait=$false; kind='image' },
    @{ path='media/deep/orientation-6.jpg'; portrait=$true; kind='image-exif' },
    @{ path='playback-test.mp4'; portrait=$true; kind='video' },
    @{ path='media/deep/second-video.mp4'; portrait=$true; kind='video' }
)) {
    $thumbnailPath = Join-Path $OutputDirectory ('thumbnail-' + $thumbnailResults.Count + '.jpg')
    $response = Invoke-WebRequest -Uri ($testBaseUrl + '/api/thumbnail?share=' + $testShareId + '&path=' + [Uri]::EscapeDataString($media.path) + '&size=160') -Headers $testHeaders -OutFile $thumbnailPath -PassThru
    Assert-Test ($response.StatusCode -eq 200) ('Native thumbnail HTTP failed for ' + $media.path)
    Assert-Test (($response.Headers['Content-Type'] -join ',') -match 'image/jpeg') 'Native thumbnail did not return JPEG.'
    $thumbnailImage = [Drawing.Image]::FromFile($thumbnailPath)
    try {
        $thumbnailWidth = $thumbnailImage.Width; $thumbnailHeight = $thumbnailImage.Height
        Assert-Test ([Math]::Max($thumbnailWidth, $thumbnailHeight) -le 160 -and [Math]::Min($thumbnailWidth, $thumbnailHeight) -gt 0) 'Native thumbnail exceeded the bounded dimensions.'
        if ($media.portrait) { Assert-Test ($thumbnailHeight -gt $thumbnailWidth) ('Native thumbnail lost upright portrait orientation for ' + $media.path) }
        $thumbnailResults += @{ path=$media.path; kind=$media.kind; width=$thumbnailWidth; height=$thumbnailHeight; jpegBytes=(Get-Item -LiteralPath $thumbnailPath).Length; status='passed' }
    } finally { $thumbnailImage.Dispose() }
}
$largeThumbnailPath = Join-Path $OutputDirectory 'thumbnail-large.jpg'
Invoke-WebRequest -Uri ($testBaseUrl + '/api/thumbnail?share=' + $testShareId + '&path=thumbnail-test.png&size=320') -Headers $testHeaders -OutFile $largeThumbnailPath | Out-Null
$largeThumbnail = [Drawing.Image]::FromFile($largeThumbnailPath)
try {
    Assert-Test ([Math]::Max($largeThumbnail.Width, $largeThumbnail.Height) -eq 320) 'Native endpoint did not provide the larger tile thumbnail.'
    $thumbnailResults += @{ path='thumbnail-test.png'; kind='image-large'; width=$largeThumbnail.Width; height=$largeThumbnail.Height; jpegBytes=(Get-Item -LiteralPath $largeThumbnailPath).Length; status='passed'; requestedSize=320 }
} finally { $largeThumbnail.Dispose() }
$testUiReady = $false
for ($testUiAttempt = 0; $testUiAttempt -lt 5; $testUiAttempt++) {
    Invoke-TestAdb @('shell', 'uiautomator', 'dump', '/sdcard/LocalShareVerification/native-ui.xml') | Out-Null
    $testUiXml = (Invoke-TestAdb @('shell', 'cat', '/sdcard/LocalShareVerification/native-ui.xml')) -join "`n"
    if ($testUiXml.Contains('共享服务已开启')) { $testUiReady = $true; break }
}
Assert-Test $testUiReady 'Native screen did not update to the running service state.'
[IO.File]::WriteAllText((Join-Path $OutputDirectory 'native-ui.xml'), $testUiXml, [Text.UTF8Encoding]::new($false))
Invoke-TestAdb @('shell', 'screencap', '-p', '/sdcard/LocalShareVerification/native-home.png') | Out-Null
Invoke-TestAdb @('pull', '/sdcard/LocalShareVerification/native-home.png', (Join-Path $OutputDirectory 'native-home.png')) | Out-Null
$runtimeLog = Invoke-TestAdb @('logcat', '-d', '-s', 'AndroidRuntime:E')
[IO.File]::WriteAllLines((Join-Path $OutputDirectory 'runtime.log'), [string[]]$runtimeLog, [Text.UTF8Encoding]::new($false))
Assert-Test (-not (($runtimeLog -join "`n") -match 'FATAL EXCEPTION')) 'Android runtime reported a fatal exception.'
$report = @{ executedAtAsiaShanghai=[DateTimeOffset]::Now.ToOffset([TimeSpan]::FromHours(8)).ToString('yyyy-MM-dd HH:mm:ss zzz'); apkHash=(Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash; appVersion=$testVersionName; packagedTileControls=$testTileAssetCheck; platform='Android API 26 emulator'; serial=$Serial; activityStart='passed'; foregroundService='passed'; storagePermissions='granted'; defaultCap='5 GiB'; recursiveSearch='passed'; realStorageUpload='passed'; byteRange='passed'; inlineSandbox='passed'; classifyPreview='passed'; recursiveExeCategory='passed'; typeSearchIntersection='passed'; realNativeThumbnails=$thumbnailResults; fatalException=$false; shareId=$testShareId }
[IO.File]::WriteAllText((Join-Path $OutputDirectory 'native-results.json'), ($report | ConvertTo-Json -Depth 6), [Text.UTF8Encoding]::new($false))
Write-Output ('NATIVE_SMOKE_PASS: ' + $OutputDirectory)
