<#
  SPDX-License-Identifier: AGPL-3.0-or-later

  Makes the everyday development AVD, sized for a 16 GB machine that builds with Gradle at the same time.

  The image is plain AOSP (`default`), not `google_apis_playstore`: Google Play services alone take ~700 MB of a
  2 GB guest and keep the CPU busy updating itself, which is what made the old AVDs thrash and restart system_server.
  The FOSS flavour needs nothing from Play services.

  Usage (once):
    tools\emulator\dev-avd.ps1                 # installs the image if missing, then makes OpenScanner_Dev
    tools\emulator\dev-avd.ps1 -RamMb 1536     # smaller still
#>
param(
    [string]$Name = "OpenScanner_Dev",
    [int]$RamMb = 2048,
    [int]$Cores = 2,
    [string]$Image = "system-images;android-36;default;x86_64"
)

$ErrorActionPreference = "Stop"

# Windows PowerShell turns anything a native tool writes to stderr (sdkmanager's harmless "SDK XML version 4" warning)
# into a terminating error under "Stop", so native tools run under "Continue" and are judged by their exit code.
function Invoke-Native([string]$Exe, [string[]]$Arguments, [string]$Stdin) {
    $ErrorActionPreference = "Continue"
    if ($Stdin) { $Stdin | & $Exe @Arguments 2>&1 | ForEach-Object { "$_" } } else { & $Exe @Arguments 2>&1 | ForEach-Object { "$_" } }
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed with exit code $LASTEXITCODE" }
}

$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (-not $sdk) { throw "Set ANDROID_HOME to the Android SDK." }
$bin = Join-Path $sdk "cmdline-tools\latest\bin"

$imageDir = Join-Path $sdk ($Image -replace ';', '\')
if (-not (Test-Path $imageDir)) {
    Write-Host "Installing $Image ..."
    Invoke-Native (Join-Path $bin "sdkmanager.bat") @($Image)
}

Invoke-Native (Join-Path $bin "avdmanager.bat") @("create", "avd", "--force", "--name", $Name, "--package", $Image, "--device", "pixel_7") -Stdin "no"

$avdHome = if ($env:ANDROID_AVD_HOME) { $env:ANDROID_AVD_HOME } else { Join-Path $env:USERPROFILE ".android\avd" }
$config = Join-Path $avdHome "$Name.avd\config.ini"

# Every key below replaces whatever avdmanager wrote.
$settings = [ordered]@{
    "hw.ramSize"                 = "$RamMb"
    "vm.heapSize"                = "256"
    "hw.cpu.ncore"               = "$Cores"
    # Host GPU. Software rendering (hw.gpu.enabled=no) was the old AVD's biggest CPU cost.
    "hw.gpu.enabled"             = "yes"
    "hw.gpu.mode"                = "host"
    # A smaller screen than the Pixel 7's 1080x2400 is less to render and to compose every frame.
    "hw.lcd.width"               = "720"
    "hw.lcd.height"              = "1600"
    "hw.lcd.density"             = "320"
    "hw.camera.back"             = "emulated"
    "hw.camera.front"            = "none"
    "hw.keyboard"                = "yes"
    "hw.gps"                     = "no"
    "hw.gsmModem"                = "no"
    "hw.sensors.proximity"       = "no"
    "hw.sensors.magnetic_field"  = "no"
    "hw.sensors.pressure"        = "no"
    "hw.sensors.light"           = "no"
    "hw.sensors.temperature"     = "no"
    "hw.sensors.humidity"        = "no"
    "hw.sensors.heart_rate"      = "no"
    "disk.dataPartition.size"    = "4G"
    "sdcard.size"                = "256M"
    "fastboot.forceFastBoot"     = "yes"
    "fastboot.forceColdBoot"     = "no"
    "PlayStore.enabled"          = "no"
    "showDeviceFrame"            = "no"
}
$text = Get-Content $config | Where-Object {
    $key = ($_ -split '=', 2)[0].Trim()
    -not $settings.Contains($key)
}
$text += $settings.GetEnumerator() | ForEach-Object { "$($_.Key)=$($_.Value)" }
$text | Set-Content -Encoding ascii $config

Write-Host "AVD $Name made: $RamMb MB, $Cores cores, host GPU, AOSP image. Start it with tools\emulator\start-dev.ps1"
