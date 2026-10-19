// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import app.openscanner.core.security.lan.LanAddress

/**
 * One address a network's `LinkProperties` lists: its raw bytes (4 for IPv4, 16 for IPv6) and its prefix length.
 *
 * It is plain data so the choice below can be tested without Android, and so this module never names `java.net` (LayeringTest).
 */
class LinkCandidate(val octets: ByteArray, val prefixLength: Int)

/**
 * Which of the Wi-Fi network's addresses the transfer server listens on (FR-SND-016).
 *
 * A Wi-Fi network usually lists one IPv4 address and one or more IPv6 ones. The server serves IPv4 only: a computer's browser
 * reaches an IPv4 address it is shown, and the subnet rule is simple and exact there. The first IPv4 address that
 * [LanAddress.lanOrNull] accepts (private, shared or link-local, with a real prefix) is the one; with none, there is no server.
 */
internal object WifiAddresses {
    fun pick(candidates: List<LinkCandidate>): LanAddress? =
        candidates
            .asSequence()
            .filter { it.octets.size == LanAddress.IPV4_BYTES }
            // A link-local address (169.254/16) is the last resort: it means the router gave none, and a computer may still share it.
            .sortedBy { if (isLinkLocal(it.octets)) 1 else 0 }
            .mapNotNull { LanAddress.lanOrNull(it.octets, it.prefixLength) }
            .firstOrNull()

    private fun isLinkLocal(octets: ByteArray): Boolean =
        (octets[0].toInt() and 0xFF) == LINK_LOCAL_A && (octets[1].toInt() and 0xFF) == LINK_LOCAL_B

    private const val LINK_LOCAL_A = 169
    private const val LINK_LOCAL_B = 254
}
