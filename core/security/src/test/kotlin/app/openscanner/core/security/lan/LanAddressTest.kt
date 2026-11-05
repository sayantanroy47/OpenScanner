// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which addresses the transfer server may listen on, and who counts as "on the same Wi-Fi" (FR-SND-016). */
class LanAddressTest {
    private fun ip(a: Int, b: Int, c: Int, d: Int) = byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte())

    @Test
    fun `private, shared and link-local addresses are local`() {
        assertThat(LanAddress.lanOrNull(ip(192, 168, 1, 23), 24)).isNotNull()
        assertThat(LanAddress.lanOrNull(ip(10, 0, 2, 16), 24)).isNotNull()
        assertThat(LanAddress.lanOrNull(ip(172, 20, 0, 5), 16)).isNotNull()
        assertThat(LanAddress.lanOrNull(ip(100, 64, 0, 9), 10)).isNotNull()
        assertThat(LanAddress.lanOrNull(ip(169, 254, 7, 7), 16)).isNotNull()
    }

    @Test
    fun `public, loopback, unspecified and multicast addresses are refused`() {
        assertThat(LanAddress.lanOrNull(ip(8, 8, 8, 8), 24)).isNull()
        assertThat(LanAddress.lanOrNull(ip(127, 0, 0, 1), 8)).isNull()
        assertThat(LanAddress.lanOrNull(ip(0, 0, 0, 0), 8)).isNull()
        assertThat(LanAddress.lanOrNull(ip(224, 0, 0, 251), 24)).isNull()
        assertThat(LanAddress.lanOrNull(ip(172, 32, 0, 1), 16)).isNull()
    }

    @Test
    fun `IPv6 and a prefix wider than a slash 8 are refused`() {
        assertThat(LanAddress.lanOrNull(ByteArray(16), 64)).isNull()
        assertThat(LanAddress.lanOrNull(ip(10, 0, 0, 1), 7)).isNull()
        assertThat(LanAddress.lanOrNull(ip(10, 0, 0, 1), 33)).isNull()
    }

    @Test
    fun `the subnet is the prefix`() {
        val home = LanAddress.lanOrNull(ip(192, 168, 1, 23), 24)!!

        assertThat(home.sameSubnet(ip(192, 168, 1, 99))).isTrue()
        assertThat(home.sameSubnet(ip(192, 168, 2, 99))).isFalse()
        assertThat(home.sameSubnet(ip(10, 0, 0, 1))).isFalse()
        assertThat(home.sameSubnet(ByteArray(16))).isFalse()

        val single = LanAddress.lanOrNull(ip(10, 1, 2, 3), 32)!!
        assertThat(single.sameSubnet(ip(10, 1, 2, 3))).isTrue()
        assertThat(single.sameSubnet(ip(10, 1, 2, 4))).isFalse()
    }

    @Test
    fun `a network wider than a slash 16 is answered only within the phone's slash 16`() {
        // A corporate /8 and a carrier's /10 still serve, but only the computers near the phone's own address (A11c-024).
        val corporate = LanAddress.lanOrNull(ip(10, 1, 2, 3), 8)!!
        assertThat(corporate.prefixLength).isEqualTo(8)
        assertThat(corporate.answeredPrefix).isEqualTo(16)
        assertThat(corporate.sameSubnet(ip(10, 1, 200, 9))).isTrue()
        assertThat(corporate.sameSubnet(ip(10, 200, 0, 1))).isFalse()

        val carrier = LanAddress.lanOrNull(ip(100, 64, 7, 9), 10)!!
        assertThat(carrier.sameSubnet(ip(100, 64, 250, 1))).isTrue()
        assertThat(carrier.sameSubnet(ip(100, 65, 0, 1))).isFalse()

        val home = LanAddress.lanOrNull(ip(192, 168, 1, 23), 24)!!
        assertThat(home.answeredPrefix).isEqualTo(24)
    }

    @Test
    fun `the emulator's NAT gateway is on the emulator's Wi-Fi subnet`() {
        // The emulator console's `redir` arrives from 10.0.2.2, which is why it reaches the server without the debug listener.
        val emulator = LanAddress.lanOrNull(ip(10, 0, 2, 16), 24)!!

        assertThat(emulator.sameSubnet(ip(10, 0, 2, 2))).isTrue()
        assertThat(emulator.dotted).isEqualTo("10.0.2.16")
    }

    @Test
    fun `the octets are a copy`() {
        val bytes = ip(192, 168, 0, 10)
        val address = LanAddress.lanOrNull(bytes, 24)!!
        bytes[3] = 99
        address.octets[3] = 77

        assertThat(address.dotted).isEqualTo("192.168.0.10")
    }
}
