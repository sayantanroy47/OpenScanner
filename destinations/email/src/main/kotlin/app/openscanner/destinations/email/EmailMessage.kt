// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.email

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.model.Document
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The person's email template, rendered for one document (FR-SND-005).
 *
 * The tokens are the file-name tokens (`{title}`, `{date}`, `{pages}`, `{type}`, ...), so a person who has learned the naming
 * template already knows the email one. A blank template uses the default, and an unknown token is left as typed, which is how
 * a typo shows up.
 */
object EmailTemplate {
    /**
     * Renders [template] for [document] and its [pageCount] pages. `{date}` and `{time}` are the moment of sending, read from
     * [now] so the same clock the naming template uses is the one an email stamps; a caller that needs a fixed moment passes it.
     */
    fun render(
        template: String,
        document: Document,
        pageCount: Int,
        now: LocalDateTime = LocalDateTime.now(ZoneId.systemDefault()),
    ): String = FilenameTemplate.expand(template, document, pageCount, now = now)

    /**
     * Splits a recipient field into addresses. Commas and semicolons both separate them, because that is what people type and
     * what mail apps paste; blanks are dropped.
     */
    fun recipients(field: String): List<String> = field.split(',', ';')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
}

/**
 * Builds the email intent (FR-SND-005): an `ACTION_SEND` with the document attached through a content URI the receiving app may
 * read for as long as the grant lasts.
 *
 * One attachment is `ACTION_SEND` and several are `ACTION_SEND_MULTIPLE`, because that is the form mail apps accept for more than
 * one file. The chooser is not used: the person picks the mail app once, and the intent's own recipients and text are what the
 * app composes.
 */
object EmailIntent {
    fun build(
        recipients: List<String>,
        subject: String,
        body: String,
        attachments: List<Uri>,
        mimeType: String,
        displayName: String,
    ): Intent {
        require(attachments.isNotEmpty()) { "An email with nothing attached is a message the person would write themselves" }
        val intent = if (attachments.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                putExtra(Intent.EXTRA_STREAM, attachments.first())
                clipData = ClipData.newRawUri(displayName, attachments.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(attachments))
                clipData = ClipData.newRawUri(displayName, attachments.first()).also { clip ->
                    attachments.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                }
            }
        }
        return intent.apply {
            type = mimeType
            if (recipients.isNotEmpty()) putExtra(Intent.EXTRA_EMAIL, recipients.toTypedArray())
            if (subject.isNotBlank()) putExtra(Intent.EXTRA_SUBJECT, subject)
            if (body.isNotBlank()) putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
