// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

/**
 * The phone's IPv4 address on the Wi-Fi network and that network's prefix length, which together say who is "on the same Wi-Fi"
 * (FR-SND-016).
 *
 * It is plain bytes rather than a `java.net.InetAddress` on purpose: only `core:security` may name `java.net` (LayeringTest), and the
 * transfer feature has to describe the address it found in `LinkProperties` without naming it. The server turns it into a socket
 * address itself.
 *
 * Build one with [lanOrNull], which refuses every address that is not a private local one, so a phone whose Wi-Fi somehow carries a
 * public address never opens a server on it.
 */
class LanAddress private constructor(
    private val bytes: ByteArray,
    /** How many leading bits name the network: 24 for a home router's 255.255.255.0. */
    val prefixLength: Int,
) {
    /** The four bytes of the address, as a copy. */
    val octets: ByteArray get() = bytes.copyOf()

    /** The dotted form, as the phone shows it: `192.168.1.23`. */
    val dotted: String get() = bytes.joinToString(".") { (it.toInt() and 0xFF).toString() }

    /**
     * The prefix the server answers within: the network's own, but never wider than a /16 ([WIDEST_ANSWERED_PREFIX], A11c-024).
     * A corporate or carrier Wi-Fi that reports a /8 or a /10 still works, for the computers near this phone's address, while
     * the other millions of addresses such a network spans are turned away before they reach the PIN.
     */
    val answeredPrefix: Int get() = maxOf(prefixLength, WIDEST_ANSWERED_PREFIX)

    /**
     * True when [peer] (four bytes) is on the same network as this address, within [answeredPrefix]. Anything that is not four
     * bytes is not.
     */
    fun sameSubnet(peer: ByteArray): Boolean {
        if (peer.size != IPV4_BYTES) return false
        return (toInt(peer) and mask(answeredPrefix)) == (toInt(bytes) and mask(answeredPrefix))
    }

    /** True for 127.0.0.0/8, which production never binds to. */
    val isLoopback: Boolean get() = (bytes[0].toInt() and 0xFF) == LOOPBACK_FIRST_OCTET

    override fun equals(other: Any?): Boolean =
        other is LanAddress && other.prefixLength == prefixLength && other.bytes.contentEquals(bytes)

    override fun hashCode(): Int = bytes.contentHashCode() * PRIME + prefixLength

    override fun toString(): String = "$dotted/$prefixLength"

    companion object {
        const val IPV4_BYTES = 4

        /** A network wider than a /8 is not a local network. */
        const val MIN_PREFIX = 8
        const val MAX_PREFIX = 32

        /** The widest prefix whose peers the server answers; a wider network is narrowed to this around the phone's address. */
        const val WIDEST_ANSWERED_PREFIX = 16

        private const val LOOPBACK_FIRST_OCTET = 127
        private const val PRIME = 31

        /**
         * The address, when [octets] is an IPv4 address the server may serve from: a private (RFC 1918), shared (RFC 6598, a carrier's
         * or a hotspot's 100.64.0.0/10) or link-local (169.254.0.0/16) address with a prefix of /8 to /32. Null for IPv6, for a public,
         * loopback, unspecified or multicast address, and for a prefix that would take in half the internet.
         */
        fun lanOrNull(octets: ByteArray, prefixLength: Int): LanAddress? {
            if (octets.size != IPV4_BYTES || prefixLength !in MIN_PREFIX..MAX_PREFIX) return null
            if (!isLocalUnicast(octets)) return null
            return LanAddress(octets.copyOf(), prefixLength)
        }

        /** True when [octets] is a private, shared or link-local IPv4 unicast address. */
        fun isLocalUnicast(octets: ByteArray): Boolean {
            if (octets.size != IPV4_BYTES) return false
            val a = octets[0].toInt() and 0xFF
            val b = octets[1].toInt() and 0xFF
            return a == 10 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 100 && b in 64..127) ||
                (a == 169 && b == 254)
        }

        /**
         * Loopback, for the server's own tests and the debug-build `adb forward` listener only. It is internal so nothing outside this
         * module can build one.
         */
        internal fun loopback(prefixLength: Int = MIN_PREFIX): LanAddress =
            LanAddress(byteArrayOf(127, 0, 0, 1), prefixLength)

        private fun toInt(octets: ByteArray): Int =
            ((octets[0].toInt() and 0xFF) shl 24) or
                ((octets[1].toInt() and 0xFF) shl 16) or
                ((octets[2].toInt() and 0xFF) shl 8) or
                (octets[3].toInt() and 0xFF)

        private fun mask(prefixLength: Int): Int =
            if (prefixLength <= 0) 0 else (-1 shl (MAX_PREFIX - prefixLength))
    }
}
