// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import androidx.lifecycle.Lifecycle
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which Wi-Fi address the server listens on, when the screen stops it, and how two downloads keep their names (FR-SND-016). */
class WifiAddressesTest {
    private fun v4(a: Int, b: Int, c: Int, d: Int, prefix: Int) =
        LinkCandidate(byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte()), prefix)

    private fun v6(prefix: Int = 64) = LinkCandidate(ByteArray(16) { if (it == 0) 0xFE.toByte() else 1 }, prefix)

    @Test
    fun `the IPv4 address is chosen over the IPv6 ones`() {
        val picked = WifiAddresses.pick(listOf(v6(), v6(128), v4(192, 168, 1, 23, 24)))

        assertThat(picked?.dotted).isEqualTo("192.168.1.23")
        assertThat(picked?.prefixLength).isEqualTo(24)
    }

    @Test
    fun `a router's address is preferred to a link-local one`() {
        val picked = WifiAddresses.pick(listOf(v4(169, 254, 3, 4, 16), v4(10, 0, 2, 16, 24)))

        assertThat(picked?.dotted).isEqualTo("10.0.2.16")
    }

    @Test
    fun `a link-local address is used when it is all there is`() {
        assertThat(WifiAddresses.pick(listOf(v4(169, 254, 3, 4, 16)))?.dotted).isEqualTo("169.254.3.4")
    }

    @Test
    fun `no usable address means no server`() {
        assertThat(WifiAddresses.pick(emptyList())).isNull()
        assertThat(WifiAddresses.pick(listOf(v6()))).isNull()
        // A public address on the Wi-Fi is not a local network, and a prefix of /0 would take in the internet.
        assertThat(WifiAddresses.pick(listOf(v4(81, 2, 3, 4, 24)))).isNull()
        assertThat(WifiAddresses.pick(listOf(v4(192, 168, 1, 23, 0)))).isNull()
    }

    @Test
    fun `the screen stops the server when it stops or goes`() {
        assertThat(TransferLifecycle.stopsServer(Lifecycle.Event.ON_STOP)).isTrue()
        assertThat(TransferLifecycle.stopsServer(Lifecycle.Event.ON_DESTROY)).isTrue()
        assertThat(TransferLifecycle.stopsServer(Lifecycle.Event.ON_PAUSE)).isFalse()
        assertThat(TransferLifecycle.stopsServer(Lifecycle.Event.ON_RESUME)).isFalse()
        assertThat(TransferLifecycle.stopsServer(Lifecycle.Event.ON_START)).isFalse()
    }

    @Test
    fun `two documents with one title download under two names`() {
        val used = mutableSetOf<String>()

        assertThat(ExportedTransferFiles.uniqueName("Invoice.pdf", used)).isEqualTo("Invoice.pdf")
        assertThat(ExportedTransferFiles.uniqueName("Invoice.pdf", used)).isEqualTo("Invoice (2).pdf")
        assertThat(ExportedTransferFiles.uniqueName("invoice.PDF", used)).isEqualTo("invoice (3).PDF")
        assertThat(ExportedTransferFiles.uniqueName("a/b.pdf", used)).isEqualTo("a-b.pdf")
    }
}
