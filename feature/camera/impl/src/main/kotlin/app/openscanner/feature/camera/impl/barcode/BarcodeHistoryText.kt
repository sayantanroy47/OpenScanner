// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.barcode

import app.openscanner.engine.barcode.BarcodeContent
import app.openscanner.engine.barcode.BarcodeContentParser
import app.openscanner.engine.barcode.WifiSecurity

/**
 * What the barcode history keeps of a code (A1c-022): the text as it was read, except a Wi-Fi code, which is kept without its
 * password. The history is on by default and is the part of the app most often glanced at, and a network key at rest is the
 * one thing in it nobody needs: the network's name and security are enough to know the entry again, and the code itself is
 * still on the wall to join from.
 */
internal fun historyText(text: String): String {
    val wifi = BarcodeContentParser.parse(text) as? BarcodeContent.WiFi ?: return text
    if (wifi.password == null) return text
    val type = when (wifi.security) {
        WifiSecurity.OPEN -> "nopass"
        WifiSecurity.WEP -> "WEP"
        WifiSecurity.WPA -> "WPA"
        WifiSecurity.WPA3 -> "SAE"
    }
    return buildString {
        append("WIFI:T:").append(type).append(";S:").append(escapeWifi(wifi.ssid)).append(';')
        if (wifi.hidden) append("H:true;")
        append(';')
    }
}

/** True for a Wi-Fi code that names a secured network but holds no password: one the history kept without it. */
internal fun BarcodeContent.WiFi.passwordNotKept(): Boolean = password == null && security != WifiSecurity.OPEN

/**
 * False for a history entry that is not the whole code: a Wi-Fi entry kept without its password. Copying such an entry would
 * put a network with no key on the clipboard, so the history does not offer the copy for it.
 */
internal fun isWholeCode(historyText: String): Boolean =
    (BarcodeContentParser.parse(historyText) as? BarcodeContent.WiFi)?.passwordNotKept() != true

/** The `WIFI:` format's escapes: a backslash before `\`, `;`, `,`, `:` and `"`. */
private fun escapeWifi(value: String): String = buildString {
    for (c in value) {
        if (c in WIFI_SPECIAL) append('\\')
        append(c)
    }
}

private const val WIFI_SPECIAL = "\\;,:\""
