// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.domain.money.Currencies
import app.openscanner.core.domain.money.MoneyParser
import app.openscanner.core.domain.money.ReportRange
import java.math.BigDecimal
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.util.Currency
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** The periods the ledger and the report choose between. The names are the segmented control's labels. */
enum class MoneyPeriod {
    THIS_MONTH,
    LAST_THREE_MONTHS,
    THIS_YEAR,
    ;

    /** The range of dates this period covers, counted from [today]. */
    fun range(today: LocalDate): ReportRange = when (this) {
        THIS_MONTH -> ReportRange.ofMonth(YearMonth.from(today))
        LAST_THREE_MONTHS -> ReportRange(
            from = YearMonth.from(today).minusMonths(2).atDay(1),
            to = YearMonth.from(today).atEndOfMonth(),
        )
        THIS_YEAR -> ReportRange(from = LocalDate.of(today.year, 1, 1), to = LocalDate.of(today.year, 12, 31))
    }
}

/** How money is written on the screen: in the person's locale, with the currency's own symbol and digits. */
object MoneyFormat {
    /**
     * The currency formats already built, one per locale and code. Building one is the cost a list of ledger rows would pay on every
     * composition. A format is not thread-safe, so each is used under its own lock.
     */
    private val formats = ConcurrentHashMap<Pair<Locale, String>, NumberFormat>()

    /** [minor] in [currency] as the locale writes it, such as `€12.50` or `¥1,250`. Falls back to the code when the code is unknown. */
    fun display(minor: Long, currency: String, locale: Locale): String {
        val code = currency.uppercase(Locale.ROOT)
        val digits = Currencies.minorDigits(currency)
        val value = BigDecimal.valueOf(minor, digits)
        return runCatching {
            val format = formats.getOrPut(locale to code) {
                NumberFormat.getCurrencyInstance(locale).apply { this.currency = Currency.getInstance(code) }
            }
            synchronized(format) { format.format(value) }
        }.getOrElse { "$code ${value.toPlainString()}" }
    }

    /** The amount the person typed, in minor units of [currency], or null when it is not an amount of that currency. */
    fun parse(text: String, currency: String): Long? = MoneyParser.parseWhole(text, Currencies.minorDigits(currency))

    /** An ISO `yyyy-MM-dd` date the person typed, or null when it is not a real date. */
    fun parseDate(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()

    /** A currency code the person typed, in capitals, or null when it is not three letters. */
    fun parseCurrency(text: String): String? = text.trim().uppercase(Locale.ROOT).takeIf { it.matches(CODE) }

    /** The minor units as the text a field shows: `1250` in EUR is `12.50`. */
    fun editable(minor: Long, currency: String): String = BigDecimal.valueOf(minor, Currencies.minorDigits(currency)).toPlainString()

    private val CODE = Regex("""[A-Z]{3}""")
}
