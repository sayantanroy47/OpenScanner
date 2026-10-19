// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

/**
 * Whether "Send to a computer" may run in this build and on this device (FR-SND-016, M7 D12 and D13).
 *
 * The app binds it to the managed-configuration key `disable_wifi_transfer` and to the offline flavour, which has no INTERNET
 * permission and so could not open the server's socket. When it says no, the Tools hub does not list the tool, and a route
 * reached anyway shows that the organisation or the build turned it off instead of a server that cannot start.
 */
fun interface TransferPolicy {
    fun allowed(): Boolean
}

/**
 * Whether the server also listens on the phone's loopback, for `adb forward` from the computer an emulator runs on.
 *
 * True in a debug build only; the app binds it to `BuildConfig.DEBUG`. A release build never listens anywhere but the Wi-Fi
 * address. See phase 7.4's notes for how to reach the emulator's server from the host.
 */
fun interface TransferDebugLoopback {
    fun enabled(): Boolean
}
