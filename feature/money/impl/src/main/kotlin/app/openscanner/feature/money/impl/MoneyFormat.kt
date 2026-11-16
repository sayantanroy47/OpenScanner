// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.domain.money.Currencies
import app.openscanner.core.domain.money.MoneyParser
import app.openscanner.core.domain.money.ReportRange
import java.math.BigDecimal
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.time.format.ResolverStyle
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

    /**
     * A date the person typed in the form the locale writes it, `4 Mar 2026` or `04.03.2026`, in its medium or short style, with a
     * two-digit or a four-digit year; the ISO form is accepted too. Null when no form reads as a real date. A short numeric date is
     * read in the locale's order, so `03/04/2026` is 4 March in the United States and 3 April in the United Kingdom (A12c-212).
     */
    fun parseDate(text: String, locale: Locale): LocalDate? {
        val trimmed = text.trim()
        val medium = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.MEDIUM, null, IsoChronology.INSTANCE, locale)
        val short = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, IsoChronology.INSTANCE, locale)
        // STRICT, so a day the month does not have (31 February) is refused rather than moved to the month's last day.
        val patterns = listOf(medium.withYear("uuuu"), short.withYear("uuuu"), short.withYear("uu"))
        return patterns.firstNotNullOfOrNull { pattern ->
            runCatching { LocalDate.parse(trimmed, DateTimeFormatter.ofPattern(pattern, locale).withResolverStyle(ResolverStyle.STRICT)) }
                .getOrNull()
        } ?: parseDate(trimmed)
    }

    /** [pattern] with its year written as [year] (`uuuu` or `uu`), so it parses the year as a number rather than as an era. */
    private fun String.withYear(year: String): String = replace(Regex("y+"), year)

    /** [date] as the locale writes it in a form, such as `4 Mar 2026` in English or `04.03.2026` in German (A12c-212). */
    fun dateText(date: LocalDate, locale: Locale): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)

    /** A currency code the person typed, in capitals, or null when it is not three letters. */
    fun parseCurrency(text: String): String? = text.trim().uppercase(Locale.ROOT).takeIf { it.matches(CODE) }

    /**
     * The minor units as the text a field shows, with the locale's decimal mark: `1250` in EUR is `12.50` in English and `12,50` in German.
     * [parse] reads either mark back.
     */
    fun editable(minor: Long, currency: String, locale: Locale): String {
        val mark = DecimalFormatSymbols.getInstance(locale).decimalSeparator
        return BigDecimal.valueOf(minor, Currencies.minorDigits(currency)).toPlainString().replace('.', mark)
    }

    private val CODE = Regex("""[A-Z]{3}""")
}
