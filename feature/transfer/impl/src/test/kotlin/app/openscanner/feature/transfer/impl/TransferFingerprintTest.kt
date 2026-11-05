// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** What the serving screen shows of the session certificate's fingerprint (A10-101). */
class TransferFingerprintTest {
    @Test
    fun the_screen_shows_the_first_eight_pairs_spaced() {
        val full = "3F:9A:1C:00:42:7E:B5:D1:08:6A:C3:2F:91:E4:55:7B:0D:A8:36:FE:12:C9:84:5D:EB:20:7F:3A:99:61:C4:0B"

        assertThat(fingerprintStart(full)).isEqualTo("3F 9A 1C 00 42 7E B5 D1")
    }

    @Test
    fun a_short_or_missing_fingerprint_shows_what_there_is() {
        assertThat(fingerprintStart("3F:9A")).isEqualTo("3F 9A")
        assertThat(fingerprintStart("")).isEmpty()
    }
}
