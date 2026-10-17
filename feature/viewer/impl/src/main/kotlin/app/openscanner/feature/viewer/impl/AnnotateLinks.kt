// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfTextQuads

/**
 * The addresses a hyperlink on a page can open (FR-ANN-013). Pure, so the rules are tested on the host.
 *
 * A link opens a web address (http or https) or a mail address (mailto:). What the person types is checked here before it is
 * written: a bare domain such as `example.com/a` is taken as https, and anything with a space, another scheme (javascript:,
 * file:) or no dot is refused, so a link the app writes always opens a page the person meant.
 */
internal object LinkAddress {
    /** The longest address the app keeps. A longer one is refused rather than cut. */
    const val MAX_LENGTH: Int = 2048

    private val webAddress = Regex("^https?://[^\\s]+$", RegexOption.IGNORE_CASE)
    private val mailAddress = Regex("^mailto:[^\\s@]+@[^\\s@]+\\.[^\\s@]+$", RegexOption.IGNORE_CASE)
    private val bareDomain = Regex("^[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+(/[^\\s]*)?$")
    private val plainUrl = Regex("https?://[^\\s<>\"']+", RegexOption.IGNORE_CASE)

    /**
     * The address to write for [typed], or null when it is not one the app can link to. Surrounding spaces are dropped; the result is
     * never longer than [MAX_LENGTH].
     */
    fun normalise(typed: String): String? {
        val trimmed = typed.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return null
        return when {
            webAddress.matches(trimmed) -> trimmed
            mailAddress.matches(trimmed) -> trimmed
            bareDomain.matches(trimmed) -> "https://$trimmed"
            else -> null
        }
    }

    /** The web addresses written out in [text], in the order they appear: the plain URLs a page's text is scanned for. */
    fun findUrls(text: String): List<String> = plainUrl.findAll(text)
        .map { it.value.trimEnd('.', ',', ';', ')') }
        .filter { normalise(it) != null }
        .toList()

    /**
     * The plain URLs on a page, each with the characters it covers, so the link can be placed over them (FR-ANN-013). [first] and
     * [last] are indices into the page's characters, both inclusive. A URL that ends in punctuation keeps none of it.
     */
    fun findUrlsOnPage(text: PdfTextQuads): List<FoundUrl> {
        val written = StringBuilder()
        val characterOwner = ArrayList<Int>()
        for (index in 0 until text.size) {
            val code = text.codePoints[index]
            val piece = when {
                code == PdfTextQuads.NEWLINE -> "\n"
                Character.isValidCodePoint(code) -> String(Character.toChars(code))
                else -> "?"
            }
            for (unit in piece) {
                written.append(unit)
                characterOwner.add(index)
            }
        }
        return plainUrl.findAll(written).mapNotNull { match ->
            val address = match.value.trimEnd('.', ',', ';', ')')
            val normalised = normalise(address) ?: return@mapNotNull null
            val first = characterOwner[match.range.first]
            val last = characterOwner[match.range.first + address.length - 1]
            FoundUrl(normalised, first, last)
        }.toList()
    }
}

/** A plain URL on a page: its address, and the first and last of the page's characters it is written in (both inclusive). */
internal data class FoundUrl(val address: String, val first: Int, val last: Int)
