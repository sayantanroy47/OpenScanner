// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.common.PublicSuffixes
import app.openscanner.core.model.findAllIn
import app.openscanner.engine.pdf.annot.PdfTextQuads

/**
 * The addresses a hyperlink on a page can open (FR-ANN-013). Pure, so the rules are tested on the host.
 *
 * A link opens a web address (http or https) or a mail address (mailto:). What the person types is checked here before it is
 * written: a bare domain such as `example.com/a` is taken as https when it ends in a public suffix (`.com`, `.co.uk`; A7c-022), and
 * anything with a space, another scheme (javascript:, file:), no dot, or an ending that is no suffix (`1.2`, and `notes.txt` once
 * the app carries the list) is refused, so a link the app writes always opens a page the person meant.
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
            bareDomain.matches(trimmed) && PublicSuffixes.hasKnownSuffix(trimmed.substringBefore('/')) -> "https://$trimmed"
            else -> null
        }
    }

    /**
     * Reads the public suffix list now, so the first link the person types does not pay for parsing it on the main thread (R14a-020).
     * The viewer calls it off the main thread when it opens.
     */
    fun warm() {
        PublicSuffixes.hasKnownSuffix("example.com")
    }

    /** The web addresses written out in [text], in the order they appear: the plain URLs a page's text is scanned for. */
    fun findUrls(text: String): List<String> = plainUrl.findAllIn(text)
        .map { trimmedUrl(it.value) }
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
        return plainUrl.findAllIn(written).mapNotNull { match ->
            val start = match.range.first
            var address = trimmedUrl(match.value)
            // The written index of each character of the address, so the link is placed over every character it covers.
            val covered = ArrayList<Int>()
            for (index in start until start + address.length) covered += index
            val breakAt = match.range.last + 1
            if (address.length == match.value.length && breakAt < written.length && written[breakAt] == '\n' &&
                unfinishedAtBreak(address)
            ) {
                // A web address the line was broken at goes on at the start of the next line, when no space parts the two (R07a-014).
                val begin = breakAt + 1
                var end = begin
                while (end < written.length && isAddressCharacter(written[end])) end++
                if (end > begin) {
                    for (index in begin until end) covered += index
                    address = trimmedUrl(address + written.substring(begin, end))
                }
            }
            val normalised = normalise(address) ?: return@mapNotNull null
            FoundUrl(normalised, characterOwner[covered.first()], characterOwner[covered[address.length - 1]])
        }.toList()
    }

    /**
     * True when a web address that ends at a line break is plainly unfinished there: it ends in a hyphen or a path mark, and a path has
     * begun. An address that ends in a letter or a digit, such as `https://example.com/docs` before "for details", is left alone, since
     * a line that ends so may be the end of the address.
     */
    private fun unfinishedAtBreak(address: String): Boolean {
        if (address.last() !in "-/_=&?#%+") return false
        return address.substringAfter("://", "").substringAfter('/', "").length >= 2
    }

    /** The characters an address is written with, when it goes on from the start of a line: letters and digits of the ASCII set, and the marks a path uses. */
    private fun isAddressCharacter(c: Char): Boolean = (c.code < 128 && c.isLetterOrDigit()) || c in "-._~%/?#=&+"
}

/** A plain URL on a page: its address, and the first and last of the page's characters it is written in (both inclusive). */
internal data class FoundUrl(val address: String, val first: Int, val last: Int)

/**
 * A plain URL without the punctuation after it: a full stop, comma or semicolon, and a closing bracket the URL did not open. A bracket that
 * closes one the URL itself opened is part of it (a Wikipedia article's title), so it stays.
 */
private fun trimmedUrl(raw: String): String {
    var end = raw.length
    while (end > 0) {
        val last = raw[end - 1]
        val unopenedClose = last == ')' && raw.substring(0, end).count { it == ')' } > raw.substring(0, end).count { it == '(' }
        if (last == '.' || last == ',' || last == ';' || unopenedClose) end-- else break
    }
    return raw.substring(0, end)
}
