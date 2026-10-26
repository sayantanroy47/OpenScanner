// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import app.openscanner.core.security.EgressPurpose
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The activity row's words (R.13 fix): the place and the purpose are plain, and the raw address is kept for the details only. */
class LedgerLabelsTest {
    @Test
    fun `a peer on the Wi-Fi is your computer, and its address is kept for the details`() {
        assertThat(LedgerLabels.placeOf("lan:127.0.0.1")).isEqualTo(LedgerPlace.YOUR_COMPUTER)
        assertThat(LedgerLabels.addressOf("lan:127.0.0.1")).isEqualTo("127.0.0.1")
        assertThat(LedgerLabels.isBlocked("lan:127.0.0.1")).isFalse()
    }

    @Test
    fun `a host on the internet is a server, and the host is the details`() {
        assertThat(LedgerLabels.placeOf("drive.example.com")).isEqualTo(LedgerPlace.INTERNET)
        assertThat(LedgerLabels.addressOf("drive.example.com")).isEqualTo("drive.example.com")
        assertThat(LedgerLabels.addressOf("files.example.com:443")).isEqualTo("files.example.com:443")
    }

    @Test
    fun `a blocked request is a server, and its digest is the details`() {
        assertThat(LedgerLabels.placeOf("blocked:3f2a9c1b0d4e")).isEqualTo(LedgerPlace.INTERNET)
        assertThat(LedgerLabels.isBlocked("blocked:3f2a9c1b0d4e")).isTrue()
        assertThat(LedgerLabels.addressOf("blocked:3f2a9c1b0d4e")).isEqualTo("3f2a9c1b0d4e")
    }

    @Test
    fun `every purpose has its own plain label, so no two rows read alike`() {
        val labels = EgressPurpose.entries.map { LedgerLabels.purposeLabelRes(it) }

        assertThat(labels).hasSize(EgressPurpose.entries.size)
        assertThat(labels.toSet()).hasSize(EgressPurpose.entries.size)
        assertThat(labels).doesNotContain(0)
    }

    @Test
    fun `the LAN transfer is named for what the person sees`() {
        assertThat(LedgerLabels.purposeLabelRes(EgressPurpose.LOCAL_TRANSFER))
            .isEqualTo(R.string.os_feature_settings_impl_ledger_purpose_transfer)
        assertThat(LedgerLabels.placeLabelRes(LedgerPlace.YOUR_COMPUTER))
            .isEqualTo(R.string.os_feature_settings_impl_ledger_place_computer)
    }
}
