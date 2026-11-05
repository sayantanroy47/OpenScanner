// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.settings.impl

import app.openscanner.core.security.EgressPurpose

/*
 * The words an activity row shows (Milestone R, R.13 fix): what a request was for, and where it went, in the person's words. The
 * ledger keeps the raw destination ("lan:127.0.0.1", "blocked:3f2a…", a host name); the row shows a plain label for it, and the
 * address itself only in its details. Pure, so the mapping is a JVM test.
 */

/** Where a request went, as the row names it. A peer on the Wi-Fi is the person's own computer; anything else is a server. */
internal enum class LedgerPlace { YOUR_COMPUTER, INTERNET }

internal object LedgerLabels {
    private const val LAN_PREFIX = "lan:"
    private const val BLOCKED_PREFIX = "blocked:"

    /** The place a ledger destination names: a computer that fetched a file over the Wi-Fi, or a server on the internet. */
    fun placeOf(destination: String): LedgerPlace =
        if (destination.startsWith(LAN_PREFIX)) LedgerPlace.YOUR_COMPUTER else LedgerPlace.INTERNET

    /** Whether the destination is the digest of a request that was blocked, rather than an address that was reached. */
    fun isBlocked(destination: String): Boolean = destination.startsWith(BLOCKED_PREFIX)

    /** The address the details line shows: the peer's address, the host, or the digest of a blocked request, without its prefix. */
    fun addressOf(destination: String): String = when {
        destination.startsWith(LAN_PREFIX) -> destination.removePrefix(LAN_PREFIX)
        destination.startsWith(BLOCKED_PREFIX) -> destination.removePrefix(BLOCKED_PREFIX)
        else -> destination
    }

    /** The plain name of what a request was for. Each purpose has its own name, so no two rows read alike. */
    fun purposeLabelRes(purpose: EgressPurpose): Int = when (purpose) {
        EgressPurpose.LANGUAGE_PACK_DOWNLOAD -> R.string.os_feature_settings_impl_ledger_purpose_language_pack
        EgressPurpose.MODEL_DOWNLOAD -> R.string.os_feature_settings_impl_ledger_purpose_model
        EgressPurpose.DIAGNOSTIC_REPORT -> R.string.os_feature_settings_impl_ledger_purpose_report
        EgressPurpose.LICENSING -> R.string.os_feature_settings_impl_ledger_purpose_licensing
        EgressPurpose.DESTINATION_UPLOAD -> R.string.os_feature_settings_impl_ledger_purpose_upload
        EgressPurpose.DESTINATION_AUTH -> R.string.os_feature_settings_impl_ledger_purpose_sign_in
        EgressPurpose.WEB_PAGE_IMPORT -> R.string.os_feature_settings_impl_ledger_purpose_web_page
        EgressPurpose.LOCAL_TRANSFER -> R.string.os_feature_settings_impl_ledger_purpose_transfer
    }

    /**
     * The line the privacy room gives for a feature that can reach the network, in the person's words (G-006). Purposes that
     * share a reason share a line, so the room lists each kind once. The `when` has no `else`, so a new network feature cannot
     * compile without saying here when it reaches the network.
     */
    fun networkLineRes(purpose: EgressPurpose): Int = when (purpose) {
        EgressPurpose.LANGUAGE_PACK_DOWNLOAD, EgressPurpose.MODEL_DOWNLOAD -> R.string.os_feature_settings_impl_network_line_downloads
        EgressPurpose.DIAGNOSTIC_REPORT -> R.string.os_feature_settings_impl_network_line_report
        EgressPurpose.LICENSING -> R.string.os_feature_settings_impl_network_line_licensing
        EgressPurpose.DESTINATION_UPLOAD, EgressPurpose.DESTINATION_AUTH -> R.string.os_feature_settings_impl_network_line_destinations
        EgressPurpose.WEB_PAGE_IMPORT -> R.string.os_feature_settings_impl_network_line_web
        EgressPurpose.LOCAL_TRANSFER -> R.string.os_feature_settings_impl_network_line_transfer
    }

    /** The place's plain name, as the row's second line begins with it. */
    fun placeLabelRes(place: LedgerPlace): Int = when (place) {
        LedgerPlace.YOUR_COMPUTER -> R.string.os_feature_settings_impl_ledger_place_computer
        LedgerPlace.INTERNET -> R.string.os_feature_settings_impl_ledger_place_internet
    }
}
