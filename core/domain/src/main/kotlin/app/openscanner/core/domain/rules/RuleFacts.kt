// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.TagId

/** One value read from a document's text, with how sure the reader was (FR-AI-004). */
data class ExtractedValue(val value: String, val confidence: Float)

/**
 * What a rule may look at about one document, read once before the rule is evaluated (FR-WFL-001).
 *
 * A snapshot: the conditions and the planner are pure functions of it, so the same facts always give the same answer and a
 * dry run can be shown without touching the document. [fields] is keyed by the `MetadataField` name (`DATE`, `ISSUER`, `TITLE`).
 */
data class DocumentFacts(
    val documentId: DocumentId,
    val title: String,
    val titleLocked: Boolean,
    val docType: DocumentType,
    /** How sure the classifier was of [docType]; null when the person chose the type (a capture mode). */
    val typeConfidence: Float?,
    val sourceMode: SourceMode,
    val folder: FolderId?,
    val tags: Set<TagId>,
    val pinned: Boolean,
    val color: DocumentColor?,
    val pageCount: Int,
    /** The recognised text of every page, in page order, lines joined by newlines. */
    val text: String,
    /** The first non-blank line of the text, for `{firstline}`. */
    val firstLine: String?,
    val fields: Map<String, ExtractedValue>,
)
