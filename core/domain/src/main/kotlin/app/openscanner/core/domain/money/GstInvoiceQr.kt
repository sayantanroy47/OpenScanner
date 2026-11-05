// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.CheckRule
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadCheck
import app.openscanner.core.model.ReadText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

/**
 * Reads the signed QR code of an Indian GST e-invoice (M2 6.2-06, FR-AI-009).
 *
 * The QR carries a JWS compact token: three base64url segments, a header, the claims, and a signature. This reader decodes the claims (the
 * second segment) into the invoice's fields: the seller's and buyer's GSTIN, the document number and date, the total invoice value in rupees,
 * and the IRN, the invoice's 64-character reference. Claims may be flat, or nested as a JSON string in a `data` claim, which is how some
 * issuers wrap them; the flat claim wins where both name a field.
 *
 * **The signature is not checked.** Verifying it needs the Invoice Registration Portal's public certificate, which is not in this build. A read
 * from this reader is marked [FinancialRead.signatureNotChecked], and the screen says so. The field names are those of the IRP QR claim set as the
 * reader was written; a real code confirms them, and a code whose names differ reads as "no invoice" rather than guessing.
 */
object GstInvoiceQr {
    /** The payload of [token] as an e-invoice read, or null when it is not a JWS with the invoice claims. */
    fun read(token: String): FinancialRead? {
        val parts = token.trim().split('.')
        if (parts.size != 3 || parts.any { it.isEmpty() }) return null
        decodeObject(parts[0])?.takeIf { it["alg"] != null } ?: return null
        val payload = decodeObject(parts[1]) ?: return null
        val nested = (payload["data"] as? JsonPrimitive)?.contentOrNull
            ?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }
        fun field(key: String): String? = payload.text(key) ?: nested?.text(key)

        val number = field("DocNo")
        val irn = field("Irn")?.lowercase()
        if (number == null && irn == null) return null
        val seller = field("SellerGstin")?.uppercase()
        val buyer = field("BuyerGstin")?.uppercase()
        val issued = field("DocDt")?.let { ddMmYyyy(it) }
        // A credit note (`CRN`) gives money back: its value is written as a positive number but read as negative, as an e-invoice
        // credit note is, so nothing downstream files it as spending.
        val credit = field("DocTyp")?.equals(CREDIT_NOTE, ignoreCase = true) == true
        val total = field("TotInvVal")?.let { rupees(it) }?.let { if (credit) -it else it }

        val checks = buildList {
            add(ReadCheck(CheckRule.REQUIRED_FIELD, total != null, detail = "grandTotal"))
            add(ReadCheck(CheckRule.REQUIRED_FIELD, issued != null, detail = "date"))
            add(ReadCheck(CheckRule.REQUIRED_FIELD, number != null, detail = "number"))
            add(ReadCheck(CheckRule.IDENTIFIER_FORMAT, irn != null && IRN.matches(irn), detail = "irn"))
            add(ReadCheck(CheckRule.IDENTIFIER_FORMAT, seller != null && GSTIN.matches(seller), detail = "sellerGstin"))
        }
        return FinancialRead(
            source = FinancialSource.GST_QR,
            profile = "GST e-invoice",
            number = number?.let { certain(it) },
            sellerTaxId = seller?.let { certain(it) },
            buyerTaxId = buyer?.let { certain(it) },
            irn = irn?.let { certain(it) },
            date = issued?.let { certain(it.toString()) },
            currency = certain(INR),
            total = total?.let { ReadAmount(minor = it, confidence = CERTAIN) },
            checks = checks,
            signatureNotChecked = true,
        )
    }

    /** The JSON object in one base64url segment, or null when the segment is not one. */
    private fun decodeObject(segment: String): JsonObject? = runCatching {
        val bytes = java.util.Base64.getUrlDecoder().decode(segment)
        Json.parseToJsonElement(String(bytes, Charsets.UTF_8)).jsonObject
    }.getOrNull()

    /** A claim's text, trimmed, or null when it is absent or empty; numbers are read as their literal text. */
    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /** `dd/MM/yyyy`, the IRP date form, or null when it is not a real date. */
    private fun ddMmYyyy(text: String): LocalDate? {
        val parts = text.trim().split('/')
        if (parts.size != 3) return null
        return runCatching { LocalDate.of(parts[2].toInt(), parts[1].toInt(), parts[0].toInt()) }.getOrNull()
    }

    /** A rupee amount as paise (minor units), rounded to two places; null when it is not a number. */
    private fun rupees(text: String): Long? = runCatching {
        BigDecimal(text.trim()).setScale(RUPEE_DIGITS, RoundingMode.HALF_UP).movePointRight(RUPEE_DIGITS).longValueExact()
    }.getOrNull()

    private fun certain(value: String): ReadText = ReadText(value = value, confidence = CERTAIN, literal = value)

    /** A GSTIN: two state digits, the PAN's ten characters, an entity number, `Z`, and a check character. A shape check only. */
    private val GSTIN = Regex("""\d{2}[A-Z]{5}\d{4}[A-Z][1-9A-Z]Z[0-9A-Z]""")

    /** An IRN: 64 lowercase hexadecimal characters. */
    private val IRN = Regex("""[0-9a-f]{64}""")

    private const val INR: String = "INR"
    private const val CREDIT_NOTE: String = "CRN"
    private const val RUPEE_DIGITS: Int = 2
    private const val CERTAIN: Float = 1f
}
