// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.replaceEach
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The filename templates of FR-SND-001.
 *
 * A user who exports a hundred documents should not have to name them one by one, so a template like
 * `{date:yyyy-MM-dd}_{title}_{counter}` is data, not code: it is stored per portal in Phase 11 and
 * resolved here.
 *
 * The resolver is strict about one thing only - a filename must never be empty or contain a path
 * separator - because an export that writes to the wrong directory is worse than an ugly name.
 */
object FilenameTemplate {
    const val DEFAULT = "{title}"

    /**
     * Resolves [template] against [document] and the export's position.
     *
     * Supported tokens: `{title}`, `{type}`, `{mode}`, `{date}` and `{date:<pattern>}`, `{time}`,
     * `{pages}`, `{counter}` and `{counter:<padding>}`. An unknown token is left alone rather than
     * blanked, so a user can see their typo in the resulting name.
     */
    fun resolve(
        template: String,
        document: Document,
        pageCount: Int,
        counter: Int = 1,
        now: java.time.LocalDateTime = java.time.LocalDateTime.now(ZoneId.systemDefault()),
    ): String = sanitise(expand(template, document, pageCount, counter, now))

    /**
     * [resolve] without the file-name rules: the tokens are filled in and the text is otherwise kept as written. An email's
     * subject and body use this, because a body has line breaks and is longer than a file name may be (FR-SND-005).
     */
    fun expand(
        template: String,
        document: Document,
        pageCount: Int,
        counter: Int = 1,
        now: java.time.LocalDateTime = java.time.LocalDateTime.now(ZoneId.systemDefault()),
    ): String {
        val base = if (template.isBlank()) DEFAULT else template
        return TOKEN.replaceEach(base) { match ->
            val body = match.groupValues[1]
            when {
                body.equals("title", true) -> {
                    document.title
                }

                body.equals("type", true) -> {
                    document.docType.id
                }

                body.equals("mode", true) -> {
                    document.sourceMode.id
                }

                body.equals("pages", true) -> {
                    pageCount.toString()
                }

                // What was read off the paper (M1 1.16-03): nothing when nothing was, so a name never says "null".
                body.equals("barcode", true) -> {
                    document.barcode.orEmpty()
                }

                body.equals("asn", true) -> {
                    document.asn?.toString().orEmpty()
                }

                body.equals("date", true) -> {
                    formatter(DATE_PATTERN).format(now)
                }

                body.equals("time", true) -> {
                    formatter(TIME_PATTERN).format(now)
                }

                body.startsWith("date:", true) -> {
                    formatPattern(body.substringAfter(':'), now)
                }

                body.equals("counter", true) -> {
                    counter.toString()
                }

                body.startsWith("counter:", true) -> {
                    val width = body.substringAfter(':').toIntOrNull() ?: 0
                    counter.toString().padStart(width, '0')
                }

                else -> {
                    match.value
                }
            }
        }
    }

    /** A user-written pattern that turns out not to be legal falls back to the plain date. */
    private fun formatPattern(pattern: String, now: java.time.LocalDateTime): String =
        runCatching { formatter(pattern).format(now) }
            .getOrDefault(formatter(DATE_PATTERN).format(now))

    /**
     * Built per call rather than cached in a field: the user can change the system language while the
     * app is running, and a name stamped in the previous locale would be wrong. Lint's
     * `ConstantLocale` check exists for exactly this.
     */
    private fun formatter(pattern: String): DateTimeFormatter =
        DateTimeFormatter.ofPattern(pattern, Locale.getDefault())

    /**
     * Makes a string safe to use as a filename on every filesystem the app might write to: no path
     * separators, no control characters, no reserved Windows names, and a bounded length.
     */
    fun sanitise(name: String): String {
        val cleaned = name
            .replace(Regex("""[\\/:*?"<>|\u0000-\u001F]"""), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trimEnd('.')
        val safe = if (cleaned.isEmpty()) "Scan" else cleaned
        val bounded = bounded(safe, MAX_LENGTH, MAX_BYTES)
        return if (bounded.uppercase() in RESERVED) "${bounded}_" else bounded
    }

    /**
     * [name] cut to at most [maxChars] characters and [maxBytes] bytes of UTF-8, at a whole character. A file system holds 255 bytes
     * of name, not 255 characters: 120 characters of Hindi or Chinese are 360 bytes, and a page file named after them ("…_001.jpg")
     * could not be created at all, so the export failed. The cut is never inside a surrogate pair, which would leave half an emoji.
     */
    internal fun bounded(name: String, maxChars: Int, maxBytes: Int): String {
        var end = 0
        var chars = 0
        var bytes = 0
        while (end < name.length) {
            val codePoint = name.codePointAt(end)
            val size = Character.charCount(codePoint)
            val utf8 = when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (chars + size > maxChars || bytes + utf8 > maxBytes) break
            end += size
            chars += size
            bytes += utf8
        }
        return if (end == name.length) name else name.substring(0, end).trim()
    }

    /** Appends the format's extension once, so "report.pdf" never becomes "report.pdf.pdf". */
    fun withExtension(name: String, format: ExportFormat): String {
        val extension = format.extension
        return if (name.endsWith(".$extension", ignoreCase = true)) name else "$name.$extension"
    }

    /**
     * The name of one part of a split export, e.g. `report (2 of 5).pdf` (FR-SND-001 auto-split).
     */
    fun partName(name: String, part: Int, parts: Int, format: ExportFormat): String {
        val stem = name.substringBeforeLast('.', name)
        return withExtension("$stem (${part + 1} of $parts)", format)
    }

    private const val MAX_LENGTH = 120

    /**
     * The most bytes a name is, in UTF-8: the 255 a file system allows, less room for what is added to it (" (10 of 10).pdf",
     * "_0001.png", " (2)").
     */
    private const val MAX_BYTES = 200
    private const val DATE_PATTERN = "yyyy-MM-dd"
    private const val TIME_PATTERN = "HHmmss"
    // The closing brace is escaped: Android's regex engine (ICU) rejects a bare `}`, which the JVM's accepts, and a pattern that
    // fails to compile here fails the first export on a device (found by `ScanForResultTest`, not by any host test).
    private val TOKEN = Regex("""\{([^{}]+)\}""")
    private val RESERVED = setOf(
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    )
}
