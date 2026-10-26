// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.barcode

/**
 * What a barcode's text *means* (FR-CAP-019, M1 1.7-08).
 *
 * A QR code is only a string, and most of the strings people scan have a convention behind them: a web address, the
 * `WIFI:` network format, a vCard, an `mailto:`. The result sheet offers what suits each - open the page, join the
 * network, add the contact - so the sheet needs the string already taken apart. Nothing here acts: this is a value, and
 * what to do with it is the screen's decision, after the person confirms.
 *
 * Three rules shape the parser, and they are the reason it is not a few regular expressions:
 *
 * - **Only a web address is ever "opened".** A scanned `javascript:` or `intent:` string is a very good phishing
 *   vector, so every scheme but `http` and `https` is shown as text, however official it looks.
 * - **Money is shown, never acted on.** A payment request ([Payment]) is displayed with its destination, because the
 *   one thing a scanner must not do is move money on a glance.
 * - **A malformed payload is text, not an error.** A QR code with a broken `WIFI:` string is still a string the person
 *   may want to copy; the parser falls back to [Text] rather than returning nothing.
 */
sealed interface BarcodeContent {
    /** The text as it was read. */
    val raw: String

    /** A web address the person can open, after being shown where it goes. */
    data class Url(override val raw: String, val url: String) : BarcodeContent {
        /**
         * The host, for the confirmation: the part of the address a person should check before going there. The
         * authority is cut at its last `@`, because everything before it is user information: in
         * `https://paypal.com@evil.example/` the page is on `evil.example`, not on PayPal.
         */
        val host: String
            get() = url.substringAfter("://")
                .substringBefore('/')
                .substringBefore('?')
                .substringBefore('#')
                .substringAfterLast('@')
    }

    /** A Wi-Fi network in the `WIFI:` format that phones' own QR codes use. */
    data class WiFi(
        override val raw: String,
        val ssid: String,
        val password: String?,
        val security: WifiSecurity,
        val hidden: Boolean,
    ) : BarcodeContent

    /** A contact card, from a vCard or the shorter MECARD format. */
    data class Contact(
        override val raw: String,
        val name: String?,
        val organisation: String?,
        val title: String?,
        val phones: List<String>,
        val emails: List<String>,
        val urls: List<String>,
        val address: String?,
        val note: String?,
    ) : BarcodeContent

    data class Email(override val raw: String, val address: String, val subject: String?, val body: String?) :
        BarcodeContent

    data class Phone(override val raw: String, val number: String) : BarcodeContent

    data class Sms(override val raw: String, val number: String, val body: String?) : BarcodeContent

    /** A place, as decimal degrees. */
    data class Geo(override val raw: String, val latitude: Double, val longitude: Double, val label: String?) :
        BarcodeContent

    /** A calendar event; the times are kept as the text the code held, because their zone rules are the calendar's. */
    data class CalendarEvent(
        override val raw: String,
        val summary: String?,
        val start: String?,
        val end: String?,
        val location: String?,
        val description: String?,
    ) : BarcodeContent

    /** A payment request. Shown with its destination and never acted on. */
    data class Payment(override val raw: String, val scheme: String, val destination: String) : BarcodeContent

    /** A product number on a retail barcode. */
    data class Product(override val raw: String, val code: String, val symbology: Symbology) : BarcodeContent

    /** Anything else, which the person can copy or share. */
    data class Text(override val raw: String) : BarcodeContent
}

/** The security of a Wi-Fi network as the `WIFI:` format names it. */
enum class WifiSecurity {
    OPEN,
    WEP,
    WPA,
    WPA3,
}

/** Takes a barcode's text apart (see [BarcodeContent]). */
object BarcodeContentParser {
    /** The longest text this parser reads; past it the text is shown as it is, as nothing sensible is that long. */
    private const val MAX_LENGTH = 8192

    private val PAYMENT_SCHEMES = setOf(
        "bitcoin", "bitcoincash", "litecoin", "ethereum", "monero", "dogecoin", "ripple", "stellar", "solana",
        "upi", "paypal", "venmo", "cashapp", "zelle", "wise", "lightning", "lnurl", "alipay", "weixin",
    )

    fun parse(text: String, symbology: Symbology = Symbology.OTHER): BarcodeContent {
        val raw = text
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LENGTH) return BarcodeContent.Text(raw)
        val lower = trimmed.lowercase()
        return runCatching { parseKnown(raw, trimmed, lower, symbology) }.getOrNull() ?: BarcodeContent.Text(raw)
    }

    private fun parseKnown(raw: String, text: String, lower: String, symbology: Symbology): BarcodeContent? = when {
        lower.startsWith("wifi:") -> {
            wifi(raw, text.substring(WIFI_PREFIX.length))
        }

        lower.startsWith("begin:vcard") -> {
            vcard(raw, text)
        }

        lower.startsWith("mecard:") -> {
            mecard(raw, text.substring(MECARD_PREFIX.length))
        }

        lower.startsWith("begin:vcalendar") || lower.startsWith("begin:vevent") -> {
            event(raw, text)
        }

        lower.startsWith("mailto:") -> {
            mailto(raw, text.substring(MAILTO_PREFIX.length))
        }

        lower.startsWith("matmsg:") -> {
            matmsg(raw, text.substring(MATMSG_PREFIX.length))
        }

        lower.startsWith("tel:") -> {
            phone(raw, text.substring(TEL_PREFIX.length))
        }

        SMS_PREFIXES.any { lower.startsWith(it) } -> {
            sms(raw, text.substringAfter(':'))
        }

        lower.startsWith("geo:") -> {
            geo(raw, text.substring(GEO_PREFIX.length))
        }

        isWebAddress(text) -> {
            BarcodeContent.Url(raw, text)
        }

        isPayment(text, lower) -> {
            payment(raw, text)
        }

        symbology.isRetail && text.all { it.isDigit() } -> {
            BarcodeContent.Product(raw, text, symbology)
        }

        else -> {
            null
        }
    }

    // ---- web addresses and payments

    /** True for `http://host...` and `https://host...` with no whitespace or control characters in it. */
    fun isWebAddress(text: String): Boolean {
        val lower = text.lowercase()
        if (!(lower.startsWith("http://") || lower.startsWith("https://"))) return false
        if (text.any { it.isWhitespace() || it.isISOControl() }) return false
        val host = text.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
        return host.isNotEmpty() && !host.startsWith(".") && host.any { it.isLetterOrDigit() }
    }

    private fun isPayment(text: String, lower: String): Boolean {
        val scheme = lower.substringBefore(':', missingDelimiterValue = "")
        if (scheme in PAYMENT_SCHEMES && text.contains(':')) return true
        // The European credit-transfer QR (EPC): a fixed first line, then one field per line.
        return text.startsWith("BCD\n") || text.startsWith("BCD\r\n")
    }

    private fun payment(raw: String, text: String): BarcodeContent {
        if (text.startsWith("BCD")) {
            val lines = text.lines()
            val name = lines.getOrNull(EPC_NAME_LINE).orEmpty()
            val iban = lines.getOrNull(EPC_IBAN_LINE).orEmpty()
            val destination = listOf(name, iban).filter { it.isNotBlank() }.joinToString(" - ")
            return BarcodeContent.Payment(raw, "sepa", destination)
        }
        val scheme = text.substringBefore(':').lowercase()
        val rest = text.substringAfter(':').removePrefix("//")
        return BarcodeContent.Payment(raw, scheme, percentDecode(rest.substringBefore('?')))
    }

    // ---- Wi-Fi

    private fun wifi(raw: String, body: String): BarcodeContent? {
        val fields = splitEscaped(body, ';')
        fun field(key: String): String? =
            fields.firstOrNull { it.startsWith("$key:", ignoreCase = true) }?.substring(key.length + 1)?.let(::unescape)
        val ssid = field("S")?.takeIf { it.isNotEmpty() } ?: return null
        val security = when (field("T")?.uppercase()) {
            "WEP" -> WifiSecurity.WEP
            "WPA3", "SAE" -> WifiSecurity.WPA3
            "NOPASS", "", null -> WifiSecurity.OPEN
            else -> WifiSecurity.WPA
        }
        val password = field("P")?.takeIf { it.isNotEmpty() && security != WifiSecurity.OPEN }
        val hidden = field("H")?.equals("true", ignoreCase = true) == true
        return BarcodeContent.WiFi(raw, ssid, password, security, hidden)
    }

    // ---- contacts

    private fun vcard(raw: String, text: String): BarcodeContent? {
        // A vCard folds a long line by continuing it on the next line after a space or tab.
        val unfolded = text.replace("\r\n", "\n").replace(Regex("\n[ \t]"), "").lines()
        var name: String? = null
        var formatted: String? = null
        var organisation: String? = null
        var title: String? = null
        var address: String? = null
        var note: String? = null
        val phones = mutableListOf<String>()
        val emails = mutableListOf<String>()
        val urls = mutableListOf<String>()
        for (line in unfolded) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val property = line.substring(0, colon).substringBefore(';').uppercase().substringAfterLast('.')
            val value = unescapeVcard(line.substring(colon + 1))
            when (property) {
                "FN" -> {
                    formatted = value.takeIf { it.isNotBlank() }
                }

                "N" -> {
                    name = value.split(';').let { parts ->
                        // N is Family;Given;Additional;Prefix;Suffix; people read it as "Given Family".
                        listOf(parts.getOrNull(1), parts.getOrNull(0))
                            .filterNot { it.isNullOrBlank() }
                            .joinToString(" ")
                    }.takeIf { it.isNotBlank() }
                }

                "ORG" -> {
                    organisation = value.replace(';', ' ').trim().takeIf { it.isNotEmpty() }
                }

                "TITLE" -> {
                    title = value.takeIf { it.isNotBlank() }
                }

                "TEL" -> {
                    value.takeIf { it.isNotBlank() }?.let(phones::add)
                }

                "EMAIL" -> {
                    value.takeIf { it.isNotBlank() }?.let(emails::add)
                }

                "URL" -> {
                    value.takeIf { it.isNotBlank() }?.let(urls::add)
                }

                "ADR" -> {
                    address =
                        value.split(';').filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotEmpty() }
                }

                "NOTE" -> {
                    note = value.takeIf { it.isNotBlank() }
                }
            }
        }
        val display = formatted ?: name
        if (display == null && phones.isEmpty() && emails.isEmpty() && organisation == null) return null
        return BarcodeContent.Contact(raw, display, organisation, title, phones, emails, urls, address, note)
    }

    private fun mecard(raw: String, body: String): BarcodeContent? {
        val fields = splitEscaped(body, ';')
        fun all(key: String) = fields.filter { it.startsWith("$key:", ignoreCase = true) }
            .map { unescape(it.substring(key.length + 1)) }
            .filter { it.isNotBlank() }
        // MECARD writes the name as "Family,Given".
        val name = all("N").firstOrNull()?.split(',')?.map { it.trim() }?.reversed()?.filter { it.isNotEmpty() }
            ?.joinToString(" ")?.takeIf { it.isNotEmpty() }
        val phones = all("TEL")
        val emails = all("EMAIL")
        if (name == null && phones.isEmpty() && emails.isEmpty()) return null
        return BarcodeContent.Contact(
            raw = raw,
            name = name,
            organisation = all("ORG").firstOrNull(),
            title = null,
            phones = phones,
            emails = emails,
            urls = all("URL"),
            address = all("ADR").firstOrNull(),
            note = all("NOTE").firstOrNull(),
        )
    }

    // ---- calendar

    private fun event(raw: String, text: String): BarcodeContent? {
        val lines = text.replace("\r\n", "\n").replace(Regex("\n[ \t]"), "").lines()
        fun property(name: String): String? = lines.firstOrNull {
            it.uppercase().startsWith("$name:") || it.uppercase().startsWith("$name;")
        }?.substringAfter(':')?.let(::unescapeVcard)?.takeIf { it.isNotBlank() }
        val summary = property("SUMMARY")
        val start = property("DTSTART")
        if (summary == null && start == null) return null
        return BarcodeContent.CalendarEvent(
            raw = raw,
            summary = summary,
            start = start,
            end = property("DTEND"),
            location = property("LOCATION"),
            description = property("DESCRIPTION"),
        )
    }

    // ---- mail, phone, text message, place

    private fun mailto(raw: String, rest: String): BarcodeContent? {
        val address = percentDecode(rest.substringBefore('?')).trim()
        if (!looksLikeEmail(address)) return null
        val query = queryOf(rest.substringAfter('?', ""))
        return BarcodeContent.Email(raw, address, query["subject"], query["body"])
    }

    private fun matmsg(raw: String, body: String): BarcodeContent? {
        val fields = splitEscaped(body, ';')
        fun field(key: String) = fields.firstOrNull { it.startsWith("$key:", ignoreCase = true) }
            ?.substring(key.length + 1)?.let(::unescape)?.takeIf { it.isNotBlank() }
        val address = field("TO")?.takeIf(::looksLikeEmail) ?: return null
        return BarcodeContent.Email(raw, address, field("SUB"), field("BODY"))
    }

    private fun phone(raw: String, number: String): BarcodeContent? {
        val cleaned = percentDecode(number).trim()
        return if (cleaned.isNotEmpty() && cleaned.all { it.isDigit() || it in PHONE_CHARS }) {
            BarcodeContent.Phone(raw, cleaned)
        } else {
            null
        }
    }

    private fun sms(raw: String, rest: String): BarcodeContent? {
        // `sms:+4915...?body=Hi` and `SMSTO:+4915...:Hi` are both in use.
        val number: String
        val body: String?
        if (rest.contains('?')) {
            number = rest.substringBefore('?')
            body = queryOf(rest.substringAfter('?'))["body"]
        } else {
            number = rest.substringBefore(':')
            body = rest.substringAfter(':', "").takeIf { it.isNotEmpty() }
        }
        val cleaned = percentDecode(number).trim()
        if (cleaned.isEmpty() || !cleaned.all { it.isDigit() || it in PHONE_CHARS || it == ',' }) return null
        return BarcodeContent.Sms(raw, cleaned, body)
    }

    private fun geo(raw: String, rest: String): BarcodeContent? {
        val coordinates = rest.substringBefore('?').substringBefore(';').split(',')
        val latitude = coordinates.getOrNull(0)?.trim()?.toDoubleOrNull() ?: return null
        val longitude = coordinates.getOrNull(1)?.trim()?.toDoubleOrNull() ?: return null
        if (latitude !in -MAX_LATITUDE..MAX_LATITUDE || longitude !in -MAX_LONGITUDE..MAX_LONGITUDE) return null
        return BarcodeContent.Geo(raw, latitude, longitude, queryOf(rest.substringAfter('?', ""))["q"])
    }

    // ---- small helpers

    private fun looksLikeEmail(text: String): Boolean {
        val at = text.indexOf('@')
        return at > 0 && at == text.lastIndexOf('@') && text.length > at + 3 && text.none { it.isWhitespace() } &&
            text.substring(at + 1).contains('.')
    }

    private fun queryOf(query: String): Map<String, String> = query.split('&').filter { it.contains('=') }.associate {
        it.substringBefore('=').lowercase() to percentDecode(it.substringAfter('='), plusIsSpace = true)
    }

    /** Splits on [separator] unless it is escaped by a backslash; the escapes stay in place for [unescape]. */
    private fun splitEscaped(text: String, separator: Char): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var index = 0
        while (index < text.length) {
            val c = text[index]
            when {
                c == '\\' && index + 1 < text.length -> {
                    current.append(c).append(text[index + 1])
                    index++
                }

                c == separator -> {
                    parts += current.toString()
                    current.clear()
                }

                else -> {
                    current.append(c)
                }
            }
            index++
        }
        if (current.isNotEmpty()) parts += current.toString()
        return parts.filter { it.isNotEmpty() }
    }

    /** Removes the backslash from `\;`, `\:`, `\,`, `\"` and `\\`. */
    private fun unescape(text: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < text.length) {
            val c = text[index]
            if (c == '\\' && index + 1 < text.length) {
                out.append(text[index + 1])
                index++
            } else {
                out.append(c)
            }
            index++
        }
        return out.toString()
    }

    /** vCard escapes: `\n` is a line break, and `\,` `\;` `\\` are the characters themselves. */
    private fun unescapeVcard(text: String): String =
        text.replace("\\n", "\n").replace("\\N", "\n").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\")

    /**
     * `%41` to `A`; a malformed escape is left as it is. In a query string (`?subject=a+b`) a `+` is a space, but in a
     * telephone number (`+49 30 ...`) it is the country prefix, so the caller says which it is reading.
     */
    fun percentDecode(text: String, plusIsSpace: Boolean = false): String {
        val bytes = java.io.ByteArrayOutputStream()
        var index = 0
        while (index < text.length) {
            val c = text[index]
            if (c == '%' && index + 2 < text.length) {
                val value = text.substring(index + 1, index + 3).toIntOrNull(HEX_RADIX)
                if (value != null) {
                    bytes.write(value)
                    index += 3
                    continue
                }
            }
            if (c == '+' && plusIsSpace) {
                bytes.write(' '.code)
                index++
                continue
            }
            // Encode whole code points: a character outside the Basic Multilingual Plane is a surrogate pair, and
            // encoding either half alone turns it into '?'.
            val codePoint = text.codePointAt(index)
            bytes.write(String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8))
            index += Character.charCount(codePoint)
        }
        return bytes.toString(Charsets.UTF_8)
    }

    private val SMS_PREFIXES = listOf("sms:", "smsto:", "mms:", "mmsto:")
    private const val WIFI_PREFIX = "WIFI:"
    private const val MECARD_PREFIX = "MECARD:"
    private const val MAILTO_PREFIX = "mailto:"
    private const val MATMSG_PREFIX = "MATMSG:"
    private const val TEL_PREFIX = "tel:"
    private const val GEO_PREFIX = "geo:"
    private const val PHONE_CHARS = "+-().* #"
    private const val EPC_NAME_LINE = 5
    private const val EPC_IBAN_LINE = 6
    private const val HEX_RADIX = 16
    private const val MAX_LATITUDE = 90.0
    private const val MAX_LONGITUDE = 180.0
}
