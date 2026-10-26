// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import kotlinx.coroutines.delay

/**
 * The five rooms of Settings (Milestone R, R.13, pick S2; decision D13). Every section belongs to one of them, and the
 * Settings root draws one tile per room. The order of the constants is the order of the tiles.
 */
enum class SettingsGroup {
    /** Camera behaviour, text recognition and the languages it reads. */
    SCANNING,

    /** How documents are named, suggested, filed by rule, kept and stored. */
    LIBRARY,

    /** Where copies go (auto-export, accounts, email, profiles) and the encrypted backup. */
    SENDING,

    /** What may use the network, who can open the app, and what happens after a crash. */
    PRIVACY,

    /** Look, motion and haptics, the performance tier, and About. */
    LOOK,
}

/**
 * What a row does, so a search result can say what it will do: a switch flips in place, a choice opens its sheet or menu,
 * and a link leads to a screen of its own.
 */
enum class SettingKind { SWITCH, CHOICE, LINK }

/**
 * One row a section offers to search (R.13). [title] is the words the row shows, [keywords] are the words a search matches
 * besides them (synonyms included), and [subPage] names the page inside the section the row sits on, when it is not the
 * section's own page (for example "App lock" under "Privacy and security").
 */
data class SettingEntry(
    val id: String,
    val title: String,
    val kind: SettingKind = SettingKind.SWITCH,
    val keywords: List<String> = emptyList(),
    val subPage: String? = null,
    /**
     * True when the row is an expert control: it sits on its room's Advanced page (W2, R.13b), not on the room page. The room's
     * Advanced row lists these rows by [title], and [SettingsSection.AdvancedContent] draws them.
     */
    val advanced: Boolean = false,
)

/**
 * One module's consent on the Network page (R.13b): the switches that let OpenScanner use the network for something that module
 * does (cloud sends on Wi-Fi only, language packs on mobile data). Each module contributes its own slice through
 * `@ContributesIntoSet(AppScope::class, binding<NetworkSlice>())`, so the Network page is composed from slices and no module edits
 * another module's preference.
 */
interface NetworkSlice {
    /** Lower sorts first. */
    val order: Int

    /** The heading the slice has on the Network page, read in the person's language. */
    @Composable
    fun title(): String

    /** The rows that search finds for this slice (its ids are unique across the app, as for [SettingsSection.entries]). */
    @Composable
    fun entries(): List<SettingEntry> = emptyList()

    /**
     * The slice's rows, read from the module's own state (rows draw only, no frame). [highlightEntryId] is the row a search result
     * named; a row that matches calls [settingsRowHighlight] on itself.
     */
    @Composable
    fun Content(modifier: Modifier, highlightEntryId: String?)
}

/** How long a row that a search result opened stays lit (R.13b). */
const val SETTINGS_ROW_HIGHLIGHT_MILLIS: Long = 1600L

/**
 * Where a room's page learns whether the row a search result named was found in one section (R.13b). A section's row calls
 * [settingsRowHighlight]; the row sets [located] when it is the one named. The page lights a whole section block only when no row of
 * that section was located, so a section that cannot give its row an id still shows where the result is.
 */
@Stable
class SettingsHighlight(val entryId: String?) {
    /** True once a row of the section has been the highlighted one. */
    var located: Boolean by mutableStateOf(false)
}

/** The highlight context a section's content reads. Null outside a room page or an Advanced page (nothing is highlighted there). */
val LocalSettingsHighlight = staticCompositionLocalOf<SettingsHighlight?> { null }

/**
 * Lights this row when [highlightEntryId] names [entryId] (R.13b): the row is brought into view and washed with the accent for
 * [SETTINGS_ROW_HIGHLIGHT_MILLIS], then the wash goes. Any other row does nothing. Rows that are found report it to the
 * [LocalSettingsHighlight] of their page, so the block fallback stays quiet.
 */
@Composable
fun Modifier.settingsRowHighlight(entryId: String, highlightEntryId: String?): Modifier {
    val highlight = LocalSettingsHighlight.current
    val matched = highlightEntryId != null && highlightEntryId == entryId
    val requester = remember { BringIntoViewRequester() }
    var lit by remember(highlightEntryId, entryId) { mutableStateOf(false) }
    LaunchedEffect(highlightEntryId, entryId) {
        if (matched) {
            highlight?.located = true
            requester.bringIntoView()
            lit = true
            delay(SETTINGS_ROW_HIGHLIGHT_MILLIS)
            lit = false
        }
    }
    return this
        .bringIntoViewRequester(requester)
        .clip(RoundedCornerShape(14.dp))
        .background(if (lit) OsTheme.colors.accentSoft else Color.Transparent)
}

/**
 * One section of the Settings screen (ADR-0014).
 *
 * Each feature contributes its own section, so Settings is assembled from contributions and never
 * edited when a feature appears. Since v1.1 the interface carries search keywords so the settings search can find a
 * section by name; since Milestone R (R.13) it also names its [group], lists its row-level [entries] and states its live
 * status line through [summary].
 */
interface SettingsSection {
    /** Stable id, used for state restoration and (later) settings search. */
    val id: String

    /** Lower sorts first. The shell reserves 0–99 for itself. */
    val order: Int

    /** The room of Settings this section is shown in (R.13). */
    val group: SettingsGroup

    /** The section's title; a string resource read at composition time. */
    @Composable
    fun title(): String

    /** Optional one-line explanation under the title. */
    @Composable
    fun subtitle(): String? = null

    /**
     * The rows of this section that search finds (R.13). Composable because each title is a string resource, which only a
     * composition can read in the owning module. A section with no row-level entries returns an empty list and is still
     * found by its title and [searchKeywords].
     */
    @Composable
    fun entries(): List<SettingEntry> = emptyList()

    /**
     * The live status line for this section, shown on its room's tile and page: the current state in plain words, read from
     * the section's own state, never a cached copy. Null when there is nothing to say.
     */
    @Composable
    fun summary(): String? = null

    /** Keywords that should match this section in settings search (v1.1+), used when [entries] is empty. */
    val searchKeywords: List<String> get() = emptyList()

    /**
     * The section's content on its room's page (R.13b): every row that is not [SettingEntry.advanced]. [highlightEntryId] is the
     * row a search result named, if it is on this section; a row that matches calls [settingsRowHighlight] on itself.
     */
    @Composable
    fun Content(modifier: Modifier, highlightEntryId: String?)

    /**
     * The section's expert rows, drawn on its room's Advanced page (R.13b, W2): the entries that are [SettingEntry.advanced]. Empty
     * by default, which is right for a section with no expert rows.
     */
    @Composable
    fun AdvancedContent(modifier: Modifier, highlightEntryId: String?) {
    }
}
