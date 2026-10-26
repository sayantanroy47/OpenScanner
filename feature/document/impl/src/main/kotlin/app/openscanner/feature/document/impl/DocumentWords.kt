// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.annotation.StringRes
import app.openscanner.core.domain.extract.ExtractedField
import app.openscanner.core.domain.extract.MetadataField
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.SourceMode
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.time.Instant
import kotlin.time.toJavaInstant

/**
 * The plain words the document screen uses for what a document is, how it came in and what was read from it (Milestone R
 * D2, and the glossary's rule that raw ids map to labels). Pure, so the mapping is tested without a device.
 */
internal object DocumentWords {
    /** A document type's name, as the screen shows it. Raw ids are never printed. */
    @StringRes
    fun typeLabelRes(type: DocumentType): Int = when (type) {
        DocumentType.UNKNOWN -> R.string.os_feature_document_impl_type_unknown
        DocumentType.DOCUMENT -> R.string.os_feature_document_impl_type_document
        DocumentType.RECEIPT -> R.string.os_feature_document_impl_type_receipt
        DocumentType.ID_CARD -> R.string.os_feature_document_impl_type_id_card
        DocumentType.BOOK -> R.string.os_feature_document_impl_type_book
        DocumentType.WHITEBOARD -> R.string.os_feature_document_impl_type_whiteboard
        DocumentType.BUSINESS_CARD -> R.string.os_feature_document_impl_type_business_card
        DocumentType.BARCODE -> R.string.os_feature_document_impl_type_barcode
        DocumentType.PASSPORT -> R.string.os_feature_document_impl_type_passport
        DocumentType.PHOTO -> R.string.os_feature_document_impl_type_photo
        DocumentType.TABLE -> R.string.os_feature_document_impl_type_table
        DocumentType.EVIDENCE -> R.string.os_feature_document_impl_type_evidence
    }

    /** A capture's source, as the screen shows it. Captures that match a document type reuse its name. */
    @StringRes
    fun sourceLabelRes(mode: SourceMode): Int = when (mode) {
        SourceMode.DOCUMENT -> R.string.os_feature_document_impl_type_document
        SourceMode.ID_CARD -> R.string.os_feature_document_impl_type_id_card
        SourceMode.BOOK -> R.string.os_feature_document_impl_type_book
        SourceMode.WHITEBOARD -> R.string.os_feature_document_impl_type_whiteboard
        SourceMode.RECEIPT -> R.string.os_feature_document_impl_type_receipt
        SourceMode.BARCODE -> R.string.os_feature_document_impl_type_barcode
        SourceMode.BUSINESS_CARD -> R.string.os_feature_document_impl_type_business_card
        SourceMode.PASSPORT -> R.string.os_feature_document_impl_type_passport
        SourceMode.TEXT_GRAB -> R.string.os_feature_document_impl_source_text_grab
        SourceMode.PHOTO -> R.string.os_feature_document_impl_type_photo
        SourceMode.TABLE -> R.string.os_feature_document_impl_type_table
        SourceMode.EVIDENCE -> R.string.os_feature_document_impl_type_evidence
        SourceMode.ID_PHOTO -> R.string.os_feature_document_impl_source_id_photo
        SourceMode.LONG -> R.string.os_feature_document_impl_source_long
        SourceMode.IMPORT -> R.string.os_feature_document_impl_source_import
    }

    /** How the document came in, in plain words: "With the camera" for anything captured, "From a file" for an import. */
    @StringRes
    fun howScannedRes(mode: SourceMode): Int = when (mode) {
        SourceMode.IMPORT -> R.string.os_feature_document_impl_details_scanned_file
        else -> R.string.os_feature_document_impl_details_scanned_camera
    }

    /** The size of the document's files, when it is known. A size of zero is not shown rather than printed as "0 KB". */
    fun knownSizeOrNull(bytes: Long): Long? = bytes.takeIf { it > 0L }

    /** The issuer read from the text, when one was read and it is not blank (the Details row "From, read from the text"). */
    fun issuerOrNull(fields: List<ExtractedField>): String? =
        fields.firstOrNull { it.field == MetadataField.ISSUER }?.value?.takeIf { it.isNotBlank() }

    /** The judgement a found value shows in place of its score: "very likely" from 90 %, otherwise "likely". */
    @StringRes
    fun judgementRes(confidence: Float): Int =
        if (confidence >= VERY_LIKELY_AT) R.string.os_feature_document_impl_very_likely else R.string.os_feature_document_impl_likely

    /** A colour label's name, as the Details tab shows it. */
    @StringRes
    fun colourLabelRes(color: DocumentColor): Int = when (color) {
        DocumentColor.SAFFRON -> R.string.os_feature_document_impl_color_saffron
        DocumentColor.CLAY -> R.string.os_feature_document_impl_color_clay
        DocumentColor.SAGE -> R.string.os_feature_document_impl_color_sage
        DocumentColor.SLATE -> R.string.os_feature_document_impl_color_slate
        DocumentColor.PLUM -> R.string.os_feature_document_impl_color_plum
    }

    /** The date and the clock a document was scanned at, in the device's own locale and time zone, as two parts to place in a sentence. */
    fun scannedDateAndClock(instant: Instant): Pair<String, String> {
        val zone = ZoneId.systemDefault()
        val javaInstant = instant.toJavaInstant()
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(zone).format(javaInstant)
        val clock = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(zone).format(javaInstant)
        return date to clock
    }

    /** The judgement threshold: at or above this confidence a found value is "very likely". */
    const val VERY_LIKELY_AT = 0.9f
}
