package app.openscanner.app.shell

import app.openscanner.app.AppContainer
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.ui.SettingsSection
import app.openscanner.feature.document.impl.DocumentEntries
import app.openscanner.feature.document.impl.DocumentSession
import app.openscanner.feature.document.impl.DocumentSessionImpl
import app.openscanner.feature.library.impl.LibraryEntries
import app.openscanner.feature.settings.impl.AboutSection
import app.openscanner.feature.settings.impl.AppearanceSection
import app.openscanner.feature.settings.impl.SettingsEntries

/**
 * The shell's contribution points (IMPLEMENTATION PLAN 3.2).
 *
 * Every feature module publishes its navigation entries and its settings sections; the shell
 * collects them here. `app` is the only module allowed to know every feature, so this file is the
 * one place that names them, and it stays a list rather than a graph: each feature constructor says
 * what it needs and the container supplies it. Adding a feature is one line here plus one module.
 */
fun appContainerEntryInstallers(container: AppContainer): List<EntryInstaller> = listOf(
    LibraryEntries(
        navigator = container.navigator,
        repository = container.documentRepository,
        actions = container.documentActions,
        flagStore = container.flagStore,
    ),
    DocumentEntries(
        navigator = container.navigator,
        session = container.documentSession,
        repository = container.documentRepository,
        actions = container.documentActions,
    ),
    SettingsEntries(sections = settingsSections(container)),
    // The shell's own destinations: design gallery, licences, diagnostics, trash and camera.
    ShellEntries,
)

/** The settings sections the Settings screen renders, in the order each one asks for. */
fun settingsSections(container: AppContainer): List<SettingsSection> = listOf(
    AppearanceSection(container.settingsStoreFactory),
    AboutSection(),
)

/** The document session the document feature reads its navigation argument from. */
fun documentSession(): DocumentSession = DocumentSessionImpl()