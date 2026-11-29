# Emulator lanes

## The everyday loop (16 GB machine)

```powershell
# Once: a 2 GB AVD on the plain AOSP image (no Google Play services, which ate ~700 MB and the CPU), host GPU, 720p.
tools\emulator\dev-avd.ps1

# Each change: one x86_64 APK instead of four, native libraries stored uncompressed in debug.
.\gradlew.bat :app:assembleFossDebug -Popenscanner.devAbi=x86_64
tools\emulator\start-dev.ps1 -Install
```

Memory: Gradle 3 GB + Kotlin daemon 2 GB + at most two 2 GB test JVMs (`gradle.properties`), the emulator ~3 GB.
That fits beside the emulator for an app build; for `verifyAll` or a clean build, `adb emu kill` first. Gradle daemons of
other projects stay resident for three hours after their last build: `.\gradlew.bat --stop` in a project you have finished with.

## The Lite lane (M1 1.24-02)

The Lite tier (FR-UX-016) is for 2-3 GB phones. `LiteTierDeviceTest` (in `app/src/androidTest`) takes a batch of generated
letter pages through the app's own import, render and text reading, then saves them as one PDF, while it samples the
process's memory every 200 ms (`Debug.getMemoryInfo`) and reads `dumpsys meminfo` at the end. It asserts that the app took the
device for a Lite phone only when the device is one (it prints the tier it found), that every page has text, that the peak stays
under the ceiling recorded in the test, and that the batch gives its memory back.

Run it on a small emulator:

```powershell
# One-time: a 2 GB AVD from the API 36 x86_64 image already installed for the other lanes.
tools\emulator\lite-avd.ps1 -Name OpenScanner_Lite2G -RamMb 2048
emulator -avd OpenScanner_Lite2G -no-snapshot -no-boot-anim -gpu swiftshader_indirect -no-audio

# 100 pages (the default); pass pages=20 for a quick look.
.\gradlew.bat :app:connectedFossDebugAndroidTest `
  "-Pandroid.testInstrumentationRunnerArguments.class=app.openscanner.app.LiteTierDeviceTest" `
  "-Pandroid.testInstrumentationRunnerArguments.pages=100"

# The figures: tier, memory before and after, the peak by area, seconds, the PDF
adb logcat -d -s System.out | Select-String "LITE"
```

A CI job for this lane is not written: the workflow file is deferred until the owner schedules CI
(`docs/implementation/M1-scanning.md` at tag v1.0.2, task 1.1-12). It would start this AVD with the same arguments.
