<#
  verify.ps1 - checks the M0 probe without touching a device.

  1) Offline unit checks: compiles the real FrameProbe / ProbeFormat against a
     desktop stub of android.view.Choreographer and drives them on the JVM.
  2) APK static checks: badging, signer, contained entries and their hashes.
  3) With -Rebuild: rebuilds from source and compares the dex / asset entries
     to prove the build is reproducible.

  Usage:
    powershell -NoProfile -ExecutionPolicy Bypass -File duocut/probe-m0/verify.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File duocut/probe-m0/verify.ps1 -Rebuild

  ASCII only: Windows PowerShell 5.1 reads a UTF-8 script without BOM as ANSI.
#>
param(
  [string]$SdkRoot = $(if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "E:\Android\Sdk" }),
  [string]$BuildTools = "36.0.0",
  [switch]$Rebuild
)

$ErrorActionPreference = "Stop"
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $here

if (-not $env:JAVA_HOME -or -not (Test-Path (Join-Path $env:JAVA_HOME "bin\javac.exe"))) {
  $cand = Join-Path $env:ProgramFiles "Microsoft\jdk-17.0.18.8-hotspot"
  if (Test-Path (Join-Path $cand "bin\javac.exe")) { $env:JAVA_HOME = $cand }
  else { throw "no JDK found: set JAVA_HOME" }
}
$javac = Join-Path $env:JAVA_HOME "bin\javac.exe"
$java = Join-Path $env:JAVA_HOME "bin\java.exe"
$bt = Join-Path $SdkRoot "build-tools\$BuildTools"
$apk = Join-Path $here "build\duocut-probe-m0.apk"

$failures = 0
function Emit([string]$name, [bool]$ok, [string]$detail) {
  if ($ok) { Write-Host ("CHECK {0} PASS {1}" -f $name, $detail) }
  else { Write-Host ("CHECK {0} FAIL {1}" -f $name, $detail) -ForegroundColor Red; $script:failures++ }
}

# ---------- 1) offline unit checks ----------

Write-Host "[1/3] offline unit checks on the desktop JVM" -ForegroundColor Cyan
$classes = Join-Path $here "verify\build\classes"
if (Test-Path $classes) { Remove-Item -Recurse -Force $classes }
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$verifySources = @(
  (Join-Path $here "verify\stub\android\view\Choreographer.java"),
  (Join-Path $here "src\com\xishensoft\duocut\probe\FrameProbe.java"),
  (Join-Path $here "src\com\xishensoft\duocut\probe\ProbeFormat.java"),
  (Join-Path $here "verify\src\com\xishensoft\duocut\probe\OfflineChecks.java")
)
& $javac --release 8 -encoding UTF-8 -nowarn -d $classes @verifySources
if ($LASTEXITCODE -ne 0) { throw "javac (offline checks) failed" }
& $java -cp $classes com.xishensoft.duocut.probe.OfflineChecks
$unitExit = $LASTEXITCODE
Emit "unit-checks" ($unitExit -eq 0) ("exit=" + $unitExit)

# ---------- 2) APK static checks ----------

function Get-ZipEntrySha([string]$path, [string]$entry) {
  Add-Type -AssemblyName System.IO.Compression.FileSystem -ErrorAction SilentlyContinue
  $zip = [System.IO.Compression.ZipFile]::OpenRead($path)
  try {
    $e = $zip.Entries | Where-Object { $_.FullName -eq $entry } | Select-Object -First 1
    if (-not $e) { return $null }
    $sha = [System.Security.Cryptography.SHA256]::Create()
    try {
      $s = $e.Open()
      try { return ([BitConverter]::ToString($sha.ComputeHash($s)) -replace "-", "").ToLower() }
      finally { $s.Dispose() }
    } finally { $sha.Dispose() }
  } finally { $zip.Dispose() }
}

function Get-ApkFacts([string]$path) {
  $f = Get-Item $path
  $badging = & (Join-Path $bt "aapt2.exe") dump badging $path
  $pkg = ($badging | Select-String -Pattern "^package: name='([^']+)' versionCode='([^']+)' versionName='([^']+)'" ).Matches
  $facts = [ordered]@{
    size = $f.Length
    sha256 = (Get-FileHash $path -Algorithm SHA256).Hash.ToLower()
    dex = Get-ZipEntrySha $path "classes.dex"
    asset = Get-ZipEntrySha $path "assets/sample-1080p30.mp4"
    badging = ($badging | Select-String -Pattern "^package:|^sdkVersion|^targetSdkVersion|^launchable-activity" | ForEach-Object { $_.Line.Trim() })
    permissions = @($badging | Select-String -Pattern "^uses-permission:")
    cert = (& (Join-Path $bt "apksigner.bat") verify --print-certs $path | Select-String -Pattern "SHA-256 digest" | ForEach-Object { $_.Line.Trim() })
  }
  return $facts
}

Write-Host "[2/3] APK static checks" -ForegroundColor Cyan
if (-not (Test-Path $apk)) {
  Emit "apk-exists" $false ("missing " + $apk)
} else {
  $before = Get-ApkFacts $apk
  Emit "apk-exists" $true ("size=" + $before.size)
  Emit "apk-dex" ($null -ne $before.dex) ("sha256[:16]=" + $before.dex.Substring(0, 16))
  Emit "apk-asset" ($null -ne $before.asset) ("sha256[:16]=" + $before.asset.Substring(0, 16))
  Emit "apk-permissions" ($before.permissions.Count -eq 0) ("count=" + $before.permissions.Count)
  Emit "apk-cert" ($before.cert.Count -ge 1) (($before.cert -join " | "))

  if ($Rebuild) {
    Write-Host "[3/3] rebuild from source and compare entries" -ForegroundColor Cyan
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $here "build.ps1") -SdkRoot $SdkRoot -SkipAsset
    if ($LASTEXITCODE -ne 0) { throw "build.ps1 failed" }
    $after = Get-ApkFacts $apk
    Emit "repro-dex" ($before.dex -eq $after.dex) ("before=" + $before.dex.Substring(0, 16) + " after=" + $after.dex.Substring(0, 16))
    Emit "repro-asset" ($before.asset -eq $after.asset) ("before=" + $before.asset.Substring(0, 16) + " after=" + $after.asset.Substring(0, 16))
    Emit "repro-cert" (($before.cert -join "|") -eq ($after.cert -join "|")) "signer unchanged"
  } else {
    Write-Host "[3/3] rebuild skipped (pass -Rebuild)" -ForegroundColor DarkGray
  }
}

Write-Host ""
if ($failures -gt 0) {
  Write-Host ("RESULT FAIL failures=" + $failures) -ForegroundColor Red
  exit 1
}
Write-Host "RESULT PASS" -ForegroundColor Green
