# Test DPC

A device-owner test app for the managed configuration (phase 7.6, FR-INT-004, D13). It stands for the device-management tool an
organisation would use: it writes the restrictions that `app.openscanner` reads through `RestrictionsManager`. It is built in this
repository like `tools/scan-caller`, so no management app is downloaded, and it is never shipped. Its manifest is `android:testOnly`,
so `dpm remove-active-admin` can remove it again.

## Build and install

```
./gradlew :tools:test-dpc:installDebug
```

## Make it the device owner

Device owner can be set only on a device with no accounts and no enrolled user. On the emulator, start a fresh image (the AOSP
development AVD, or any image with no Google account added), then:

```
adb shell dpm set-device-owner app.openscanner.testdpc/.AdminReceiver
```

It prints `Success: Device owner set to package ...`. If it says an account is present, remove the account in the emulator's
Settings first, or wipe the AVD.

## Write a configuration

Each start writes the complete configuration it names: a key that is not passed is cleared. The target is the app's package, which is
`app.openscanner.debug` for a debug build and `app.openscanner` for a release build.

```
# Folder and email only, cloud off, screenshots always blocked
adb shell am start -n app.openscanner.testdpc/.ConfigActivity \
    --esa allowed_destinations folder,email \
    --ez disable_cloud true \
    --ez force_secure_screen true \
    --es target app.openscanner.debug

# Require an app lock, turn on-device AI off, and set a default email address
adb shell am start -n app.openscanner.testdpc/.ConfigActivity \
    --ez force_app_lock true --ez disable_ai true \
    --es default_email_recipient it@example.org \
    --es target app.openscanner.debug

# Allow the network-log export
adb shell am start -n app.openscanner.testdpc/.ConfigActivity \
    --ez allow_audit_export true --es target app.openscanner.debug

# Remove every restriction
adb shell am start -n app.openscanner.testdpc/.ConfigActivity \
    --ez clear true --es target app.openscanner.debug
```

Extras: `allowed_destinations` (comma-separated ids), `disable_cloud`, `disable_ai`, `force_app_lock`, `force_secure_screen`,
`disable_wifi_transfer`, `allow_audit_export` (`true` or `false`), `default_email_recipient` (an address), `target` (required), and
`clear`.

The outcome of each start is one log line:

```
adb logcat -s TestDpc
```

## Check what the app sees

Open the app's Settings. The section **Managed by your organisation** appears when any restriction is set, and it lists what is
enforced in plain words. With `allow_audit_export` set, **Export network log** saves the ledger as CSV. A change made by a later
`am start` reaches the running app at once (the platform sends `ACTION_APPLICATION_RESTRICTIONS_CHANGED`).

## Remove the owner

Clear the restrictions, then remove the owner:

```
adb shell dpm remove-active-admin app.openscanner.testdpc/.AdminReceiver
```

It works only because the app is `testOnly`. A device that was set up with this owner needs a factory reset to take a new owner
after a failure, since `set-device-owner` is refused while another owner or an account is present.

## See automation replies

OpenScanner sends an automation reply only to the package a command names, and a package with no receiver leaves no trace. This
app has one that logs them: pass `--es reply_package app.openscanner.testdpc` with a command, then read
`adb logcat -s OsAutomationEcho`.
