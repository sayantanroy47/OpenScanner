// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDateTime
import kotlin.time.Instant

/**
 * `expand` is the token filler that email subjects and bodies use, and `resolve` is the file-name rule on top of it
 * (FR-SND-001, FR-SND-005). The two must not be confused: a body keeps its line breaks and its length, a file name does not.
 */
class FilenameTemplateExpandTest {
    private val now: LocalDateTime = LocalDateTime.of(2026, 10, 17, 9, 5, 3)

    private fun document(title: String) = Document(
        id = DocumentId("doc"),
        title = title,
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    @Test
    fun `expand keeps line breaks in a body`() {
        val body = FilenameTemplate.expand("Attached: {title}\nPages: {pages}", document("Invoice"), 3, now = now)
        assertThat(body).isEqualTo("Attached: Invoice\nPages: 3")
    }

    @Test
    fun `expand keeps characters a file name may not hold`() {
        val subject = FilenameTemplate.expand("Re: {title}?", document("Tax: 2026/27"), 1, now = now)
        assertThat(subject).isEqualTo("Re: Tax: 2026/27?")
    }

    @Test
    fun `expand is not cut to the file name length`() {
        val long = "x".repeat(300)
        assertThat(FilenameTemplate.expand("{title}", document(long), 1, now = now)).isEqualTo(long)
    }

    @Test
    fun `resolve still makes a file name safe`() {
        assertThat(FilenameTemplate.resolve("{title}", document("a/b:c"), 1, now = now)).isEqualTo("a b c")
        assertThat(FilenameTemplate.resolve("{title}", document("x".repeat(300)), 1, now = now)).hasLength(120)
    }

    @Test
    fun `a blank template is the title, as a file name and as text`() {
        assertThat(FilenameTemplate.expand("   ", document("Receipt"), 1, now = now)).isEqualTo("Receipt")
        assertThat(FilenameTemplate.resolve("", document("Receipt"), 1, now = now)).isEqualTo("Receipt")
    }

    @Test
    fun `an unknown token is left as typed so a typo shows`() {
        assertThat(FilenameTemplate.expand("Invoice {titel}", document("Invoice"), 1, now = now))
            .isEqualTo("Invoice {titel}")
    }

    @Test
    fun `the date and counter tokens are filled from the given clock and position`() {
        assertThat(FilenameTemplate.expand("{date}_{time}_{counter:3}", document("x"), 1, counter = 7, now = now))
            .isEqualTo("2026-10-17_090503_007")
    }

    @Test
    fun `a long title in a script of wide characters is cut to bytes a file system holds`() {
        // 120 Hindi characters are 360 bytes: a page file named after them ("…_001.jpg") could not be created, so the export failed.
        val name = FilenameTemplate.sanitise("न".repeat(150))
        assertThat(name.toByteArray(Charsets.UTF_8).size).isAtMost(200)
        assertThat(name).isEqualTo("न".repeat(66))
        assertThat(FilenameTemplate.sanitise("x".repeat(150))).hasLength(120)
    }

    @Test
    fun `a cut never leaves half an emoji`() {
        val name = FilenameTemplate.sanitise("📄".repeat(80))
        assertThat(Character.isHighSurrogate(name.last())).isFalse()
        assertThat(name.toByteArray(Charsets.UTF_8).size).isAtMost(200)
    }
}
