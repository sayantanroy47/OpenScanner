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
 * It is written in the characters the stamp's own font knows (digits, `- : . ,`, space, and `U T C N S E W`) - for example
 * `2026-10-09 09:41:07 UTC 51.5007 N 0.1246 W` - so what is drawn is exactly what is here.
 */
object EvidenceStamp {
    private val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT).withZone(ZoneOffset.UTC)

    fun text(now: Instant, location: EvidenceManifest.LocationInfo?): String {
        val moment = time.format(now) + " UTC"
        location ?: return moment
        val north = if (location.latitude >= 0) "N" else "S"
        val east = if (location.longitude >= 0) "E" else "W"
        val lat = String.format(Locale.ROOT, "%.4f", abs(location.latitude))
        val lon = String.format(Locale.ROOT, "%.4f", abs(location.longitude))
        return "$moment $lat $north $lon $east"
    }
}
