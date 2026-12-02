<#
  build.ps1 - pack the M0 probe APK by hand (no Gradle / AGP / androidx).

  Usage:
    powershell -NoProfile -ExecutionPolicy Bypass -File duocut/probe-m0/build.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File duocut/probe-m0/build.ps1 -SdkRoot D:\Android\Sdk -Install

  Requires: build-tools + platforms from an Android SDK (aapt2 / d8 / zipalign /
  apksigner + android.jar) and a JDK 17. This file is deliberately ASCII-only:
  Windows PowerShell 5.1 reads a UTF-8 script without BOM as ANSI and then the
  parser dies on the first non-ASCII byte.
#>
param(
  [string]$SdkRoot = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "E:\Android\Sdk" }),
  [string]$BuildTools = "36.0.0",
  [string]$Platform = "android-36",
  [string]$MinSdk = "30",
  [string]$TargetSdk = "36",
  [string]$Ffmpeg = "",
  [switch]$SkipAsset,
  [switch]$Unsigned,
  [switch]$Install,
  [string]$Device = ""
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $here

$bt = Join-Path $SdkRoot "build-tools\$BuildTools"
$androidJar = Join-Path $SdkRoot "platforms\$Platform\android.jar"
foreach ($p in @((Join-Path $bt "aapt2.exe"), (Join-Path $bt "d8.bat"), (Join-Path $bt "zipalign.exe"), (Join-Path $bt "apksigner.bat"), $androidJar)) {
  if (-not (Test-Path $p)) { throw "missing $p (point -SdkRoot at an installed SDK)" }
}

if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\javac.exe"))) {
  $cand = Join-Path $env:ProgramFiles "Microsoft\jdk-17.0.18.8-hotspot"
  if (Test-Path (Join-Path $cand "bin\javac.exe")) { $env:JAVA_HOME = $cand }
  else { throw "no JDK found: set JAVA_HOME" }
}
$javac = Join-Path $env:JAVA_HOME "bin\javac.exe"
$env:PATH = (Join-Path $env:JAVA_HOME "bin") + ";" + $env:PATH

$out = Join-Path $here "build"
$classes = Join-Path $out "classes"
$dexDir = Join-Path $out "dex"
$assets = Join-Path $here "assets"
$apkName = "duocut-probe-m0.apk"

Write-Host "[1/7] clean build/" -ForegroundColor Cyan
if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force -Path $classes, $dexDir, $assets | Out-Null

Write-Host "[2/7] sample asset assets/sample-1080p30.mp4" -ForegroundColor Cyan
$sample = Join-Path $assets "sample-1080p30.mp4"
if ((-not $SkipAsset) -and -not (Test-Path $sample)) {
  if (-not $Ffmpeg) {
    $cmd = Get-Command ffmpeg -ErrorAction SilentlyContinue
    if ($cmd) { $Ffmpeg = $cmd.Source }
  }
  if ($Ffmpeg -and (Test-Path $Ffmpeg)) {
    & $Ffmpeg -hide_banner -loglevel error -y `
      -f lavfi -i "testsrc2=size=1920x1080:rate=30:duration=10" `
      -f lavfi -i "sine=frequency=440:duration=10" `
      -c:v libx264 -preset veryfast -crf 20 -pix_fmt yuv420p -profile:v high -level 4.2 `
      -c:a aac -b:a 128k -shortest -movflags +faststart $sample
    if ($LASTEXITCODE -ne 0) { throw "ffmpeg failed to build the sample" }
  } else {
    Write-Warning "ffmpeg not found (-Ffmpeg <path>); probe 5 will report a missing asset"
  }
}
if (Test-Path $sample) {
  Write-Host ("      sample = {0:N2} MB" -f ((Get-Item $sample).Length / 1MB))
}

Write-Host "[3/7] aapt2 link" -ForegroundColor Cyan
$baseApk = Join-Path $out "base.apk"
$aaptArgs = @(
  "link",
  "-o", $baseApk,
  "-I", $androidJar,
  "--manifest", (Join-Path $here "AndroidManifest.xml"),
  "-A", $assets,
  "-0", ".mp4",
  "--min-sdk-version", $MinSdk,
  "--target-sdk-version", $TargetSdk,
  "--auto-add-overlay"
)
& (Join-Path $bt "aapt2.exe") @aaptArgs
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[4/7] javac + d8" -ForegroundColor Cyan
$sources = Get-ChildItem -Recurse -File -Filter *.java (Join-Path $here "src") | ForEach-Object { $_.FullName }
if (-not $sources) { throw "no .java under src/" }
& $javac -source 8 -target 8 -encoding UTF-8 -nowarn '-J-Duser.language=en' '-J-Duser.country=US' -bootclasspath $androidJar -d $classes @sources
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

$classFiles = Get-ChildItem -Recurse -File -Filter *.class $classes | ForEach-Object { $_.FullName }
& (Join-Path $bt "d8.bat") --min-api $MinSdk --lib $androidJar --output $dexDir @classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }
$dexFile = Join-Path $dexDir "classes.dex"
if (-not (Test-Path $dexFile)) { throw "d8 produced no classes.dex" }

Write-Host "[5/7] put classes.dex into the apk" -ForegroundColor Cyan
$zip = Join-Path $out "with-dex.apk"
Copy-Item $baseApk $zip -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$archive = [System.IO.Compression.ZipFile]::Open($zip, [System.IO.Compression.ZipArchiveMode]::Update)
try {
  $null = [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $dexFile, "classes.dex", [System.IO.Compression.CompressionLevel]::NoCompression)
} finally { $archive.Dispose() }

$aligned = Join-Path $out "aligned.apk"
& (Join-Path $bt "zipalign.exe") -f -p 4 $zip $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$final = Join-Path $out $apkName
if ($Unsigned) {
  Copy-Item $aligned $final -Force
} else {
  Write-Host "[6/7] apksigner (debug keystore)" -ForegroundColor Cyan
  $ks = Join-Path $env:USERPROFILE ".android\debug.keystore"
  if (-not (Test-Path $ks)) { throw "no debug keystore at $ks" }
  & (Join-Path $bt "apksigner.bat") sign `
    --ks $ks --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android `
    --min-sdk-version $MinSdk `
    --out $final $aligned
  if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }
  & (Join-Path $bt "apksigner.bat") verify --min-sdk-version $MinSdk $final
  if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }
}

Write-Host "[7/7] self check" -ForegroundColor Cyan
& (Join-Path $bt "aapt2.exe") dump badging $final | Select-String -Pattern "^package:|^sdkVersion|^targetSdkVersion|^application-label|^launchable-activity"
$info = Get-Item $final
$hash = (Get-FileHash $final -Algorithm SHA256).Hash.Substring(0, 16).ToLower()
Write-Host ""
Write-Host ("APK: {0}" -f $final) -ForegroundColor Green
Write-Host ("size {0:N2} MB  sha256[:16] {1}" -f ($info.Length / 1MB), $hash)
if ($Install) {
  $adb = Join-Path $SdkRoot "platform-tools\adb.exe"
  if (-not (Test-Path $adb)) { throw "no adb at $adb" }
  $devArg = @()
  if ($Device) { $devArg = @("-s", $Device) }
  & $adb @devArg install -r -t $final
  if ($LASTEXITCODE -ne 0) { throw "adb install failed" }
  & $adb @devArg shell am start -n "com.xishensoft.duocut.probe/.MainActivity"
  Write-Host "installed and started. logcat: adb logcat -s DuoProbeM0" -ForegroundColor Green
}
