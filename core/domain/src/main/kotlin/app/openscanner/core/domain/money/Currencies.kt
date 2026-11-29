// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.findAllIn

/**
 * The currencies the money features know: how many minor digits each has, and how the symbols and codes a receipt prints are
 * read (FR-AI-008, FR-AI-012).
 *
 * The table is ISO 4217 for the currencies listed; a code it does not list is kept as written and given two minor digits, which
 * is what most currencies use, and [isKnown] says so, so a caller can warn rather than guess.
 */
object Currencies {
    private val minorDigits: Map<String, Int> = mapOf(
        "EUR" to 2, "USD" to 2, "GBP" to 2, "INR" to 2, "CHF" to 2, "AUD" to 2, "CAD" to 2, "NZD" to 2,
        "SEK" to 2, "NOK" to 2, "DKK" to 2, "PLN" to 2, "CZK" to 2, "HUF" to 2, "RON" to 2, "CNY" to 2,
        "SGD" to 2, "HKD" to 2, "ZAR" to 2, "AED" to 2, "SAR" to 2, "BRL" to 2, "MXN" to 2, "THB" to 2,
        "IDR" to 2, "TRY" to 2, "ILS" to 2, "PHP" to 2, "MYR" to 2, "TWD" to 2, "CLP" to 0, "ISK" to 0,
        "JPY" to 0, "KRW" to 0, "VND" to 0, "BHD" to 3, "KWD" to 3, "JOD" to 3, "OMR" to 3,
        "TND" to 3, "IQD" to 3,
        // ISO 4217 zero-digit currencies that shops in Africa, South America and the Pacific print. Without them the amounts are
        // read with two minor digits, so a total in these currencies is a hundred times wrong.
        "XAF" to 0, "XOF" to 0, "XPF" to 0, "UGX" to 0, "RWF" to 0, "KMF" to 0, "GNF" to 0, "DJF" to 0, "PYG" to 0,
        "BIF" to 0, "VUV" to 0,
    )

    /** A symbol that names one currency without doubt. `$`, `¥` and `kr` name several, so they are not here. */
    private val unambiguousSymbols: Map<String, String> = mapOf(
        "€" to "EUR",
        "£" to "GBP",
        "₹" to "INR",
        "₩" to "KRW",
        "₺" to "TRY",
        "₱" to "PHP",
        "zł" to "PLN",
        "Kč" to "CZK",
        "₪" to "ILS",
        "₫" to "VND",
        "R$" to "BRL",
    )

    /** A symbol that names a currency only with the country known; read as a hint, not as the answer. */
    private val ambiguousSymbols: Map<String, String> = mapOf(
        "$" to "USD",
        "¥" to "JPY",
        "A$" to "AUD",
        "C$" to "CAD",
        "NZ$" to "NZD",
        "HK$" to "HKD",
        "S$" to "SGD",
        "Fr." to "CHF",
        "Rs." to "INR",
    )

    /** Every ISO code this table recognises, upper case. */
    val codes: Set<String> get() = minorDigits.keys

    /** The ISO codes this table recognises as written, upper case. */
    fun isKnown(code: String): Boolean = minorDigits.containsKey(code.uppercase())

    /** The minor digits of [code]: 0 for yen, 2 for euro, 3 for the dinars. Two for a code the table does not list. */
    fun minorDigits(code: String): Int = minorDigits[code.uppercase()] ?: DEFAULT_MINOR_DIGITS

    /**
     * The ISO code a symbol or code in [text] names, with its confidence: 0.9 for a code written out or an unambiguous symbol, 0.5
     * for an ambiguous symbol, null when nothing in the text names a currency.
     */
    fun detect(text: String): Detected? {
        ISO_CODE.findAllIn(text).forEach { match ->
            val code = match.value
            if (minorDigits.containsKey(code)) return Detected(code, CONFIDENT, code)
        }
        unambiguousSymbols.forEach { (symbol, code) ->
            if (text.contains(symbol)) return Detected(code, CONFIDENT, symbol)
        }
        ambiguousSymbols.entries.sortedByDescending { it.key.length }.forEach { (symbol, code) ->
            if (text.contains(symbol) && (symbol != FRANC_SYMBOL || FRANC_BEFORE_AMOUNT.containsMatchIn(text))) {
                return Detected(code, UNSURE, symbol)
            }
        }
        // `Rs` with no point, or in capitals (`Rs 250`, `RS.250`), names the rupee only when an amount follows it, as `Fr.` does.
        RUPEE_BEFORE_AMOUNT.find(text)?.let { match -> return Detected(RUPEE_CODE, UNSURE, match.groupValues[1]) }
        return null
    }

    /** A currency found in text: its code, how sure the reading is, and the text it was read from, exactly as written. */
    data class Detected(val code: String, val confidence: Float, val literal: String)

    /** The confidence of a currency read from an explicit code or an unambiguous symbol. */
    const val CONFIDENT: Float = 0.9f

    /** The confidence of a currency read from an ambiguous symbol such as `$`. */
    const val UNSURE: Float = 0.5f

    private const val DEFAULT_MINOR_DIGITS: Int = 2

    /**
     * `Fr.` is also the abbreviation of Friday, which a German receipt prints in its date (`Fr. 12.10.2026`), so it names francs only
     * when an amount follows it. The lookahead keeps a date's last group from counting as one.
     */
    private const val FRANC_SYMBOL: String = "Fr."
    private val FRANC_BEFORE_AMOUNT = Regex("""Fr\.\s?\d{1,3}(?:[.,' ]\d{3})*[.,]\d{2}(?![\d.,])""")

    private const val RUPEE_CODE: String = "INR"
    private val RUPEE_BEFORE_AMOUNT = Regex("""(?<![A-Za-z])(Rs|RS)\.?\s?(?=\d)""")

    private val ISO_CODE = Regex("""(?<![A-Za-z])[A-Z]{3}(?![A-Za-z])""")
}
