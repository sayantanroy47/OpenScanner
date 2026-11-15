<#
  SPDX-License-Identifier: AGPL-3.0-or-later

  Starts the development AVD with the flags that keep it light, waits until it can take an install, and optionally
  installs the x86_64 debug APK.

  Usage:
    tools\emulator\start-dev.ps1                  # start (quick boot from the snapshot) and wait
    tools\emulator\start-dev.ps1 -Install         # also install app\build\outputs\apk\foss\debug\*x86_64*.apk
    tools\emulator\start-dev.ps1 -NoAnimations    # also turn the system animation scales off (faster, but hides motion)
    tools\emulator\start-dev.ps1 -SoftwareGpu     # draw in software: slower, for when the host GPU window stops drawing frames

  Build the APK it installs with:
    .\gradlew.bat :app:assembleFossDebug -Popenscanner.devAbi=x86_64
#>
param(
    [string]$Name = "OpenScanner_Dev",
    [switch]$Install,
    [switch]$NoAnimations,
    [switch]$Audio,
    [switch]$SoftwareGpu
)

# Not "Stop": adb prints routine notices ("* daemon not running; starting now") to stderr, which Windows PowerShell
# would turn into a terminating error. The script throws itself where a step really fails.
$ErrorActionPreference = "Continue"
$sdk = $env:ANDROID_HOME
if (-not $sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (-not $sdk) { throw "Set ANDROID_HOME to the Android SDK." }
$emulator = Join-Path $sdk "emulator\emulator.exe"
$adb = Join-Path $sdk "platform-tools\adb.exe"

$freeGb = (Get-CimInstance Win32_OperatingSystem).FreePhysicalMemory / 1MB
if ($freeGb -lt 3.5) {
    Write-Warning ("Only {0:N1} GB of RAM is free. A 2 GB emulator needs about 3 GB; stop idle Gradle daemons first:" -f $freeGb)
    Write-Warning "  .\gradlew.bat --stop     (in each project you are not building right now)"
}

$running = & $adb devices | Select-String "^emulator-\d+\s+device"
if (-not $running) {
    # The host GPU is the fast path. On a long run its window has stopped drawing (black app window, input timeouts in the app and
    # in the system alike); software drawing does not do that.
    $gpu = if ($SoftwareGpu) { "swiftshader_indirect" } else { "host" }
    $flags = @("-avd", $Name, "-gpu", $gpu, "-no-boot-anim", "-no-metrics")
    if (-not $Audio) { $flags += "-no-audio" }
    Start-Process -FilePath $emulator -ArgumentList $flags -WindowStyle Normal
}

Write-Host "Waiting for boot ..."
& $adb wait-for-device
do {
    Start-Sleep -Seconds 2
    $booted = (& $adb shell getprop sys.boot_completed 2>$null) -as [string]
} until ($booted.Trim() -eq "1")

# Right after a cold boot the guest is still compiling its own apps; an install then breaks the package service's pipe.
do {
    $load = [double](((& $adb shell cat /proc/loadavg) -split ' ')[0])
    if ($load -ge 4) { Write-Host "Guest load $load, waiting ..."; Start-Sleep -Seconds 5 }
} while ($load -ge 4)

if ($NoAnimations) {
    foreach ($key in "window_animation_scale", "transition_animation_scale", "animator_duration_scale") {
        & $adb shell settings put global $key 0
    }
}

if ($Install) {
    $repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
    $apk = Get-ChildItem (Join-Path $repo "app\build\outputs\apk\foss\debug") -Filter "*x86_64*.apk" |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $apk) { throw "No x86_64 debug APK. Build it with: .\gradlew.bat :app:assembleFossDebug -Popenscanner.devAbi=x86_64" }
    & $adb install -r -t $apk.FullName
    # Without this the 2 GB guest JIT-compiles the app on first start and Android kills it with "start timeout".
    & $adb shell cmd package compile -m verify -f app.openscanner.debug
}

Write-Host "Emulator ready. Before a big Gradle build on a 16 GB machine: adb emu kill (the snapshot keeps the next start quick)."
