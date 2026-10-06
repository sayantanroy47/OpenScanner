package app.openscanner.app.shell

import app.openscanner.core.navigation.EntryInstaller
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Multibinds

/**
 * The shell's entry points into the dependency graph (IMPLEMENTATION_PLAN §3.2).
 *
 * Metro aggregates every `@ContributesIntoSet(AppScope::class)` contribution into these sets, so
 * the shell never lists screens or settings sections: a feature contributes one and it appears.
 * That is what makes the Phase 0 exit gate ("add a feature module and its screen shows up with no
 * edits outside that module") true.
 */
@ContributesTo(AppScope::class)
interface ShellContributions {
    /** Every feature's navigation entries. */
    @Multibinds(allowEmpty = true)
    val entryInstallerSet: Set<EntryInstaller>

    /** Every feature's settings section; the Settings screen renders them in order (FR-UX-001). */
    @Multibinds(allowEmpty = true)
    val settingsSectionSet: Set<app.openscanner.core.ui.SettingsSection>
}

/** The installers the navigation host renders. */
val app.openscanner.app.AppGraph.entryInstallers: List<EntryInstaller>
    get() = entryInstallerSet.sortedBy { it.order }

/** The settings sections the Settings screen renders, in the order each one asks for. */
val app.openscanner.app.AppGraph.settingsSections: List<app.openscanner.core.ui.SettingsSection>
    get() = settingsSectionSet.sortedBy { it.order }
