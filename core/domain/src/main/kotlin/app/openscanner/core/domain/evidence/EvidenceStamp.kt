// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.evidence

import app.openscanner.core.evidence.EvidenceManifest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * The text of the visible stamp on an evidence page (M1 1.23-02): the time, in UTC so it reads the same everywhere, and the
 * place when the phone could say where it was.
 *
 * It is written in the characters the stamp's own font knows (digits, capitals and `- : . , + / ( )`) - for example
 * `2026-10-09 09:41:07 UTC (11:41 +02:00) 51.5007 N 0.1246 W` - so what is drawn is exactly what is here. The phone's own time
 * and offset follow in brackets when its zone is not UTC, so a person reading the page sees the time they lived through.
 */
object EvidenceStamp {
    private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC)

    fun text(
        now: Instant,
        location: EvidenceManifest.LocationInfo?,
        zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    ): String {
        val offset = zone.rules.getOffset(now)
        val local = if (offset.totalSeconds == 0) {
            ""
        } else {
            " (" + DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT).withZone(zone).format(now) + " " + offset.id + ")"
        }
        val moment = time.format(now) + " UTC" + local
        location ?: return moment
        val north = if (location.latitude >= 0) "N" else "S"
        val east = if (location.longitude >= 0) "E" else "W"
        val lat = String.format(Locale.ROOT, "%.4f", abs(location.latitude))
        val lon = String.format(Locale.ROOT, "%.4f", abs(location.longitude))
        return "$moment $lat $north $lon $east"
    }
}
