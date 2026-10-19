<#
  SPDX-License-Identifier: AGPL-3.0-or-later

  Makes a small-memory AVD for the Lite lane (M1 1.24-02): the API 36 x86_64 Google APIs image, with RAM set to -RamMb.
  Usage: tools\emulator\lite-avd.ps1 -Name OpenScanner_Lite2G -RamMb 2048
#>
param(
    [string]$Name = "OpenScanner_Lite2G",
    [int]$RamMb = 2048,
    [string]$Image = "system-images;android-36;google_apis_playstore;x86_64"
)

$ErrorActionPreference = "Stop"
$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (-not $sdk) { throw "Set ANDROID_HOME to the Android SDK." }
$avdmanager = Join-Path $sdk "cmdline-tools\latest\bin\avdmanager.bat"

& $avdmanager create avd --force --name $Name --package $Image --device "medium_phone"

# avdmanager does not take a RAM size; the AVD's own config does.
$config = Join-Path $env:USERPROFILE ".android\avd\$Name.avd\config.ini"
if ($env:ANDROID_AVD_HOME) { $config = Join-Path $env:ANDROID_AVD_HOME "$Name.avd\config.ini" }
$text = Get-Content $config
$text = $text | Where-Object { $_ -notmatch '^(hw\.ramSize|vm\.heapSize)=' }
$text + "hw.ramSize=$RamMb" + "vm.heapSize=192" | Set-Content $config
Write-Host "AVD $Name made with $RamMb MB of RAM."
