// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDateTime
import kotlin.time.Instant

/**
 * Filename templates on Android's regex engine.
 *
 * The template's token pattern had a bare `}`, which the JVM accepts and Android's ICU engine rejects, so on a device the first
 * export died while the class was being initialised - and every host test passed (M1 1.13-05 found it). This runs the real
 * thing where it runs.
 */
@RunWith(AndroidJUnit4::class)
class FilenameTemplateDeviceTest {
    private val document = Document(
        id = DocumentId("d1"),
        title = "Lease",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )
    private val now = LocalDateTime.of(2026, 10, 9, 13, 5, 9)

    @Test
    fun tokensAreResolvedOnTheDevice() {
        assertEquals("Lease", FilenameTemplate.resolve("{title}", document, 3, now = now))
        assertEquals("Lease 2026-10-09 3p", FilenameTemplate.resolve("{title} {date} {pages}p", document, 3, now = now))
        assertEquals("Lease-130509", FilenameTemplate.resolve("{title}-{time}", document, 3, now = now))
    }

    @Test
    fun anUnknownTokenIsLeftAlone() {
        assertEquals("Lease {nonsense}", FilenameTemplate.resolve("{title} {nonsense}", document, 1, now = now))
    }

    @Test
    fun aNameWithForbiddenCharactersIsMadeSafe() {
        assertEquals("a b c", FilenameTemplate.sanitise("a/b:c"))
    }
}
