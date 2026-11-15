// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.domain.extract.ContactDraft
import app.openscanner.core.domain.extract.PhoneLabel

/**
 * A business card as a vCard 3.0 file, for the share sheet (FR-SND-017).
 *
 * The card's fields are the ones the person confirmed on the contact sheet: the name, title and company; every number with its
 * label; every e-mail address and web address; the address. Each becomes the property a contacts app reads for it (`TEL` with its
 * `TYPE`, `EMAIL`, `URL`, `ADR`), and an empty field is left out rather than written blank.
 *
 * The name is split for `N` by a simple rule: the last word is the family name and the rest is the given name. `FN` keeps the
 * name as written, which is what a contacts app shows. The writer is pure, so the file is the same for the same card.
 */
internal object VCardWriter {
    /** The vCard text of [draft]. [note] goes in `NOTE`, when it is not blank. */
    fun write(draft: ContactDraft, note: String = ""): String {
        val lines = mutableListOf("BEGIN:VCARD", "VERSION:3.0")
        val (given, family) = splitName(draft.name)
        lines += "N:" + listOf(family, given, "", "", "").joinToString(";") { ContentLines.escape(it) }
        lines += "FN:" + ContentLines.escape(displayName(draft))
        if (draft.company.isNotBlank()) lines += "ORG:" + ContentLines.escape(draft.company)
        if (draft.title.isNotBlank()) lines += "TITLE:" + ContentLines.escape(draft.title)
        draft.phones.forEach { phone ->
            lines += "TEL;TYPE=" + phoneTypes(phone.label) + ":" + ContentLines.escape(phone.number)
        }
        draft.emails.forEach { address -> lines += "EMAIL;TYPE=WORK:" + ContentLines.escape(address) }
        draft.websites.forEach { site -> lines += "URL:" + ContentLines.escape(site) }
        // The address is one free-text field, which goes in the street: PO box, extended address, street, locality, region,
        // postal code and country are the seven fields of ADR, and the empty ones are kept so the street is the third.
        if (draft.address.isNotBlank()) lines += "ADR;TYPE=WORK:;;" + ContentLines.escape(draft.address) + ";;;;"
        if (note.isNotBlank()) lines += "NOTE:" + ContentLines.escape(note)
        lines += "END:VCARD"
        return ContentLines.crlf(lines)
    }

    /**
     * What FN shows as the card's name: the name, then the company, then the first number, e-mail address, website or address. FN is
     * required by vCard 3.0, so a card read as numbers only (no name, no company) still has a display name rather than an empty one.
     */
    internal fun displayName(draft: ContactDraft): String = listOf(draft.name, draft.company)
        .firstOrNull { it.isNotBlank() }
        ?: draft.phones.firstOrNull { it.number.isNotBlank() }?.number
        ?: draft.emails.firstOrNull { it.isNotBlank() }
        ?: draft.websites.firstOrNull { it.isNotBlank() }
        ?: draft.address

    /** The given name and the family name: the last word is the family name, and the rest is the given name. */
    internal fun splitName(name: String): Pair<String, String> {
        val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return "" to ""
        return words.dropLast(1).joinToString(" ") to words.last()
    }

    /** The `TYPE` values for a number's label, as the Contacts app reads them: a card's numbers are work numbers unless it says so. */
    private fun phoneTypes(label: PhoneLabel): String = when (label) {
        PhoneLabel.MOBILE -> "CELL"
        PhoneLabel.HOME -> "HOME"
        PhoneLabel.FAX -> "WORK,FAX"
        PhoneLabel.WORK, PhoneLabel.OTHER -> "WORK"
    }
}
