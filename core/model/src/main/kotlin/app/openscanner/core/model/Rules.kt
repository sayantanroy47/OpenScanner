// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A rule: when a document meets its trigger and matches its condition, its actions run (FR-WFL-001, FR-WFL-002, ARD 14).
 *
 * Rules run in the order the person set. [stopProcessing] ends the run for a document after this rule acts, so later rules
 * do not see it. [holdWhenUnsure] sends a match the app is not sure of (a low-confidence type or field) to the log, where
 * the person applies or dismisses it, instead of acting on it.
 *
 * @param lastRunAt when a scheduled rule last ran, in epoch milliseconds; null before its first run.
 */
@Serializable
data class Rule(
    val id: RuleId,
    val name: String,
    val enabled: Boolean = true,
    val trigger: RuleTrigger = RuleTrigger.Finished,
    val condition: RuleCondition = RuleCondition.Group(all = true),
    val actions: List<RuleAction> = emptyList(),
    val stopProcessing: Boolean = false,
    val holdWhenUnsure: Boolean = true,
    val lastRunAt: Long? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)

/** When a rule looks at a document. Every trigger but [Scheduled] runs once for each document that finishes processing. */
@Serializable
sealed interface RuleTrigger {
    /** Every document, once its text has been read and its name chosen (the pipeline's finish). */
    @Serializable
    @SerialName("finished")
    data object Finished : RuleTrigger

    /** A document captured in [mode], or in any capture mode when [mode] is null. Imports are not captured documents. */
    @Serializable
    @SerialName("captured")
    data class Captured(val mode: SourceMode? = null) : RuleTrigger

    /** A document brought in from outside: a gallery picture, a file, a PDF opened as a scan (M1 1.12). */
    @Serializable
    @SerialName("imported")
    data object Imported : RuleTrigger

    /** Every live document that matches the condition, once each [every] period (monthly report, FR-WFL-002). */
    @Serializable
    @SerialName("scheduled")
    data class Scheduled(val every: Cadence = Cadence.MONTHLY) : RuleTrigger
}

/** How often a scheduled rule runs. */
@Serializable
enum class Cadence(val periodMillis: Long) {
    DAILY(DAY),
    WEEKLY(7 * DAY),
    MONTHLY(30 * DAY),
}

/** One day in milliseconds. Top level, because an enum's entries are built before its companion object. */
private const val DAY: Long = 24L * 60 * 60 * 1000

/**
 * What a rule matches on. Conditions combine with AND and OR through [Group]; an empty AND matches every document.
 *
 * Field conditions name the extracted field by its `MetadataField` name (`DATE`, `ISSUER`, `TITLE`), so this module
 * does not depend on the domain layer that reads the fields.
 */
@Serializable
sealed interface RuleCondition {
    /** The document is of [type]. Below [minConfidence] the match is unsure rather than a miss. */
    @Serializable
    @SerialName("type")
    data class DocumentTypeIs(val type: DocumentType, val minConfidence: Float = 0.8f) : RuleCondition

    /** The text of [subject] matches [terms] by [matcher]. For [TextMatcher.REGEX] the terms are one pattern. */
    @Serializable
    @SerialName("text")
    data class TextContains(
        val subject: TextSubject = TextSubject.TEXT,
        val matcher: TextMatcher = TextMatcher.ANY_WORD,
        val terms: String,
    ) : RuleCondition

    /** The extracted [field] compares with [operand]. Below [minConfidence] the match is unsure rather than a miss. */
    @Serializable
    @SerialName("field")
    data class FieldIs(
        val field: String,
        val op: CompareOp,
        val operand: String,
        val minConfidence: Float = 0.6f,
    ) : RuleCondition

    /** The document carries [tag], or does not when [present] is false. */
    @Serializable
    @SerialName("tag")
    data class HasTag(val tag: TagId, val present: Boolean = true) : RuleCondition

    /** The document sits in [folder]. */
    @Serializable
    @SerialName("folder")
    data class InFolder(val folder: FolderId) : RuleCondition

    /** The document has [count] pages compared with [op]. */
    @Serializable
    @SerialName("pages")
    data class PageCount(val op: CompareOp, val count: Int) : RuleCondition

    /** The document was made in [mode]. */
    @Serializable
    @SerialName("mode")
    data class SourceModeIs(val mode: SourceMode) : RuleCondition

    /** Every item (when [all]) or any item (when not) matches. */
    @Serializable
    @SerialName("group")
    data class Group(val all: Boolean = true, val items: List<RuleCondition> = emptyList()) : RuleCondition
}

/** The text a [RuleCondition.TextContains] reads. */
@Serializable
enum class TextSubject {
    /** The recognised text of every page. */
    TEXT,

    /** The document's title. */
    TITLE,

    /** The issuer read from the text. */
    ISSUER,
}

/**
 * How [RuleCondition.TextContains] matches its terms. Terms are separated by commas; each term is a phrase, so
 * "tax return" must appear as those two words in that order.
 */
@Serializable
enum class TextMatcher {
    /** At least one term appears. */
    ANY_WORD,

    /** Every term appears. */
    ALL_WORDS,

    /** The whole terms text appears as one phrase. */
    EXACT_PHRASE,

    /** The terms text is a regular expression (case-insensitive) that finds a match. */
    REGEX,

    /** Every term appears, allowing a typo or two in each word (Paperless-style fuzzy matching). */
    FUZZY,
}

/** How a comparison relates the value and the operand. Dates and amounts compare as themselves; text compares as words. */
@Serializable
enum class CompareOp {
    EQUALS,
    NOT_EQUALS,
    LESS_THAN,
    AT_MOST,
    GREATER_THAN,
    AT_LEAST,

    /** Text only: the value contains the operand, ignoring case. */
    CONTAINS,

    /** A date earlier than the operand. */
    BEFORE,

    /** A date later than the operand. */
    AFTER,
}

/**
 * What a rule does to a matching document. Each one is undoable from the rule log, except [SendTo]: a document sent is
 * not taken back.
 */
@Serializable
sealed interface RuleAction {
    /** Renames the document by [template] (the naming template language). A title the person has set is left alone. */
    @Serializable
    @SerialName("rename")
    data class Rename(val template: String) : RuleAction

    /** Puts the document in [folder], or at the top level for null. */
    @Serializable
    @SerialName("move")
    data class MoveToFolder(val folder: FolderId?) : RuleAction

    /** Gives the document every tag in [tags]. */
    @Serializable
    @SerialName("addTags")
    data class AddTags(val tags: List<TagId>) : RuleAction

    /** Takes every tag in [tags] off the document. */
    @Serializable
    @SerialName("removeTags")
    data class RemoveTags(val tags: List<TagId>) : RuleAction

    /** Sets the colour label, or clears it for null. */
    @Serializable
    @SerialName("color")
    data class SetColor(val color: DocumentColor?) : RuleAction

    /** Pins or unpins the document. */
    @Serializable
    @SerialName("pin")
    data class SetPinned(val pinned: Boolean) : RuleAction

    /** Sends the document to the destination [destinationId] through the upload queue (FR-SND-007). */
    @Serializable
    @SerialName("send")
    data class SendTo(val destinationId: String) : RuleAction
}

/** What one action did to one document. Carries what is needed to take it back. */
@Serializable
sealed interface RuleChange {
    /** Whether [RuleLogEntry.undoable] counts this change: a send and a skipped action cannot be taken back. */
    val reversible: Boolean get() = true

    @Serializable
    @SerialName("folder")
    data class FolderSet(val before: FolderId?, val after: FolderId?) : RuleChange

    @Serializable
    @SerialName("pin")
    data class PinSet(val before: Boolean, val after: Boolean) : RuleChange

    @Serializable
    @SerialName("color")
    data class ColorSet(val before: DocumentColor?, val after: DocumentColor?) : RuleChange

    @Serializable
    @SerialName("title")
    data class TitleSet(val before: String, val after: String) : RuleChange

    @Serializable
    @SerialName("tagsAdded")
    data class TagsAdded(val tags: List<TagId>) : RuleChange

    @Serializable
    @SerialName("tagsRemoved")
    data class TagsRemoved(val tags: List<TagId>) : RuleChange

    @Serializable
    @SerialName("sent")
    data class Sent(val destinationId: String, val jobId: Long) : RuleChange {
        override val reversible: Boolean get() = false
    }

    /** An action that could not run, with the reason key (`SkipReason.name`). */
    @Serializable
    @SerialName("skipped")
    data class Skipped(val reason: String) : RuleChange {
        override val reversible: Boolean get() = false
    }
}

/** Where a log entry stands. */
@Serializable
enum class RuleLogStatus {
    /** The rule matched and its actions ran. */
    APPLIED,

    /** The match was unsure: nothing ran, and the person applies or dismisses it. */
    HELD,

    /** A held match the person dismissed. */
    DISMISSED,

    /** An applied run the person took back. */
    UNDONE,

    /**
     * A run that started its steps and did not finish them: the app stopped, or a step failed part way. Nothing is applied or
     * undone from the log for it, and it counts as done, so its steps are never sent or filed a second time.
     */
    PENDING,
}

/**
 * One line of the rule log: a rule that fired on a document, when, and what it changed (FR-WFL-001).
 *
 * [eventKey] says which event fired it. The pair of rule and document with that key is unique, so an event that arrives twice
 * (a retried worker) does not act twice. [planned] holds the rule's actions for a held entry, so applying it later runs them.
 */
data class RuleLogEntry(
    val id: Long,
    val ruleId: RuleId,
    val ruleName: String,
    val documentId: DocumentId,
    val documentTitle: String,
    val eventKey: String,
    val status: RuleLogStatus,
    val at: Long,
    val changes: List<RuleChange> = emptyList(),
    val planned: List<RuleAction> = emptyList(),
    val undoneAt: Long? = null,
) {
    /** True when an applied run has something to take back and has not been taken back yet. */
    val undoable: Boolean get() = status == RuleLogStatus.APPLIED && undoneAt == null && changes.any { it.reversible }
}

/**
 * Reads and writes rule definitions and log changes as JSON. A row this build cannot read decodes to nothing rather than
 * failing the screen: a rule a newer build wrote is hidden, not lost, because its row is kept.
 */
object RuleCodec {
    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    fun encodeRule(rule: Rule): String = json.encodeToString(Rule.serializer(), rule)

    fun decodeRule(text: String): Rule? = runCatching { json.decodeFromString(Rule.serializer(), text) }.getOrNull()

    fun encodeActions(actions: List<RuleAction>): String =
        json.encodeToString(ListSerializer(RuleAction.serializer()), actions)

    fun decodeActions(text: String?): List<RuleAction> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(RuleAction.serializer()), text) }.getOrDefault(emptyList())
    }

    fun encodeChanges(changes: List<RuleChange>): String =
        json.encodeToString(ListSerializer(RuleChange.serializer()), changes)

    fun decodeChanges(text: String?): List<RuleChange> {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(RuleChange.serializer()), text) }.getOrDefault(emptyList())
    }

    /**
     * The actions in [text], or null when there is text and none of it reads. [decodeActions] gives an empty list for that, and an entry
     * planned with an empty list applies as "done" with nothing done (R14c-019). A caller that writes an entry must use this one, and hold
     * the entry instead of writing it when it is null.
     */
    fun decodeActionsOrNull(text: String?): List<RuleAction>? {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(RuleAction.serializer()), text) }.getOrNull()
    }

    /** The changes in [text], or null when there is text and none of it reads; see [decodeActionsOrNull]. */
    fun decodeChangesOrNull(text: String?): List<RuleChange>? {
        if (text.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString(ListSerializer(RuleChange.serializer()), text) }.getOrNull()
    }
}
