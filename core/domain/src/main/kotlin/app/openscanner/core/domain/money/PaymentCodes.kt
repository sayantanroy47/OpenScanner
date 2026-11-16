// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadCheck
import app.openscanner.core.model.ReadText
import java.math.BigDecimal
import java.math.RoundingMode
import java.net.URLDecoder

/**
 * Reads the payment codes a bill or a receipt prints as a QR code: UPI (India), EPC (SEPA credit transfer) and the Swiss QR-bill
 * (FR-AI-009). Each one is a text payload with a fixed layout, and each is read as ground truth: its values are exact, so they
 * override what the recogniser guessed from the printed text.
 *
 * A code that does not match its layout, or whose IBAN or address does not validate, is refused (`null`), not guessed at.
 */
object PaymentCodes {
    /** The payment read from [payload], or null when the text is not a payment code this app knows, or is malformed. */
    fun read(payload: String): FinancialRead? {
        val text = payload.trim('\uFEFF', ' ', '\t', '\r', '\n')
        return when {
            text.startsWith("upi://", ignoreCase = true) -> upi(text)

            text.startsWith("BCD\n") || text.startsWith("BCD\r\n") -> epc(text)

            text.startsWith("SPC\n") || text.startsWith("SPC\r\n") -> swissQrBill(text)

            // A signed JWS token is the QR of an Indian GST e-invoice (M2 6.2-06). Its signature is not checked; see GstInvoiceQr.
            text.startsWith("eyJ") -> GstInvoiceQr.read(text)

            else -> null
        }
    }

    // ------------------------------------------------------------------ UPI

    /**
     * `upi://pay?pa=<payee VPA>&pn=<payee name>&am=<amount>&cu=INR&tr=<reference>&tn=<note>`. The address is required and must have
     * an `@`; the amount, when present, is a decimal number with a point, and the currency defaults to INR.
     */
    private fun upi(uri: String): FinancialRead? {
        val afterScheme = uri.substringAfter("://")
        if (!afterScheme.substringBefore('?').equals("pay", ignoreCase = true)) return null
        val query = afterScheme.substringAfter('?', missingDelimiterValue = "")
        val params = HashMap<String, String>()
        query.split('&').forEach { part ->
            val key = part.substringBefore('=')
            if (key.isNotEmpty() && !params.containsKey(key)) {
                params[key] = decode(part.substringAfter('=', "")) ?: return null
            }
        }
        val payee = params["pa"]?.trim()?.takeIf { isVirtualPaymentAddress(it) } ?: return null
        val currency = (params["cu"]?.takeIf { it.isNotBlank() } ?: "INR").uppercase()
        val digits = Currencies.minorDigits(currency)
        val amount = params["am"]?.takeIf { it.isNotBlank() }?.let { value ->
            decimalMinor(value, digits) ?: return null
        }
        val name = params["pn"]?.trim()?.takeIf { it.isNotEmpty() }
        val reference = (params["tr"] ?: params["tn"])?.trim()?.takeIf { it.isNotEmpty() }
        return FinancialRead(
            source = FinancialSource.UPI,
            vendor = name?.let { certain(it) },
            payeeAccount = certain(payee),
            currency = certain(currency),
            total = amount?.let { ReadAmount(minor = it, confidence = CERTAIN, literal = params["am"].orEmpty()) },
            number = reference?.let { certain(it) },
            checks = listOf(ReadCheck(CheckRule.REQUIRED_FIELD, true, detail = "payee")),
        )
    }

    /** A UPI virtual payment address: a handle, an `@`, and a provider name, with no spaces. */
    private fun isVirtualPaymentAddress(value: String): Boolean {
        val handle = value.substringBefore('@', missingDelimiterValue = "")
        val provider = value.substringAfter('@', missingDelimiterValue = "")
        return handle.isNotEmpty() && provider.isNotEmpty() && !value.any { it.isWhitespace() }
    }

    // ------------------------------------------------------------------ EPC (SEPA)

    /**
     * The EPC069-12 layout, one value per line: `BCD`, the version (`001` or `002`), the character set (`1`, UTF-8), `SCT`, the BIC
     * (optional in version 2), the beneficiary's name, its IBAN, `EUR` and the amount, the purpose, the structured and the
     * unstructured remittance information, and the beneficiary's note.
     *
     * The character set is any of the eight the standard numbers (1 is UTF-8, 2 to 8 are ISO 8859 sets); the scanner has already
     * decoded the text, so the number only has to be one of them. The elements after the last one that holds a value are left
     * out of the code altogether, so a code may end at the IBAN or the amount; the ones it leaves out are read as empty.
     */
    private fun epc(text: String): FinancialRead? {
        val lines = text.split('\n').map { it.trimEnd('\r') }
        if (lines.size < EPC_MIN_LINES) return null
        if (lines[0] != "BCD" || lines[1] !in setOf("001", "002") || lines[2] !in EPC_CHARSETS || lines[3] != "SCT") return null
        val name = lines[5].trim().takeIf { it.isNotEmpty() } ?: return null
        val iban = Iban.normalize(lines[6])
        if (!Iban.isValid(iban)) return null
        val amountLine = lines.getOrElse(7) { "" }.trim()
        val amount = if (amountLine.isEmpty()) {
            null
        } else {
            if (!amountLine.startsWith("EUR")) return null
            decimalMinor(amountLine.removePrefix("EUR"), Currencies.minorDigits("EUR")) ?: return null
        }
        val structured = lines.getOrElse(9) { "" }.trim().takeIf { it.isNotEmpty() }
        val unstructured = lines.getOrElse(10) { "" }.trim().takeIf { it.isNotEmpty() }
        return FinancialRead(
            source = FinancialSource.EPC,
            vendor = certain(name),
            payeeAccount = certain(iban),
            currency = certain("EUR"),
            total = amount?.let { ReadAmount(minor = it, confidence = CERTAIN, literal = amountLine) },
            number = (structured ?: unstructured)?.let { certain(it) },
            checks = listOf(ReadCheck(CheckRule.REQUIRED_FIELD, true, detail = "payee")),
        )
    }

    /** `BCD` to the IBAN: the elements every EPC code must carry. */
    private const val EPC_MIN_LINES: Int = 7
    private val EPC_CHARSETS: Set<String> = setOf("1", "2", "3", "4", "5", "6", "7", "8")

    // ------------------------------------------------------------------ Swiss QR-bill

    /**
     * The Swiss QR-bill (SPC) layout. Line 1 is `SPC`, line 2 the version `0200`, line 3 the coding `1`, line 4 the IBAN (CH or LI).
     * Lines 5 to 11 are the creditor (type, name, two address lines, postal code, town, country), lines 12 to 18 the ultimate
     * creditor (empty in most bills), line 19 the amount, line 20 the currency (CHF or EUR), lines 21 to 27 the debtor, line 28 the
     * reference type, line 29 the reference, line 30 the unstructured message and line 31 `EPD`.
     */
    private fun swissQrBill(text: String): FinancialRead? {
        val lines = text.split('\n').map { it.trimEnd('\r') }
        if (lines.size < SWISS_MIN_LINES) return null
        if (lines[0] != "SPC" || lines[1] != "0200" || lines[2] != "1") return null
        val iban = Iban.normalize(lines[3])
        if (!Iban.isValid(iban) || !(iban.startsWith("CH") || iban.startsWith("LI"))) return null
        val creditorName = lines[5].trim().takeIf { it.isNotEmpty() } ?: return null
        val currency = lines[19].trim()
        if (currency != "CHF" && currency != "EUR") return null
        val amountLine = lines[18].trim()
        val amount = if (amountLine.isEmpty()) {
            null
        } else {
            decimalMinor(amountLine, Currencies.minorDigits(currency)) ?: return null
        }
        val referenceType = lines[27].trim()
        if (referenceType !in setOf("QRR", "SCOR", "NON")) return null
        val reference = lines[28].trim().takeIf { it.isNotEmpty() }
        val message = lines[29].trim().takeIf { it.isNotEmpty() }
        return FinancialRead(
            source = FinancialSource.SWISS_QR,
            vendor = certain(creditorName),
            payeeAccount = certain(iban),
            currency = certain(currency),
            total = amount?.let { ReadAmount(minor = it, confidence = CERTAIN, literal = amountLine) },
            number = (reference ?: message)?.let { certain(it) },
            checks = listOf(ReadCheck(CheckRule.REQUIRED_FIELD, true, detail = "payee")),
        )
    }

    private const val SWISS_MIN_LINES: Int = 31

    // ------------------------------------------------------------------ shared

    /** Confidence of a value read exactly from an embedded code. */
    const val CERTAIN: Float = 1f

    private fun certain(value: String): ReadText = ReadText(value = value, confidence = CERTAIN, literal = value)

    /**
     * A decimal number with a point (`12.50`, `12`) as minor units of a currency with [digits] decimal places; null when it is not a
     * number, is negative, or has more decimals than the currency has.
     */
    private fun decimalMinor(value: String, digits: Int): Long? {
        val number = runCatching { BigDecimal(value.trim()) }.getOrNull() ?: return null
        if (number.signum() < 0 || number.scale() > digits || number.precision() > MAX_PRECISION) return null
        return runCatching {
            number.movePointRight(digits).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
        }.getOrNull()
    }

    private fun decode(value: String): String? = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrNull()

    /** The most significant digits an amount may have: a 15-digit value keeps two decimals inside a Long with room to spare. */
    private const val MAX_PRECISION: Int = 15
}
