// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * One automation (Milestone R, phase R.7, pick A2): **when this happens, do these steps**.
 *
 * Rules (M6 6.5) and recipes (phase 5.5) were two ideas built two ways. Both are this one shape now: a [trigger], the
 * [conditions] a document must meet, the [steps] from one shared step list, and the [options] the rules had. A rule is an
 * automation whose trigger is an event or a schedule; a recipe is one whose trigger is [AutomationTrigger.Manual] ("I tap
 * Run"). Tasker, MacroDroid and Automate are the trigger [AutomationTrigger.OtherApp].
 *
 * Automations run in the order the person set ([AutomationOptions.stopProcessing] ends the run for a document after this one
 * acts). An automation with a file step ([makesCopies]) makes a new PDF from each document it runs on and leaves the original as
 * it was, as a recipe always did; every other automation changes the document itself, and the log can take that back.
 *
 * @param lastRunAt when a scheduled automation last ran, in epoch milliseconds; null before its first run.
 */
@Serializable
data class Automation(
    val id: AutomationId,
    val name: String,
    val enabled: Boolean = true,
    val trigger: AutomationTrigger = AutomationTrigger.Finished,
    val conditions: RuleCondition = RuleCondition.Group(all = true),
    val steps: List<AutomationStep> = emptyList(),
    val options: AutomationOptions = AutomationOptions(),
    val lastRunAt: Long? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
) {
    /** True when a step works on the PDF file: the automation then makes a new copy and leaves the original unchanged. */
    val makesCopies: Boolean get() = steps.any { it is AutomationStep.FileStep }

    /** True when the automation starts by itself: a document arriving or finishing, or a schedule. */
    val runsByItself: Boolean get() = trigger.isEvent || trigger is AutomationTrigger.Scheduled
}

/** An automation's id. A converted rule or recipe keeps its old id, so the rule log and old Trash rows still find it. */
@JvmInline
@Serializable
value class AutomationId(val value: String) {
    override fun toString(): String = value

    companion object {
        /** A new, time-ordered id (the same generator rules used). */
        fun next(): AutomationId = AutomationId(Ids.rule().value)
    }
}

/** What starts an automation. */
@Serializable
sealed interface AutomationTrigger {
    /** True for the triggers that fire as a document arrives or finishes being read. */
    val isEvent: Boolean get() = false

    /** A document captured with the camera, in [mode] or in any capture mode when [mode] is null. Imports are not scans. */
    @Serializable
    @SerialName("scanned")
    data class Scanned(val mode: SourceMode? = null) : AutomationTrigger {
        override val isEvent: Boolean get() = true
    }

    /** A document brought in from outside: a gallery picture, a file, a PDF opened as a scan. */
    @Serializable
    @SerialName("imported")
    data object Imported : AutomationTrigger {
        override val isEvent: Boolean get() = true
    }

    /** Every document, once its text has been read and its name chosen (the pipeline's finish). */
    @Serializable
    @SerialName("finished")
    data object Finished : AutomationTrigger {
        override val isEvent: Boolean get() = true
    }

    /** Every live document that matches the conditions, once each [every] period (a monthly report). */
    @Serializable
    @SerialName("scheduled")
    data class Scheduled(val every: Cadence = Cadence.MONTHLY) : AutomationTrigger

    /** "When I tap Run": the person runs it on the documents they choose (what a recipe was). */
    @Serializable
    @SerialName("manual")
    data object Manual : AutomationTrigger

    /**
     * "When another app asks": Tasker, MacroDroid or Automate send a command with the automation key (M7 7.5). Its settings
     * (the switch, the apps told of events, the key) live with the automation API, not in a stored step list: the command says
     * what to do.
     */
    @Serializable
    @SerialName("otherApp")
    data object OtherApp : AutomationTrigger
}

/** The options rules had, kept for every automation that runs by itself. */
@Serializable
data class AutomationOptions(
    /** Later automations do not see a document this one acted on. */
    val stopProcessing: Boolean = false,
    /** A match the app is not sure of waits in the log (and in Suggestions) for the person, instead of acting. */
    val holdWhenUnsure: Boolean = true,
)

/**
 * One step from the shared step list (A2): the seven rule actions, the PDF steps recipes ran, and the two money steps. Rename
 * and Send are shared: on a copy they name and send the copy.
 */
@Serializable
sealed interface AutomationStep {
    /** Renames the document by [template] (the naming template language). A title the person has set is left alone. */
    @Serializable
    @SerialName("rename")
    data class Rename(val template: String) : AutomationStep

    /** Files the document in [folder], or at the top level for null. */
    @Serializable
    @SerialName("move")
    data class MoveToFolder(val folder: FolderId?) : AutomationStep

    @Serializable
    @SerialName("addTags")
    data class AddTags(val tags: List<TagId>) : AutomationStep

    @Serializable
    @SerialName("removeTags")
    data class RemoveTags(val tags: List<TagId>) : AutomationStep

    /** Sets the colour label, or clears it for null. */
    @Serializable
    @SerialName("color")
    data class SetColor(val color: DocumentColor?) : AutomationStep

    @Serializable
    @SerialName("pin")
    data class SetPinned(val pinned: Boolean) : AutomationStep

    /** Shares the document with destination [destinationId] through the Sending queue. Cannot be undone. */
    @Serializable
    @SerialName("send")
    data class SendTo(val destinationId: String) : AutomationStep

    /**
     * A step that works on the PDF file (Make smaller, Make searchable, Page numbers, Watermark, Protect, or one a later build
     * adds): the recipe step [type] and its settings, as a recipe file writes them, so the recipe engine runs it unchanged.
     */
    @Serializable
    @SerialName("file")
    data class FileStep(val type: String, val params: JsonObject = JsonObject(emptyMap())) : AutomationStep

    /** Reads the receipt's totals (total, tax, line items) and keeps them with the document. */
    @Serializable
    @SerialName("readTotals")
    data object ReadTotals : AutomationStep

    /** Files the receipt's totals as an Expenses entry, in [categoryId] or uncategorised. A receipt already filed is not filed twice. */
    @Serializable
    @SerialName("addToExpenses")
    data class AddToExpenses(val categoryId: ExpenseCategoryId? = null) : AutomationStep
}

/**
 * The shared step list as the editor offers it (A2: 12 steps from rules and recipes, Rename and Send shared, plus Read totals and
 * Add to expenses), in the order of the "Add a step" sheet. [fileType] is the recipe step a file step runs.
 */
enum class StepKind(val fileType: String? = null) {
    READ_TOTALS,
    ADD_TO_EXPENSES,
    RENAME,
    MOVE,
    ADD_TAG,
    REMOVE_TAG,
    COLOUR,
    PIN,
    MAKE_SMALLER(AutomationStepTypes.COMPRESS),
    MAKE_SEARCHABLE(AutomationStepTypes.MAKE_SEARCHABLE),
    PAGE_NUMBERS(AutomationStepTypes.PAGE_NUMBERS),
    WATERMARK(AutomationStepTypes.WATERMARK),
    PROTECT(AutomationStepTypes.PROTECT),
    SEND,
    ;

    /** True for the steps that make a new PDF copy. */
    val isFileStep: Boolean get() = fileType != null

    /**
     * Whether the editor offers this step for [trigger]. Every step is offered except where it could not work: a scan is pages,
     * not a PDF, so file steps are not offered for "a document is scanned"; Protect needs the password typed when the run starts,
     * so it is offered only for "I tap Run"; and "another app asks" has no stored steps.
     */
    fun offeredFor(trigger: AutomationTrigger): Boolean = when {
        trigger is AutomationTrigger.OtherApp -> false
        this == PROTECT -> trigger is AutomationTrigger.Manual
        isFileStep -> trigger !is AutomationTrigger.Scanned
        else -> true
    }

    companion object {
        /** The kind of [step], or null for a file step whose type this build does not name. */
        fun of(step: AutomationStep): StepKind? = when (step) {
            is AutomationStep.Rename -> RENAME
            is AutomationStep.MoveToFolder -> MOVE
            is AutomationStep.AddTags -> ADD_TAG
            is AutomationStep.RemoveTags -> REMOVE_TAG
            is AutomationStep.SetColor -> COLOUR
            is AutomationStep.SetPinned -> PIN
            is AutomationStep.SendTo -> SEND
            is AutomationStep.FileStep -> entries.firstOrNull { it.fileType == step.type }
            AutomationStep.ReadTotals -> READ_TOTALS
            is AutomationStep.AddToExpenses -> ADD_TO_EXPENSES
        }

        /** The steps offered for [trigger], in the sheet's order. */
        fun offeredFor(trigger: AutomationTrigger): List<StepKind> = entries.filter { it.offeredFor(trigger) }
    }
}

/**
 * The recipe step types (the `type` of a step in a recipe file) that automation steps run as on a copy. The first seven are the
 * recipe steps of phase 5.5 and must equal their executors' `TYPE`s in `core:domain` (a test holds them together); the rest are
 * the document steps a copy can take after it is made, run by executors the rules feature contributes.
 */
object AutomationStepTypes {
    const val COMPRESS: String = "compress"
    const val PROTECT: String = "protect"
    const val MAKE_SEARCHABLE: String = "make-searchable"
    const val PAGE_NUMBERS: String = "page-numbers"
    const val WATERMARK: String = "watermark"
    const val RENAME: String = "rename"
    const val SEND: String = "send"
    const val MOVE: String = "move"
    const val ADD_TAGS: String = "add-tags"
    const val REMOVE_TAGS: String = "remove-tags"
    const val COLOUR: String = "colour"
    const val PIN: String = "pin"
    const val READ_TOTALS: String = "read-totals"
    const val ADD_TO_EXPENSES: String = "add-to-expenses"

    /** The types that work on the PDF file itself; the others act on a document. */
    val FILE_TYPES: Set<String> = setOf(COMPRESS, PROTECT, MAKE_SEARCHABLE, PAGE_NUMBERS, WATERMARK)
}

/** The Trash kind of a deleted automation (D3). Rules and recipes deleted before R.7 keep their own kinds. */
object AutomationTrashKinds {
    const val AUTOMATION: String = "automation"
}

/** A Read totals step ran; there is nothing to take back, because reading changes nothing the person made. */
@Serializable
@SerialName("totalsRead")
data object TotalsRead : RuleChange {
    override val reversible: Boolean get() = false
}

/** An Add to expenses step filed entry [expenseId]. Undo removes the entry. */
@Serializable
@SerialName("expenseAdded")
data class ExpenseAdded(val expenseId: String) : RuleChange

/** A copy was queued: the automation's file steps run on a new PDF in run [runId], and the original is untouched. */
@Serializable
@SerialName("copyQueued")
data class CopyQueued(val runId: String) : RuleChange {
    override val reversible: Boolean get() = false
}

/**
 * Reads and writes an automation as the JSON the `automation` table stores. A row this build cannot read decodes to nothing
 * rather than failing the screen: an automation a newer build wrote is hidden, not lost, because its row is kept.
 */
object AutomationCodec {
    /** The shape's version; a stored row and an exported file both carry it. */
    const val FORMAT_VERSION: Int = 1

    private val json: Json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        classDiscriminator = "kind"
    }

    fun encode(automation: Automation): String = json.encodeToString(Automation.serializer(), automation)

    fun decode(text: String): Automation? = runCatching { json.decodeFromString(Automation.serializer(), text) }.getOrNull()

    /** The stored name of [trigger]'s kind, the `triggerKind` column, so a list can filter without decoding. */
    fun triggerKind(trigger: AutomationTrigger): String = when (trigger) {
        is AutomationTrigger.Scanned -> "scanned"
        AutomationTrigger.Imported -> "imported"
        AutomationTrigger.Finished -> "finished"
        is AutomationTrigger.Scheduled -> "scheduled"
        AutomationTrigger.Manual -> "manual"
        AutomationTrigger.OtherApp -> "otherApp"
    }
}
