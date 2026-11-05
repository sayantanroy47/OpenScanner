// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.form.PdfFormField
import app.openscanner.engine.pdf.forms.FlatMarkKind
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.signature.SignatureKind

/** The tools of Fill & Sign (M4 4.1, FR-FRM-001, FR-FRM-002): the fields, the marks a flat form takes, and the pictures. */
enum class FillTool {
    /** Tap a field to fill it, a check box to tick it, or a choice to pick from it. */
    FIELDS,

    /** Typed text in a box placed where the page is tapped. */
    TEXT,

    /** Typed text, one character to each cell of a comb. */
    COMB_TEXT,

    CHECK,
    CROSS,
    DOT,
    LINE,

    /** Today's date, typed where the page is tapped. */
    DATE,

    /** The chosen initials, placed where the page is tapped. */
    INITIALS,

    /** The chosen signature, placed where the page is tapped. */
    SIGNATURE,
    ;

    /** The flat-form mark this tool places, or null for a tool that places a picture or only fills fields. */
    fun mark(): FlatMarkKind? = when (this) {
        TEXT -> FlatMarkKind.TEXT
        COMB_TEXT -> FlatMarkKind.COMB_TEXT
        CHECK -> FlatMarkKind.CHECK
        CROSS -> FlatMarkKind.CROSS
        DOT -> FlatMarkKind.DOT
        LINE -> FlatMarkKind.LINE
        DATE -> FlatMarkKind.DATE
        FIELDS, INITIALS, SIGNATURE -> null
    }

    /** The library kind this tool places, or null for a tool that places no picture. */
    fun pictureKind(): SignatureKind? = when (this) {
        INITIALS -> SignatureKind.INITIALS
        SIGNATURE -> SignatureKind.SIGNATURE
        FIELDS, TEXT, COMB_TEXT, CHECK, CROSS, DOT, LINE, DATE -> null
    }
}

/**
 * How the signature step gets the picture it places (R.14d2): drawn or typed now, through the signature maker, or one already saved in
 * the library. Placing it on the page is the same tap for all three.
 */
enum class SignatureStep {
    DRAW,
    TYPE,
    SAVED,
    ;

    companion object {
        /** The steps offered: all three while the maker is in the build, else only the saved ones (a screenshot, a test). */
        fun offered(makerAvailable: Boolean): List<SignatureStep> = if (makerAvailable) entries else listOf(SAVED)

        /**
         * The step the signature step opens on: the saved ones when the library already has one of [kind] (the quickest way to sign), or
         * when there is no maker to draw with; otherwise Draw, since there is nothing to reuse yet.
         */
        fun initial(pictures: List<FillPictureChoice>, kind: SignatureKind, makerAvailable: Boolean): SignatureStep = when {
            !makerAvailable -> SAVED
            pictures.any { it.kind == kind } -> SAVED
            else -> DRAW
        }
    }
}

/** What an apply-to-pages stamp is: a picture from the library, or one of the two stamps the app words itself. */
enum class FillStamp {
    INITIALS,
    SIGNATURE,

    /** The words "Self-attested" and today's date, on one line. */
    SELF_ATTESTED,

    /** The words "True copy" and today's date, on one line. */
    TRUE_COPY,
    ;

    /** The picture kind this stamp takes, or null for a stamp of words. */
    fun pictureKind(): SignatureKind? = when (this) {
        INITIALS -> SignatureKind.INITIALS
        SIGNATURE -> SignatureKind.SIGNATURE
        SELF_ATTESTED, TRUE_COPY -> null
    }
}

/** A library picture the person can place: its id, its kind, its label and its width over its height. */
data class FillPictureChoice(
    val assetId: String,
    val kind: SignatureKind,
    val label: String,
    val aspect: Float,
)

/**
 * A value offered for the focused field: the profile entry's name, the value, and whether it was read off a scanned card or passport
 * rather than kept in "My Profile". Either way it is only put into the field when the person taps it.
 */
data class FillSuggestion(val profileField: String, val value: String, val scanned: Boolean = false, val source: String = "")

/** A value read off a library scan: the value, and the title of the scan it was read from (A12b-025). */
data class ScannedValue(val value: String, val source: String)

/** A text mark waiting for its text: the box it goes in, the tool, and the comb's cell count when it is a comb. */
data class PendingTextMark(
    val page: Int,
    val rect: PdfRect,
    val tool: FillTool,
    val combCount: Int,
    val text: String,
)

/**
 * A picture waiting to be written into the file. Its centre is a fraction of its page, so the same place on pages of any size is the
 * same place; its width is in points and its height follows the picture's own proportions.
 */
data class PendingPicture(
    val page: Int,
    val centreX: Float,
    val centreY: Float,
    val assetId: String,
    val widthPt: Float,
    val heightPt: Float,
)

/** What Fill & Sign tells the person after an action, once. */
enum class FillSignMessage {
    SAVED,
    NOTHING_TO_SAVE,
    WRITE_FAILED,
    FLATTENED,
    RESET,
    PROFILE_SAVED,
    APPLIED,
    WRITTEN,
    NO_PAGES,
    REJECTED,
    PICK_PICTURE,
    NOTHING_PLACED,
    NOT_A_DATE,

    /** A signature was just made and saved in the library, and is chosen: the next tap on the page places it. */
    MADE_TAP_TO_PLACE,

    /** The document is a scan with no PDF copy yet, so the write waits for the copy step (PdfCopy) to make it. */
    NEEDS_COPY,

    /** The text uses a script the form cannot draw, so it is not written and the field keeps what it held (A4e-D1). */
    NOT_DRAWABLE,
}

/** What Fill & Sign shows: the form's fields, the focused one and what is typed into it, and the marks waiting to be written. */
data class FillSignUi(
    /** True while Fill & Sign is on. The page layer and the toolbar are drawn only then. */
    val active: Boolean = false,
    val tool: FillTool = FillTool.FIELDS,
    /** Every widget of the form, on every page, as the document last read them. Empty for a flat document. */
    val fields: List<PdfFormField> = emptyList(),
    val focusedId: Int? = null,
    /** The text printed beside the focused field, or its name when nothing is printed beside it. */
    val focusedLabel: String = "",
    /** What is typed into the focused field. It is kept until it is committed, so a field that loses focus does not lose it. */
    val draft: String = "",
    val suggestions: List<FillSuggestion> = emptyList(),
    val recent: List<String> = emptyList(),
    val pendingText: PendingTextMark? = null,
    val pendingPictures: List<PendingPicture> = emptyList(),
    val pictures: List<FillPictureChoice> = emptyList(),
    val chosenPictureId: String? = null,
    val undoable: Boolean = false,
    /** The "My Profile" editor is open. */
    val profileOpen: Boolean = false,
    /** The date picker is open: for the focused date field, or for a date mark waiting to be placed. */
    val datePickerOpen: Boolean = false,
    /** The "My Profile" values, by profile-field name. */
    val profile: Map<String, String> = emptyMap(),
    /** The apply-to-pages sheet is open. */
    val applyOpen: Boolean = false,
    /** An apply the person has asked for, waiting for their confirmation before anything is written to the file (A7b-015). */
    val pendingApply: PendingApply? = null,
    /** How many fields carry a script the app does not run; the screen says so rather than hiding it. */
    val unsupportedFields: Int = 0,
    /** The form is a dynamic XFA form, which this app cannot fill; the screen says so plainly (A12a-017). */
    val dynamicXfa: Boolean = false,
    val message: FillSignMessage? = null,
) {
    /** The focused field, or null when none is focused or it is no longer in the form. */
    val focused: PdfFormField? get() = focusedId?.let { id -> fields.firstOrNull { it.id == id } }
}

/** A stamp the person asked for, with the number of pages it would go on, until they confirm it (A7b-015). */
data class PendingApply(val action: FillSignAction.ApplyToPages, val pageCount: Int)

/** Every action the screen sends to Fill & Sign. The session decides what each one means. */
sealed interface FillSignAction {
    data class Activate(val on: Boolean) : FillSignAction

    data class SelectTool(val tool: FillTool) : FillSignAction

    /** A tap on the page, in points from its top-left corner. */
    data class TapPage(val page: Int, val x: Float, val y: Float) : FillSignAction

    data class Focus(val fieldId: Int) : FillSignAction

    data object FocusNext : FillSignAction

    data object FocusPrevious : FillSignAction

    /** Leaves the focused field, committing what is typed into it. */
    data object Unfocus : FillSignAction

    data class Draft(val text: String) : FillSignAction

    /** A suggestion or a recent entry is tapped: it becomes the draft, and is committed only when the person moves on. */
    data class UseValue(val value: String) : FillSignAction

    /** The keyboard's Next or Done, or the Save button: commits what is typed into the focused field. */
    data object Commit : FillSignAction

    /** The focused choice field takes these values; an empty list clears it. */
    data class ChooseOptions(val values: List<String>) : FillSignAction

    /** The focused check box or radio button is ticked or cleared. */
    data class SetChecked(val checked: Boolean) : FillSignAction

    data class TypePending(val text: String) : FillSignAction

    data class CombCount(val delta: Int) : FillSignAction

    /** Places the pending text mark on its page. */
    data object PlacePending : FillSignAction

    /** Drops the pending text mark and the pictures that wait to be written. */
    data object CancelPending : FillSignAction

    data class ChoosePicture(val assetId: String) : FillSignAction

    /**
     * A library signature is chosen for the focused signature field (G-001): it is fitted and centred in the field's box and written into
     * the file at once, since choosing it for a box is the act of signing it.
     */
    data class SignField(val assetId: String) : FillSignAction

    /**
     * The signature maker kept a new signature or initials as [assetId] (R.14d2): the library is read again and the new one is chosen, so
     * the next tap places it.
     */
    data class SignatureMade(val assetId: String) : FillSignAction

    /** Writes the pictures placed by tapping into the file. */
    data object WritePictures : FillSignAction

    /**
     * Asks to stamp the pages the person names. Nothing is written yet: the session holds the request as a [PendingApply] until
     * [ConfirmApplyToPages] (A7b-015).
     */
    data class ApplyToPages(val pages: String, val stamp: FillStamp, val pictureId: String?) : FillSignAction

    /** The person confirms the stamp: it is written into the file now, and a version of the file is kept. */
    data object ConfirmApplyToPages : FillSignAction

    /** The person backs out of the stamp before anything is written. */
    data object CancelApplyToPages : FillSignAction

    data object Undo : FillSignAction

    data object ResetForm : FillSignAction

    data object Save : FillSignAction

    /** Writes a flattened copy over the document: fields and marks become page content. */
    data object Flatten : FillSignAction

    data class ShowProfile(val show: Boolean) : FillSignAction

    data class SaveProfile(val values: Map<String, String>) : FillSignAction

    data class ShowApply(val show: Boolean) : FillSignAction

    /** Opens or closes the date picker. */
    data class ShowDatePicker(val show: Boolean) : FillSignAction

    /**
     * A day picked in the date picker. The focused date field takes it in its own pattern and it is committed as a typed value would be;
     * a date mark waiting to be placed takes it as its text.
     */
    data class PickDate(val year: Int, val month: Int, val day: Int) : FillSignAction
}
