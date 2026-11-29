// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import app.openscanner.core.domain.proactive.EntityFinder
import app.openscanner.core.model.findAllIn
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import kotlinx.serialization.Serializable

/** A phone number as printed, and the label printed with it when there was one. */
@Serializable
data class ContactPhone(val number: String, val label: PhoneLabel = PhoneLabel.OTHER)

@Serializable
enum class PhoneLabel { MOBILE, WORK, FAX, HOME, OTHER }

/**
 * What a business card says (M1 1.14-02, FR-CAP-021).
 *
 * Every field is a **suggestion** for the confirmation sheet, not a fact: the person corrects what OCR or the layout got
 * wrong before anything is handed to the Contacts app.
 */
@Serializable
data class ContactDraft(
    val name: String = "",
    val title: String = "",
    val company: String = "",
    val phones: List<ContactPhone> = emptyList(),
    val emails: List<String> = emptyList(),
    val websites: List<String> = emptyList(),
    val address: String = "",
) {
    val isEmpty: Boolean
        get() = name.isEmpty() && title.isEmpty() && company.isEmpty() && phones.isEmpty() &&
            emails.isEmpty() && websites.isEmpty() && address.isEmpty()

    /** This draft with whatever it lacks taken from [other]: the back of a card fills in what the front left out. */
    fun mergedWith(other: ContactDraft): ContactDraft = ContactDraft(
        name = name.ifEmpty { other.name },
        title = title.ifEmpty { other.title },
        company = company.ifEmpty { other.company },
        phones = (phones + other.phones).distinctBy { p -> p.number.filter { it.isDigit() } },
        emails = (emails + other.emails).distinct(),
        websites = (websites + other.websites).distinct(),
        address = address.ifEmpty { other.address },
    )
}

/**
 * Reads a business card's text into a [ContactDraft].
 *
 * ## Pattern first, layout second
 *
 * Phone numbers, e-mail addresses, web addresses and street addresses have a shape, so they are found by pattern and
 * their lines removed. What is left is words with no shape: the **name**, the **title** and the **company**. Those are
 * told apart by the two things a card's designer controls: the name is set larger than its neighbours, and the title is
 * the line directly under it (or one that reads like one). The company is the largest remaining line, or the one with a
 * company suffix.
 *
 * ## Phone numbers: a pattern, not a library
 *
 * The plan asks for the choice to be made against the size budget. A full number-parsing library (libphonenumber's
 * Android build is some 600 KB with its metadata) would validate and format numbers per region, which this feature does
 * not need: the number goes to the Contacts app as typed, and the person confirms it on the sheet first. A run of 7 to 15
 * digits with the usual separators is accepted, which is the E.164 length range. Formatting and region checks are left
 * until a feature needs them.
 */
object ContactExtractor {
    fun extract(page: OcrPageResult): ContactDraft = extract(page.lines)

    /** The e-mail addresses in plain [text], in the order they appear, each once (the same pattern the card reader uses). */
    fun emailsOf(text: String): List<String> = EMAIL.findAllIn(text).map { it.value.trimEnd('.', ',', ';') }.distinct().toList()

    /** The phone numbers in plain [text], each with the label printed beside it, once per number (the same rules the card reader uses). */
    fun phonesOf(text: String): List<ContactPhone> = phonesIn(text).distinctBy { digitsOf(it.number) }

    fun extract(lines: List<OcrLine>): ContactDraft {
        val rows = lines
            .filter { it.words.isNotEmpty() && it.bounds != null }
            .sortedBy { it.bounds!![1] }
            .map { Row(it.text.trim(), height(it)) }
            .filter { it.text.isNotEmpty() }

        val emails = LinkedHashSet<String>()
        val websites = LinkedHashSet<String>()
        val phones = ArrayList<ContactPhone>()
        val consumed = HashSet<Int>()
        // What is left of each line once its contact details are taken out (a name printed beside its e-mail address is still a name).
        val left = Array(rows.size) { rows[it].text }

        rows.forEachIndexed { i, row ->
            var rest = row.text
            val rowEmails = EMAIL.findAllIn(rest).map { it.value.trimEnd('.', ',', ';') }.toList()
            rest = EMAIL.replace(rest, " ")
            val rowSites = WEBSITE.findAllIn(rest).map { it.value.trimEnd('.', ',', ';') }.toList()
            rest = WEBSITE.replace(rest, " ")
            val rowPhones = phonesIn(rest)
            emails += rowEmails
            websites += rowSites
            phones += rowPhones
            // A line that was only contact details is not the name, the title or the company. The exception is what is left of a line
            // once its contact details are out, when that is a name beside its e-mail address, or a company beside its phone number.
            val hasContact = rowEmails.isNotEmpty() || rowSites.isNotEmpty() || rowPhones.isNotEmpty()
            val mostlyContact = hasContact && isMostlyContact(row.text)
            val cleaned = if (hasContact) withoutContact(row.text) else row.text
            // A street left over from an address line (`+44 20 7946 0958 Baker Street`) is not a name, and an address line is read by addressOf.
            val keepsName = mostlyContact && isNameLike(cleaned) && !hasStreetWord(cleaned)
            val keepsCompany = hasContact && COMPANY_SUFFIX.containsMatchIn(cleaned)
            if (keepsName || keepsCompany)
                left[i] = cleaned
            else if (mostlyContact && !isAddressLine(row.text))
                consumed += i
        }

        val address = addressOf(rows, consumed)
        val remaining = rows.withIndex().filter { it.index !in consumed }
            .map { IndexedValue(it.index, Row(left[it.index], it.value.height)) }
            .filter { it.value.text.isNotEmpty() }
        val name = pickName(remaining)
        val nameIndex = name?.index
        val title = pickTitle(remaining, nameIndex)
        val company = pickCompany(remaining, nameIndex, title?.index)

        return ContactDraft(
            name = name?.value?.text.orEmpty(),
            title = title?.value?.text.orEmpty(),
            company = company?.value?.text.orEmpty(),
            phones = phones.distinctBy { digitsOf(it.number) },
            emails = emails.toList(),
            websites = websites.toList(),
            address = address,
        )
    }

    private class Row(val text: String, val height: Float)

    private fun height(line: OcrLine): Float = line.words.map { w ->
        val box = w.bounds
        box[3] - box[1]
    }.average().toFloat()

    // ---- phones ----------------------------------------------------------------------------------------------------

    private fun phonesIn(text: String): List<ContactPhone> {
        val result = ArrayList<ContactPhone>()
        PHONE.findAllIn(text).forEach { match ->
            val shown = text.substring(match.range.first, phoneEnd(text, match)).trim()
            val digits = digitsOf(shown)
            if (digits.length !in MIN_DIGITS..MAX_DIGITS) return@forEach
            // A date or a postal code is not a number someone calls: dates have two separators of one kind and few digits.
            if (DATE.matches(shown)) return@forEach
            val before = text.substring(0, match.range.first).takeLast(LABEL_WINDOW)
            result += ContactPhone(shown.trimEnd('-', '.', ' '), labelOf(before))
        }
        return result
    }

    /** Where the phone number [match] of [text] ends: at its last digit, or before a house number that a street address begins with. */
    private fun phoneEnd(text: String, match: MatchResult): Int =
        EntityFinder.cutBeforeStreet(text, match.range.first, match.range.last + 1)

    /** The text with its phone numbers taken out; a number cut before a street address leaves the address in place. */
    private fun withoutPhones(text: String): String {
        val out = StringBuilder()
        var at = 0
        PHONE.findAllIn(text).forEach { match ->
            out.append(text, at, match.range.first).append(' ')
            at = phoneEnd(text, match)
        }
        return out.append(text, at, text.length).toString()
    }

    private fun labelOf(before: String): PhoneLabel {
        val text = before.lowercase()
        return when {
            FAX_WORDS.containsMatchIn(text) -> PhoneLabel.FAX
            MOBILE_WORDS.containsMatchIn(text) -> PhoneLabel.MOBILE
            HOME_WORDS.containsMatchIn(text) -> PhoneLabel.HOME
            WORK_WORDS.containsMatchIn(text) -> PhoneLabel.WORK
            else -> PhoneLabel.OTHER
        }
    }

    private fun digitsOf(text: String): String = text.filter { it.isDigit() }

    /** True when contact details are most of the line, so the line is not also a name or a title. */
    private fun isMostlyContact(text: String): Boolean {
        val stripped = text.replace(EMAIL, "").replace(WEBSITE, "").replace(PHONE, "").replace(LABELS, "")
        return stripped.count { it.isLetterOrDigit() } < text.count { it.isLetterOrDigit() } / 2
    }

    // ---- address ---------------------------------------------------------------------------------------------------

    /** The street address: the lines that carry a street word or a postal code, with their neighbours of the same block. */
    private fun addressOf(rows: List<Row>, consumed: MutableSet<Int>): String {
        val hits = rows.indices.filter { it !in consumed && isAddressLine(rows[it].text) }
        if (hits.isEmpty()) return ""
        val first = hits.first()
        val last = hits.last()
        // The line before the first hit belongs to the address when it is just a building or street number.
        val before = first - 1
        val joins = before >= 0 && before !in consumed && looksLikeAddressContinuation(rows[before].text)
        val from = if (joins) before else first
        val lines = (from..last).filter { it !in consumed }
        consumed += lines
        // A phone number on an address line is not part of the address.
        return lines.map { withoutPhones(rows[it].text).trim().trimEnd(',') }.filter { it.isNotEmpty() }.joinToString(", ")
    }

    private fun isAddressLine(text: String): Boolean {
        // The digits of a phone number are not a postal code (`98765` in `+91 98765 43210`), so the line is read without its numbers.
        val line = withoutPhones(text)
        return hasStreetWord(line) ||
            (POSTAL.containsMatchIn(line) && line.any { it.isLetter() }) ||
            (ADDRESS_WORDS.containsMatchIn(line) && line.any { it.isDigit() })
    }

    /** True when [text] has a street word. An honorific opening the line (`Dr. Jane Doe`) is not the street abbreviation `Dr.`. */
    private fun hasStreetWord(text: String): Boolean = STREET.containsMatchIn(text.replace(LEADING_HONORIFIC, " "))

    private fun looksLikeAddressContinuation(text: String): Boolean =
        text.any { it.isDigit() } && text.length < CONTINUATION_MAX && !PHONE.containsMatchIn(text)

    // ---- name, title, company --------------------------------------------------------------------------------------

    private fun pickName(rows: List<IndexedValue<Row>>): IndexedValue<Row>? {
        // A line that reads as a company is a company even when it is the largest one on the card.
        val named = rows.filter { isNameLike(it.value.text) }
        val candidates = named.filterNot { COMPANY_SUFFIX.containsMatchIn(it.value.text) }.ifEmpty { named }
        if (candidates.isEmpty()) return null
        // The largest line wins; among equals the one nearest the top (a name is above its title).
        val tallest = candidates.maxOf { it.value.height }
        val near = candidates.filter { it.value.height >= tallest * NAME_HEIGHT_SHARE }
        return near.first()
    }

    private fun pickTitle(rows: List<IndexedValue<Row>>, nameIndex: Int?): IndexedValue<Row>? {
        val worded = rows.filter { it.index != nameIndex && TITLE_WORDS.containsMatchIn(it.value.text) }
        worded.firstOrNull()?.let { return it }
        if (nameIndex == null) return null
        // Otherwise the line directly under the name, when it is not a company.
        return rows.firstOrNull { it.index == nameIndex + 1 && !COMPANY_SUFFIX.containsMatchIn(it.value.text) }
    }

    private fun pickCompany(rows: List<IndexedValue<Row>>, nameIndex: Int?, titleIndex: Int?): IndexedValue<Row>? {
        val others = rows.filter { it.index != nameIndex && it.index != titleIndex }
        others.firstOrNull { COMPANY_SUFFIX.containsMatchIn(it.value.text) }?.let { return it }
        return others.filter { it.value.text.any { c -> c.isLetter() } }.maxByOrNull { it.value.height }
    }

    /** The line with its contact details, their labels and the separators between them taken out. */
    private fun withoutContact(text: String): String = withoutPhones(text)
        .replace(EMAIL, " ").replace(WEBSITE, " ").replace(LABELS, " ")
        .replace(SEPARATORS, " ").replace(SPACES, " ").trim()

    private fun isNameLike(text: String): Boolean {
        if (text.any { it.isDigit() } || text.contains('@')) return false
        val words = text.split(' ').filter { it.isNotEmpty() }
        if (words.size !in 2..MAX_NAME_WORDS) return false
        // An honorific before the name (`Dr. Jane Doe`) is not what makes a line a title.
        val bare = words.filterNot { it.trimEnd('.').lowercase() in HONORIFICS }
        if (TITLE_WORDS.containsMatchIn(text) && bare.size > 2) return false
        // A script with no capitals (Arabic, Devanagari) has no lower-case letters to mark a word as lower case, so only those are refused.
        return words.all { word -> word.first().isLetter() && (!word.first().isLowerCase() || word.length <= 3) }
    }

    // ---- patterns --------------------------------------------------------------------------------------------------

    private const val MIN_DIGITS = 7
    private const val MAX_DIGITS = 15
    private const val LABEL_WINDOW = 12
    private const val CONTINUATION_MAX = 24
    private const val MAX_NAME_WORDS = 4
    private const val NAME_HEIGHT_SHARE = 0.9f

    private val HONORIFICS = setOf("dr", "prof")
    private val LEADING_HONORIFIC = Regex("""(?iu)^\s*(?:dr|prof)\.?\s+""")
    private val SEPARATORS = Regex("""[|•·;,]+""")
    private val SPACES = Regex("""\s+""")

    private val EMAIL = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9\-]+(?:\.[A-Za-z0-9\-]+)*\.[A-Za-z]{2,}""")
    private val WEBSITE = Regex(
        """(?iu)\b(?:https?://|www\.)[^\s,;]+|""" +
            """\b[a-z0-9][a-z0-9\-]*(?:\.[a-z0-9\-]+)*\.(?:com|org|net|io|co|in|uk|de|fr|""" +
            """info|biz|app|dev|ai|us|ca|au|eu|me|edu|gov)(?:/[^\s,;]*)?\b""",
    )
    /**
     * A phone number as it is written: a run of digits, or a plus and a country code, or a national prefix of up to eight digits (`07700`),
     * then at most four groups of up to eight digits,
     * each set off by a space, dot, dash or bracket. The groups stop at a word, so an extension (`ext 12`, `x12`) is not in the number.
     */
    private val PHONE = Regex("""(?<![\w@])(?:\+?\d{7,15}|(?:\+\(?\d{1,4}\)?|\(?\d{1,8}\)?)(?:[ \t .\-]+\(?\d{1,8}\)?){1,4})(?![\w@])""")
    private val DATE = Regex("""\d{1,4}[/.\-]\d{1,2}[/.\-]\d{1,4}""")
    private val LABELS = Regex(
        """(?iu)\b(?:tel|telephone|phone|ph|mob|mobile|cell|fax|office|direct|email|e-mail|web|www|m|t|f|p|e|w)""" +
            """\b[:.]?""",
    )
    private val FAX_WORDS = Regex("""\b(?:fax|f)[:.\s]*$""")
    private val MOBILE_WORDS = Regex("""\b(?:mob|mobile|cell|m)[:.\s]*$""")
    private val HOME_WORDS = Regex("""\b(?:home|res)[:.\s]*$""")
    private val WORK_WORDS = Regex("""\b(?:tel|telephone|phone|ph|office|direct|work|t|p|o)[:.\s]*$""")
    private val STREET = Regex(
        """(?iu)\b(?:street|st\.?|road|rd\.?|avenue|ave\.?|boulevard|blvd\.?|lane|ln\.?|drive|dr\.?|""" +
            """way|plaza|square|floor|suite|ste\.?|plot|sector|nagar|block|highway|hwy\.?)\b""",
    )
    private val ADDRESS_WORDS = Regex("""(?iu)\b(?:building|tower|park|estate|centre|center|campus)\b""")
    private val POSTAL = Regex("""\b(?:\d{5,6}(?:-\d{4})?|[A-Z]{1,2}\d[A-Z\d]?\s?\d[A-Z]{2})\b""")
    private val TITLE_WORDS = Regex(
        """(?iu)\b(?:manager|director|ceo|cto|cfo|coo|founder|co-founder|president|vice|vp|head|lead|engineer|""" +
            """developer|""" +
            """architect|consultant|analyst|designer|partner|principal|officer|executive|associate|attorney|lawyer|""" +
            """doctor|dr|professor|specialist|supervisor|chief|owner|proprietor|sales|marketing|advisor|adviser)\b""",
    )
    private val COMPANY_SUFFIX = Regex(
        """(?iu)\b(?:inc\.?|incorporated|ltd\.?|limited|llc|llp|gmbh|corp\.?|corporation|co\.?|company|pvt\.?|""" +
            """pty|plc|ag|""" +
            """sa|bv|technologies|solutions|systems|group|associates|partners|studio|labs|industries|enterprises|""" +
            """consulting|services)\b""",
    )
}
