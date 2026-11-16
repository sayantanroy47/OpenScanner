// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import android.content.res.Resources
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.rules.DryRunOutcome
import app.openscanner.core.domain.rules.PlannedStep
import app.openscanner.core.domain.rules.SkipReason
import app.openscanner.core.model.Cadence
import app.openscanner.core.model.CompareOp
import app.openscanner.core.model.CopyQueued
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.ExpenseAdded
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.RuleChange
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.model.SourceMode
import app.openscanner.core.model.StepKind
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import app.openscanner.core.model.TextMatcher
import app.openscanner.core.model.TotalsRead
import app.openscanner.feature.sendto.api.DestinationIds

/*
 * The words of the automation screens (R.7): the sentence's templates and names from this module's strings, and the labels of
 * steps, triggers, conditions, outcomes and log changes. Every user-visible word is a string resource; ids never show.
 */

/**
 * The names of the destination profiles, by their `profile:<id>` id, provided by the screens that show a Share step. A profile
 * that was deleted has no name here, and is shown as removed.
 */
internal val LocalProfileNames = compositionLocalOf<Map<String, String>> { emptyMap() }

/** [SentenceWords] from this module's strings, with the person's folders, tags, categories and profiles for the names. */
class ResourceSentenceWords(
    private val resources: Resources,
    private val folders: Map<FolderId, String>,
    private val tags: Map<TagId, String>,
    private val categories: Map<ExpenseCategoryId, String>,
    private val profileNames: Map<String, String>,
) : SentenceWords {
    override fun template(key: SentenceKey): String = resources.getString(templateRes(key))

    override fun modeNoun(mode: SourceMode): String = resources.getString(modeNounRes(mode))

    override fun typeNoun(type: DocumentType): String = resources.getString(typeNounRes(type))

    override fun renameTemplate(template: String): String = templateWords(template, resources)

    override fun cadence(cadence: Cadence): String = resources.getString(
        when (cadence) {
            Cadence.DAILY -> R.string.os_feature_rules_impl_cadence_day
            Cadence.WEEKLY -> R.string.os_feature_rules_impl_cadence_week
            Cadence.MONTHLY -> R.string.os_feature_rules_impl_cadence_month
        },
    )

    override fun folder(id: FolderId): String = folders[id] ?: resources.getString(R.string.os_feature_rules_impl_folder_gone)

    override fun tag(id: TagId): String = tags[id] ?: resources.getString(R.string.os_feature_rules_impl_tag_gone)

    override fun matcher(matcher: TextMatcher): String = resources.getString(matcherHowRes(matcher))

    override fun destination(id: String): String {
        if (id.isBlank()) return resources.getString(R.string.os_feature_rules_impl_destination_unchosen)
        if (DestinationIds.profileIdOf(id) != null) {
            return profileNames[id] ?: resources.getString(R.string.os_feature_rules_impl_destination_profile_missing)
        }
        return destinationRes(id)?.let { resources.getString(it) } ?: resources.getString(R.string.os_feature_rules_impl_destination_other)
    }

    override fun colour(colour: DocumentColor): String = resources.getString(colourRes(colour))

    override fun category(id: ExpenseCategoryId?): String =
        id?.let { categories[it] } ?: resources.getString(R.string.os_feature_rules_impl_expenses)

    override fun fileStep(type: String): String = resources.getString(R.string.os_feature_rules_impl_step_name_other)

    override fun otherApps(): String = resources.getString(R.string.os_feature_rules_impl_other_apps_names)

    override fun field(field: String): String = resources.getString(fieldRes(field))

    override fun op(op: CompareOp): String = resources.getString(opRes(op))
}

/** The sentence words for the screen as composed: rebuilt when the names it reads change. */
@Composable
fun rememberSentenceWords(
    folders: List<Folder>,
    tags: List<Tag>,
    categories: List<ExpenseCategory>,
): SentenceWords {
    val resources = LocalResources.current
    val profiles = LocalProfileNames.current
    return remember(resources, folders, tags, categories, profiles) {
        ResourceSentenceWords(
            resources = resources,
            folders = folders.associate { it.id to it.name },
            tags = tags.associate { it.id to it.name },
            categories = categories.associate { it.id to it.name },
            profileNames = profiles,
        )
    }
}

/** A sentence drawn with its changeable words bold, read by TalkBack as one sentence. */
@Composable
fun SentenceText(spans: List<Span>, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyLarge) {
    // The changeable words take the weight of the design system's title face, so no weight is named outside it (ADR-0015).
    val emphasis = SpanStyle(fontWeight = MaterialTheme.typography.titleMedium.fontWeight)
    Text(text = annotated(spans, emphasis), color = OsTheme.colors.ink, style = style, modifier = modifier)
}

fun annotated(spans: List<Span>, emphasis: SpanStyle): AnnotatedString = buildAnnotatedString {
    spans.forEach { span ->
        if (span.emphasis) withStyle(emphasis) { append(span.text) } else append(span.text)
    }
}

private fun templateRes(key: SentenceKey): Int = when (key) {
    SentenceKey.WHEN_SCANNED_ANY -> R.string.os_feature_rules_impl_when_scanned_any
    SentenceKey.WHEN_SCANNED_MODE -> R.string.os_feature_rules_impl_when_scanned_mode
    SentenceKey.WHEN_IMPORTED -> R.string.os_feature_rules_impl_when_imported
    SentenceKey.WHEN_FINISHED -> R.string.os_feature_rules_impl_when_finished
    SentenceKey.EVERY -> R.string.os_feature_rules_impl_when_every
    SentenceKey.WHEN_I_TAP_RUN -> R.string.os_feature_rules_impl_when_tap_run
    SentenceKey.TAP_RUN -> R.string.os_feature_rules_impl_tap_run
    SentenceKey.WHEN_APP_ASKS -> R.string.os_feature_rules_impl_when_app_asks
    SentenceKey.OTHER_APP_SENTENCE -> R.string.os_feature_rules_impl_sentence_other_apps
    SentenceKey.SENTENCE -> R.string.os_feature_rules_impl_sentence
    SentenceKey.SENTENCE_CONDITIONS -> R.string.os_feature_rules_impl_sentence_conditions
    SentenceKey.SENTENCE_NO_STEPS -> R.string.os_feature_rules_impl_sentence_no_steps
    SentenceKey.LIST_TWO -> R.string.os_feature_rules_impl_list_two
    SentenceKey.LIST_START -> R.string.os_feature_rules_impl_list_start
    SentenceKey.LIST_MIDDLE -> R.string.os_feature_rules_impl_list_middle
    SentenceKey.LIST_END -> R.string.os_feature_rules_impl_list_end
    SentenceKey.OR_TWO -> R.string.os_feature_rules_impl_or_two
    SentenceKey.OR_START -> R.string.os_feature_rules_impl_or_start
    SentenceKey.OR_MIDDLE -> R.string.os_feature_rules_impl_or_middle
    SentenceKey.OR_END -> R.string.os_feature_rules_impl_or_end
    SentenceKey.COND_MENTIONS -> R.string.os_feature_rules_impl_cond_mentions
    SentenceKey.COND_MENTIONS_TITLE -> R.string.os_feature_rules_impl_cond_mentions_title
    SentenceKey.COND_MENTIONS_ISSUER -> R.string.os_feature_rules_impl_cond_mentions_issuer
    SentenceKey.COND_MATCH_HOW -> R.string.os_feature_rules_impl_cond_match_how
    SentenceKey.COND_IS_TYPE -> R.string.os_feature_rules_impl_cond_is_type
    SentenceKey.COND_TAGGED -> R.string.os_feature_rules_impl_cond_tagged
    SentenceKey.COND_NOT_TAGGED -> R.string.os_feature_rules_impl_cond_not_tagged
    SentenceKey.COND_IN_FOLDER -> R.string.os_feature_rules_impl_cond_in_folder
    SentenceKey.COND_SCANNED_AS -> R.string.os_feature_rules_impl_cond_scanned_as
    SentenceKey.COND_PAGES -> R.string.os_feature_rules_impl_cond_pages
    SentenceKey.COND_FIELD -> R.string.os_feature_rules_impl_cond_field
    SentenceKey.COND_GROUP -> R.string.os_feature_rules_impl_cond_group
    SentenceKey.STEP_RENAME -> R.string.os_feature_rules_impl_say_rename
    SentenceKey.STEP_MOVE -> R.string.os_feature_rules_impl_say_move
    SentenceKey.STEP_MOVE_TOP -> R.string.os_feature_rules_impl_say_move_top
    SentenceKey.STEP_ADD_TAGS -> R.string.os_feature_rules_impl_say_add_tags
    SentenceKey.STEP_REMOVE_TAGS -> R.string.os_feature_rules_impl_say_remove_tags
    SentenceKey.STEP_COLOUR -> R.string.os_feature_rules_impl_say_colour
    SentenceKey.STEP_COLOUR_CLEAR -> R.string.os_feature_rules_impl_say_colour_clear
    SentenceKey.STEP_PIN -> R.string.os_feature_rules_impl_say_pin
    SentenceKey.STEP_UNPIN -> R.string.os_feature_rules_impl_say_unpin
    SentenceKey.STEP_SEND -> R.string.os_feature_rules_impl_say_send
    SentenceKey.STEP_READ_TOTALS -> R.string.os_feature_rules_impl_say_read_totals
    SentenceKey.STEP_ADD_EXPENSES -> R.string.os_feature_rules_impl_say_add_expenses
    SentenceKey.STEP_MAKE_SMALLER -> R.string.os_feature_rules_impl_say_make_smaller
    SentenceKey.STEP_MAKE_SEARCHABLE -> R.string.os_feature_rules_impl_say_make_searchable
    SentenceKey.STEP_PAGE_NUMBERS -> R.string.os_feature_rules_impl_say_page_numbers
    SentenceKey.STEP_WATERMARK -> R.string.os_feature_rules_impl_say_watermark
    SentenceKey.STEP_PROTECT -> R.string.os_feature_rules_impl_say_protect
    SentenceKey.STEP_OTHER_FILE -> R.string.os_feature_rules_impl_say_other_file
}

private fun modeNounRes(mode: SourceMode): Int = when (mode) {
    SourceMode.RECEIPT -> R.string.os_feature_rules_impl_noun_receipt
    SourceMode.ID_CARD -> R.string.os_feature_rules_impl_noun_id_card
    SourceMode.PASSPORT -> R.string.os_feature_rules_impl_noun_passport
    SourceMode.BUSINESS_CARD -> R.string.os_feature_rules_impl_noun_business_card
    SourceMode.BOOK -> R.string.os_feature_rules_impl_noun_book
    SourceMode.WHITEBOARD -> R.string.os_feature_rules_impl_noun_whiteboard
    SourceMode.TABLE -> R.string.os_feature_rules_impl_noun_table
    SourceMode.PHOTO -> R.string.os_feature_rules_impl_noun_photo
    SourceMode.BARCODE -> R.string.os_feature_rules_impl_noun_barcode
    else -> R.string.os_feature_rules_impl_noun_document
}

private fun typeNounRes(type: DocumentType): Int = when (type) {
    DocumentType.RECEIPT -> R.string.os_feature_rules_impl_noun_receipt
    DocumentType.ID_CARD -> R.string.os_feature_rules_impl_noun_id_card
    DocumentType.PASSPORT -> R.string.os_feature_rules_impl_noun_passport
    DocumentType.BUSINESS_CARD -> R.string.os_feature_rules_impl_noun_business_card
    DocumentType.BOOK -> R.string.os_feature_rules_impl_noun_book
    DocumentType.WHITEBOARD -> R.string.os_feature_rules_impl_noun_whiteboard
    DocumentType.TABLE -> R.string.os_feature_rules_impl_noun_table
    DocumentType.PHOTO -> R.string.os_feature_rules_impl_noun_photo
    DocumentType.BARCODE -> R.string.os_feature_rules_impl_noun_barcode
    DocumentType.DOCUMENT, DocumentType.UNKNOWN, DocumentType.EVIDENCE -> R.string.os_feature_rules_impl_noun_document
}

/** The string naming a destination by its id, or null for one added later that this build does not name yet. */
internal fun destinationRes(id: String): Int? = when (id) {
    "folder" -> R.string.os_feature_rules_impl_destination_folder
    "email", "email-self" -> R.string.os_feature_rules_impl_destination_email
    "drive" -> R.string.os_feature_rules_impl_destination_drive
    "onedrive" -> R.string.os_feature_rules_impl_destination_onedrive
    "sharepoint" -> R.string.os_feature_rules_impl_destination_sharepoint
    "onenote" -> R.string.os_feature_rules_impl_destination_onenote
    "dropbox" -> R.string.os_feature_rules_impl_destination_dropbox
    "box" -> R.string.os_feature_rules_impl_destination_box
    "google-docs" -> R.string.os_feature_rules_impl_destination_google_docs
    "google-sheets" -> R.string.os_feature_rules_impl_destination_google_sheets
    "notion" -> R.string.os_feature_rules_impl_destination_notion
    "slack" -> R.string.os_feature_rules_impl_destination_slack
    "obsidian" -> R.string.os_feature_rules_impl_destination_obsidian
    else -> null
}

internal fun colourRes(colour: DocumentColor): Int = when (colour) {
    DocumentColor.SAFFRON -> R.string.os_feature_rules_impl_color_saffron
    DocumentColor.CLAY -> R.string.os_feature_rules_impl_color_clay
    DocumentColor.SAGE -> R.string.os_feature_rules_impl_color_sage
    DocumentColor.SLATE -> R.string.os_feature_rules_impl_color_slate
    DocumentColor.PLUM -> R.string.os_feature_rules_impl_color_plum
}

internal fun fieldRes(field: String): Int = when (field) {
    "DATE" -> R.string.os_feature_rules_impl_field_date
    "ISSUER" -> R.string.os_feature_rules_impl_field_issuer
    "AMOUNT" -> R.string.os_feature_rules_impl_field_total
    else -> R.string.os_feature_rules_impl_field_title
}

internal fun opRes(op: CompareOp): Int = when (op) {
    CompareOp.EQUALS -> R.string.os_feature_rules_impl_op_equals
    CompareOp.NOT_EQUALS -> R.string.os_feature_rules_impl_op_not_equals
    CompareOp.BEFORE -> R.string.os_feature_rules_impl_op_before
    CompareOp.AFTER -> R.string.os_feature_rules_impl_op_after
    CompareOp.CONTAINS -> R.string.os_feature_rules_impl_op_contains
    CompareOp.LESS_THAN -> R.string.os_feature_rules_impl_op_less
    CompareOp.AT_MOST -> R.string.os_feature_rules_impl_op_at_most
    CompareOp.GREATER_THAN -> R.string.os_feature_rules_impl_op_greater
    CompareOp.AT_LEAST -> R.string.os_feature_rules_impl_op_at_least
}

internal fun matcherRes(matcher: TextMatcher): Int = when (matcher) {
    TextMatcher.ANY_WORD -> R.string.os_feature_rules_impl_matcher_any
    TextMatcher.ALL_WORDS -> R.string.os_feature_rules_impl_matcher_all
    TextMatcher.EXACT_PHRASE -> R.string.os_feature_rules_impl_matcher_phrase
    TextMatcher.REGEX -> R.string.os_feature_rules_impl_matcher_regex
    TextMatcher.FUZZY -> R.string.os_feature_rules_impl_matcher_fuzzy
}

/** How a text condition matches, as the sentence says it after the words it looks for (A11e). */
internal fun matcherHowRes(matcher: TextMatcher): Int = when (matcher) {
    TextMatcher.ANY_WORD -> R.string.os_feature_rules_impl_match_how_any
    TextMatcher.ALL_WORDS -> R.string.os_feature_rules_impl_match_how_all
    TextMatcher.EXACT_PHRASE -> R.string.os_feature_rules_impl_match_how_phrase
    TextMatcher.REGEX -> R.string.os_feature_rules_impl_match_how_regex
    TextMatcher.FUZZY -> R.string.os_feature_rules_impl_match_how_fuzzy
}

/** A capture mode or document type as a chip names it ("Receipt"). */
internal fun typeLabelRes(type: DocumentType): Int = when (type) {
    DocumentType.RECEIPT -> R.string.os_feature_rules_impl_type_receipt
    DocumentType.ID_CARD -> R.string.os_feature_rules_impl_type_id_card
    DocumentType.PASSPORT -> R.string.os_feature_rules_impl_type_passport
    DocumentType.BUSINESS_CARD -> R.string.os_feature_rules_impl_type_business_card
    DocumentType.BOOK -> R.string.os_feature_rules_impl_type_book
    DocumentType.WHITEBOARD -> R.string.os_feature_rules_impl_type_whiteboard
    DocumentType.TABLE -> R.string.os_feature_rules_impl_type_table
    DocumentType.PHOTO -> R.string.os_feature_rules_impl_type_photo
    DocumentType.BARCODE -> R.string.os_feature_rules_impl_type_barcode
    DocumentType.DOCUMENT, DocumentType.UNKNOWN, DocumentType.EVIDENCE -> R.string.os_feature_rules_impl_type_document
}

/** The document type a capture mode produces, for its chip. */
internal fun sourceModeType(mode: SourceMode): DocumentType = when (mode) {
    SourceMode.RECEIPT -> DocumentType.RECEIPT
    SourceMode.ID_CARD -> DocumentType.ID_CARD
    SourceMode.PASSPORT -> DocumentType.PASSPORT
    SourceMode.BUSINESS_CARD -> DocumentType.BUSINESS_CARD
    SourceMode.BOOK -> DocumentType.BOOK
    SourceMode.WHITEBOARD -> DocumentType.WHITEBOARD
    SourceMode.TABLE -> DocumentType.TABLE
    SourceMode.PHOTO -> DocumentType.PHOTO
    SourceMode.BARCODE -> DocumentType.BARCODE
    else -> DocumentType.DOCUMENT
}

internal fun cadenceLabelRes(cadence: Cadence): Int = when (cadence) {
    Cadence.DAILY -> R.string.os_feature_rules_impl_cadence_daily
    Cadence.WEEKLY -> R.string.os_feature_rules_impl_cadence_weekly
    Cadence.MONTHLY -> R.string.os_feature_rules_impl_cadence_monthly
}

/** A step's name in the step list and on its numbered row ("Read totals"). */
internal fun stepNameRes(kind: StepKind?): Int = when (kind) {
    StepKind.READ_TOTALS -> R.string.os_feature_rules_impl_step_name_read_totals
    StepKind.ADD_TO_EXPENSES -> R.string.os_feature_rules_impl_step_name_add_expenses
    StepKind.RENAME -> R.string.os_feature_rules_impl_step_name_rename
    StepKind.MOVE -> R.string.os_feature_rules_impl_step_name_move
    StepKind.ADD_TAG -> R.string.os_feature_rules_impl_step_name_add_tag
    StepKind.REMOVE_TAG -> R.string.os_feature_rules_impl_step_name_remove_tag
    StepKind.COLOUR -> R.string.os_feature_rules_impl_step_name_colour
    StepKind.PIN -> R.string.os_feature_rules_impl_step_name_pin
    StepKind.MAKE_SMALLER -> R.string.os_feature_rules_impl_step_name_make_smaller
    StepKind.MAKE_SEARCHABLE -> R.string.os_feature_rules_impl_step_name_make_searchable
    StepKind.PAGE_NUMBERS -> R.string.os_feature_rules_impl_step_name_page_numbers
    StepKind.WATERMARK -> R.string.os_feature_rules_impl_step_name_watermark
    StepKind.PROTECT -> R.string.os_feature_rules_impl_step_name_protect
    StepKind.SEND -> R.string.os_feature_rules_impl_step_name_send
    null -> R.string.os_feature_rules_impl_step_name_other
}

/** What a step does, one line, in the "Add a step" sheet. */
internal fun stepAboutRes(kind: StepKind): Int = when (kind) {
    StepKind.READ_TOTALS -> R.string.os_feature_rules_impl_step_about_read_totals
    StepKind.ADD_TO_EXPENSES -> R.string.os_feature_rules_impl_step_about_add_expenses
    StepKind.RENAME -> R.string.os_feature_rules_impl_step_about_rename
    StepKind.MOVE -> R.string.os_feature_rules_impl_step_about_move
    StepKind.ADD_TAG -> R.string.os_feature_rules_impl_step_about_add_tag
    StepKind.REMOVE_TAG -> R.string.os_feature_rules_impl_step_about_remove_tag
    StepKind.COLOUR -> R.string.os_feature_rules_impl_step_about_colour
    StepKind.PIN -> R.string.os_feature_rules_impl_step_about_pin
    StepKind.MAKE_SMALLER -> R.string.os_feature_rules_impl_step_about_make_smaller
    StepKind.MAKE_SEARCHABLE -> R.string.os_feature_rules_impl_step_about_make_searchable
    StepKind.PAGE_NUMBERS -> R.string.os_feature_rules_impl_step_about_page_numbers
    StepKind.WATERMARK -> R.string.os_feature_rules_impl_step_about_watermark
    StepKind.PROTECT -> R.string.os_feature_rules_impl_step_about_protect
    StepKind.SEND -> R.string.os_feature_rules_impl_step_about_send
}

/** A naming token as its chip names it ("Date"), never in braces. */
internal fun tokenRes(token: String): Int = when (token) {
    "date" -> R.string.os_feature_rules_impl_token_date
    "issuer" -> R.string.os_feature_rules_impl_token_issuer
    "title" -> R.string.os_feature_rules_impl_token_title
    "firstline" -> R.string.os_feature_rules_impl_token_first_line
    "type" -> R.string.os_feature_rules_impl_token_type
    "counter" -> R.string.os_feature_rules_impl_token_counter
    else -> R.string.os_feature_rules_impl_token_other
}

/** The name a Rename step gives, as labelled words ("Date · Issuer"), never braces. */
@Composable
internal fun templateLabel(template: String): String = templateWords(template, LocalResources.current)

/** The same words as [templateLabel], from the resources alone, so a sentence can name the parts without Compose. */
internal fun templateWords(template: String, resources: Resources): String = TemplateParts.label(
    template,
    { resources.getString(tokenRes(it)) },
    resources.getString(R.string.os_feature_rules_impl_token_separator),
)

/** A setting's name, by its key in the step's JSON. */
internal fun paramLabelRes(key: String): Int = when (key) {
    "maxDpi" -> R.string.os_feature_rules_impl_param_max_dpi
    "jpegQuality" -> R.string.os_feature_rules_impl_param_jpeg_quality
    "colorMode" -> R.string.os_feature_rules_impl_param_colour_mode
    "subsetFonts" -> R.string.os_feature_rules_impl_param_subset_fonts
    "objectStreams" -> R.string.os_feature_rules_impl_param_object_streams
    "dropThumbnails" -> R.string.os_feature_rules_impl_param_drop_thumbnails
    "print" -> R.string.os_feature_rules_impl_param_print
    "copy" -> R.string.os_feature_rules_impl_param_copy
    "modify" -> R.string.os_feature_rules_impl_param_modify
    "annotate" -> R.string.os_feature_rules_impl_param_annotate
    "mode" -> R.string.os_feature_rules_impl_param_mode
    "format" -> R.string.os_feature_rules_impl_param_format
    "position" -> R.string.os_feature_rules_impl_param_position
    "startAt" -> R.string.os_feature_rules_impl_param_start_at
    "size" -> R.string.os_feature_rules_impl_param_size
    "skipFirst" -> R.string.os_feature_rules_impl_param_skip_first
    "text" -> R.string.os_feature_rules_impl_param_text
    "strength" -> R.string.os_feature_rules_impl_param_strength
    else -> R.string.os_feature_rules_impl_param_other
}

/** One choice of a setting. The values are unique across settings, so one table serves them all. */
internal fun choiceLabelRes(value: String): Int = when (value) {
    "keep" -> R.string.os_feature_rules_impl_choice_keep
    "grayscale" -> R.string.os_feature_rules_impl_choice_grey
    "blackAndWhite" -> R.string.os_feature_rules_impl_choice_black_and_white
    "skipText" -> R.string.os_feature_rules_impl_choice_skip_text
    "redoBad" -> R.string.os_feature_rules_impl_choice_redo_bad
    "force" -> R.string.os_feature_rules_impl_choice_force
    "bottom-center" -> R.string.os_feature_rules_impl_choice_bottom_centre
    "bottom-left" -> R.string.os_feature_rules_impl_choice_bottom_start
    "bottom-right" -> R.string.os_feature_rules_impl_choice_bottom_end
    "top-center" -> R.string.os_feature_rules_impl_choice_top_centre
    "top-left" -> R.string.os_feature_rules_impl_choice_top_start
    "top-right" -> R.string.os_feature_rules_impl_choice_top_end
    "light" -> R.string.os_feature_rules_impl_choice_light
    "medium" -> R.string.os_feature_rules_impl_choice_medium
    "dark" -> R.string.os_feature_rules_impl_choice_dark
    else -> R.string.os_feature_rules_impl_choice_other
}

@Composable
internal fun problemLabel(problem: DraftProblem): String = stringResource(
    when (problem) {
        DraftProblem.NO_STEPS -> R.string.os_feature_rules_impl_problem_no_steps
        DraftProblem.TOO_MANY_STEPS -> R.string.os_feature_rules_impl_problem_too_many
        DraftProblem.STEP_NOT_FOR_TRIGGER -> R.string.os_feature_rules_impl_problem_step_trigger
        DraftProblem.TERMS_MISSING -> R.string.os_feature_rules_impl_problem_terms
        DraftProblem.REGEX_INVALID -> R.string.os_feature_rules_impl_problem_regex
        DraftProblem.OPERAND_MISSING -> R.string.os_feature_rules_impl_problem_operand
        DraftProblem.OPERAND_NOT_DATE -> R.string.os_feature_rules_impl_problem_operand_date
        DraftProblem.OPERAND_NOT_NUMBER -> R.string.os_feature_rules_impl_problem_operand_number
        DraftProblem.BEFORE_AFTER_NEEDS_DATE -> R.string.os_feature_rules_impl_problem_before_after_date
        DraftProblem.NO_TAG_CHOSEN -> R.string.os_feature_rules_impl_problem_tag
        DraftProblem.NO_FOLDER_CHOSEN -> R.string.os_feature_rules_impl_problem_folder
        DraftProblem.TEMPLATE_PROBLEM -> R.string.os_feature_rules_impl_problem_template
        DraftProblem.NO_TAGS -> R.string.os_feature_rules_impl_problem_no_tags
        DraftProblem.NO_DESTINATION -> R.string.os_feature_rules_impl_problem_destination
    },
)

@Composable
internal fun outcomeLabel(outcome: DryRunOutcome): String = stringResource(
    when (outcome) {
        DryRunOutcome.ACTS -> R.string.os_feature_rules_impl_outcome_acts
        DryRunOutcome.HELD_FOR_REVIEW -> R.string.os_feature_rules_impl_outcome_held
        DryRunOutcome.UNSURE_SKIPPED -> R.string.os_feature_rules_impl_outcome_unsure
        DryRunOutcome.NO_MATCH -> R.string.os_feature_rules_impl_outcome_no_match
        DryRunOutcome.MISSING -> R.string.os_feature_rules_impl_outcome_missing
        DryRunOutcome.NOT_A_PDF -> R.string.os_feature_rules_impl_outcome_not_pdf
    },
)

/** The reason a logged change recorded by its name, or null when this build does not know that name. */
internal fun skipReasonNamed(name: String): SkipReason? = SkipReason.entries.firstOrNull { it.name == name }

/**
 * The words for why a step did not run. A reason this build does not know (a log written by a newer build) gets a plain "could not be
 * done", never another reason's words: "the name came out empty" would be a false account of it.
 */
internal fun skipLabelRes(reason: SkipReason?): Int = when (reason) {
    SkipReason.TITLE_LOCKED -> R.string.os_feature_rules_impl_skip_title_locked
    SkipReason.NAME_EMPTY -> R.string.os_feature_rules_impl_skip_name_empty
    SkipReason.FOLDER_MISSING -> R.string.os_feature_rules_impl_skip_folder
    SkipReason.DESTINATION_UNAVAILABLE -> R.string.os_feature_rules_impl_skip_destination
    SkipReason.NOT_A_PDF -> R.string.os_feature_rules_impl_skip_not_pdf
    SkipReason.MONEY_UNAVAILABLE -> R.string.os_feature_rules_impl_skip_money
    SkipReason.NOTHING_TO_READ -> R.string.os_feature_rules_impl_skip_nothing_read
    SkipReason.NO_TOTAL -> R.string.os_feature_rules_impl_skip_no_total
    SkipReason.NO_DATE -> R.string.os_feature_rules_impl_skip_no_date
    null -> R.string.os_feature_rules_impl_skip_unknown
}

@Composable
internal fun skipLabel(reason: SkipReason?): String = stringResource(skipLabelRes(reason))

@Composable
internal fun destinationLabel(id: String): String {
    if (DestinationIds.profileIdOf(id) != null) {
        return LocalProfileNames.current[id] ?: stringResource(R.string.os_feature_rules_impl_destination_profile_missing)
    }
    return stringResource(destinationRes(id) ?: R.string.os_feature_rules_impl_destination_other)
}

/** What one planned step would do, in the preview. */
@Composable
internal fun plannedLabel(step: PlannedStep): String = when (step) {
    is PlannedStep.Move -> {
        stringResource(R.string.os_feature_rules_impl_plan_move)
    }

    is PlannedStep.Rename -> {
        stringResource(R.string.os_feature_rules_impl_plan_rename, step.to)
    }

    is PlannedStep.AddTags -> {
        stringResource(R.string.os_feature_rules_impl_plan_add_tags)
    }

    is PlannedStep.RemoveTags -> {
        stringResource(R.string.os_feature_rules_impl_plan_remove_tags)
    }

    is PlannedStep.SetColor -> {
        stringResource(R.string.os_feature_rules_impl_plan_colour)
    }

    is PlannedStep.SetPinned -> {
        stringResource(if (step.to) R.string.os_feature_rules_impl_plan_pin else R.string.os_feature_rules_impl_plan_unpin)
    }

    is PlannedStep.Send -> {
        stringResource(R.string.os_feature_rules_impl_plan_send, destinationLabel(step.destinationId))
    }

    is PlannedStep.Unchanged -> {
        stringResource(R.string.os_feature_rules_impl_plan_unchanged)
    }

    is PlannedStep.Skipped -> {
        stringResource(R.string.os_feature_rules_impl_plan_skipped, skipLabel(step.reason))
    }

    is PlannedStep.StepSkipped -> {
        stringResource(R.string.os_feature_rules_impl_plan_skipped, skipLabel(step.reason))
    }

    PlannedStep.ReadTotals -> {
        stringResource(R.string.os_feature_rules_impl_plan_read_totals)
    }

    is PlannedStep.AddToExpenses -> {
        stringResource(R.string.os_feature_rules_impl_plan_add_expenses)
    }

    is PlannedStep.MakeCopy -> {
        stringResource(R.string.os_feature_rules_impl_plan_copy)
    }
}

@Composable
internal fun statusLabel(status: RuleLogStatus): String = stringResource(
    when (status) {
        RuleLogStatus.APPLIED -> R.string.os_feature_rules_impl_log_status_applied
        RuleLogStatus.HELD -> R.string.os_feature_rules_impl_log_status_held
        RuleLogStatus.DISMISSED -> R.string.os_feature_rules_impl_log_status_dismissed
        RuleLogStatus.UNDONE -> R.string.os_feature_rules_impl_log_status_undone
        RuleLogStatus.PENDING -> R.string.os_feature_rules_impl_log_status_pending
    },
)

/** What one logged change did. */
@Composable
internal fun changeLabel(change: RuleChange): String = when (change) {
    is RuleChange.FolderSet -> {
        stringResource(R.string.os_feature_rules_impl_change_moved)
    }

    is RuleChange.PinSet -> {
        stringResource(if (change.after) R.string.os_feature_rules_impl_plan_pin else R.string.os_feature_rules_impl_plan_unpin)
    }

    is RuleChange.ColorSet -> {
        stringResource(R.string.os_feature_rules_impl_change_colour)
    }

    is RuleChange.TitleSet -> {
        stringResource(R.string.os_feature_rules_impl_change_renamed, change.after)
    }

    is RuleChange.TagsAdded -> {
        stringResource(R.string.os_feature_rules_impl_change_tagged)
    }

    is RuleChange.TagsRemoved -> {
        stringResource(R.string.os_feature_rules_impl_change_untagged)
    }

    is RuleChange.Sent -> {
        stringResource(R.string.os_feature_rules_impl_change_sent, destinationLabel(change.destinationId))
    }

    is RuleChange.Skipped -> {
        stringResource(
            R.string.os_feature_rules_impl_change_skipped,
            skipLabel(skipReasonNamed(change.reason)),
        )
    }

    TotalsRead -> {
        stringResource(R.string.os_feature_rules_impl_change_totals)
    }

    is ExpenseAdded -> {
        stringResource(R.string.os_feature_rules_impl_change_expense)
    }

    is CopyQueued -> {
        stringResource(R.string.os_feature_rules_impl_change_copy)
    }
}
