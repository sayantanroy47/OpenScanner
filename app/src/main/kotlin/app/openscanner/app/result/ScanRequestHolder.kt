// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.result

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The request the scan-for-result activity is serving, for the screens it shows (M1 1.13-05).
 *
 * The return screen is an ordinary destination and cannot take an intent as an argument; the activity puts the request here when
 * it starts and clears it when it finishes. There is one activity of that kind at a time, so one slot is enough, and a recreated
 * activity reads its intent again and writes the same value.
 */
class ScanRequestHolder {
    var request: ScanIntentRequest? by mutableStateOf(null)
}
