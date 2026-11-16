// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import app.openscanner.feature.automation.impl.AutomationContract.ACTION_EXPORT
import app.openscanner.feature.automation.impl.AutomationContract.ACTION_QUERY
import app.openscanner.feature.automation.impl.AutomationContract.ACTION_SCAN
import app.openscanner.feature.automation.impl.AutomationContract.ACTION_UPLOAD
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_DESTINATION
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_DOCUMENT_ID
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_FORMAT
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_MODE
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_REPLY_PACKAGE
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_REQUEST_ID
import app.openscanner.feature.automation.impl.AutomationContract.EXTRA_TEXT

/**
 * Reads one extra from whatever carried it: an intent that reached a receiver or an activity, or a map in a test.
 *
 * Every value is untrusted: another app wrote it, so the parser checks each one against the shape it expects.
 */
fun interface CommandExtras {
    fun string(name: String): String?
}

/** What a command asks OpenScanner to do. */
sealed interface AutomationCommand {
    /** Open the camera, in [mode] when one is given. */
    data class Scan(val mode: String?) : AutomationCommand

    /** Export a document as [format] and send the file back, or save it to the output folder. */
    data class Export(val documentId: String, val format: ExportKind) : AutomationCommand

    /** Send a document to [destination]: a destination id, or `profile:<id>` for a saved profile. */
    data class Upload(val documentId: String, val destination: String) : AutomationCommand

    /** Find documents whose title or text holds [text]. */
    data class Query(val text: String) : AutomationCommand
}

/** The formats an automation can ask for. A PDF when none is named. */
enum class ExportKind(val id: String) {
    PDF("pdf"),
    JPG("jpg"),
    TXT("txt"),
    ;

    companion object {
        /** The kind for a stored name, or null when the name is none of the three. */
        fun fromId(id: String): ExportKind? = entries.firstOrNull { it.id == id }
    }
}

/** A valid request: the command, and the two optional parts that tell the answer where to go. */
data class ParsedRequest(
    val command: AutomationCommand,
    /** Echoed in every reply and event for this request, so the automation can match them up. */
    val requestId: String?,
    /** The package a reply is sent to, or null when the caller wants none. */
    val replyPackage: String?,
)

/** What parsing made of the extras. */
sealed interface ParseResult {
    data class Parsed(val request: ParsedRequest) : ParseResult

    /**
     * The request is not valid. [field] names the first thing wrong. The [requestId] and [replyPackage] are kept when they were
     * valid, so the refusal can still be sent back to the app that asked.
     */
    data class Invalid(val field: String, val requestId: String?, val replyPackage: String?) : ParseResult
}

/**
 * The shape of every automation request (M7 7.5, FR-WFL-004).
 *
 * A request is parsed before anything runs, and a field that does not match its shape refuses the whole request: nothing is guessed,
 * and no default is filled in for a document id, a destination or a search. The one default is the export format, which is a PDF.
 */
object AutomationCommandParser {
    const val MAX_TEXT_LENGTH = 200

    private val documentId = Regex("[A-Za-z0-9_-]{1,64}")
    private val requestId = Regex("[A-Za-z0-9_.:-]{1,64}")
    private val destination = Regex("profile:[0-9]{1,18}|[a-z][a-z0-9-]{0,40}")
    private val mode = Regex("[a-z][a-z0-9_]{0,31}")
    private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private const val MAX_PACKAGE_LENGTH = 255

    /**
     * Parses the command in [action] with its [extras].
     *
     * A reply package is accepted only when it is in [replyAllowed]: the known automation apps and the packages the person
     * ticked for events. Any other package refuses the request as `reply_package`, and no answer is sent to it, so a leaked key
     * cannot turn an export into a file handed to an app the person never chose (A11c-020).
     */
    fun parse(action: String?, extras: CommandExtras, replyAllowed: Set<String>): ParseResult {
        val rawRequestId = extras.string(EXTRA_REQUEST_ID)?.takeIf { it.isNotEmpty() }
        val rawReply = extras.string(EXTRA_REPLY_PACKAGE)?.takeIf { it.isNotEmpty() }
        val validRequestId = rawRequestId?.takeIf { requestId.matches(it) }
        val validReply = rawReply
            ?.takeIf { it.length <= MAX_PACKAGE_LENGTH && packageName.matches(it) }
            ?.takeIf { it in replyAllowed }
        fun refuse(field: String) = ParseResult.Invalid(field, validRequestId, validReply)

        if (rawRequestId != null && validRequestId == null) return refuse(EXTRA_REQUEST_ID)
        // A malformed or unlisted reply package is refused with no reply: the refusal itself must not go to that package.
        if (rawReply != null && validReply == null) {
            return ParseResult.Invalid(EXTRA_REPLY_PACKAGE, validRequestId, replyPackage = null)
        }

        val command: AutomationCommand = when (action) {
            ACTION_SCAN -> {
                val named = extras.string(EXTRA_MODE)?.takeIf { it.isNotEmpty() }
                if (named != null && !mode.matches(named)) return refuse(EXTRA_MODE)
                AutomationCommand.Scan(named)
            }

            ACTION_EXPORT -> {
                val id = documentIdOf(extras) ?: return refuse(EXTRA_DOCUMENT_ID)
                val named = extras.string(EXTRA_FORMAT)?.takeIf { it.isNotEmpty() }
                val format = if (named == null) ExportKind.PDF else ExportKind.fromId(named) ?: return refuse(EXTRA_FORMAT)
                AutomationCommand.Export(id, format)
            }

            ACTION_UPLOAD -> {
                val id = documentIdOf(extras) ?: return refuse(EXTRA_DOCUMENT_ID)
                val to = extras.string(EXTRA_DESTINATION)?.takeIf { destination.matches(it) } ?: return refuse(EXTRA_DESTINATION)
                AutomationCommand.Upload(id, to)
            }

            ACTION_QUERY -> {
                val text = extras.string(EXTRA_TEXT)?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_TEXT_LENGTH }
                    ?: return refuse(EXTRA_TEXT)
                AutomationCommand.Query(text)
            }

            else -> {
                return refuse("action")
            }
        }
        return ParseResult.Parsed(ParsedRequest(command, validRequestId, validReply))
    }

    private fun documentIdOf(extras: CommandExtras): String? =
        extras.string(EXTRA_DOCUMENT_ID)?.takeIf { documentId.matches(it) }
}
