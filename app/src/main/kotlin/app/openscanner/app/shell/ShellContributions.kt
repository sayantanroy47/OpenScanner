// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import app.openscanner.app.AppContainer
import app.openscanner.capture.barcode.barcodeCaptureMode
import app.openscanner.capture.book.bookCaptureMode
import app.openscanner.capture.book.bookRtlCaptureMode
import app.openscanner.capture.document.documentCaptureMode
import app.openscanner.capture.idcard.idCardCaptureMode
import app.openscanner.capture.receipt.receiptCaptureMode
import app.openscanner.capture.whiteboard.whiteboardCaptureMode
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LicensesRoute
import app.openscanner.core.ui.SettingsSection
import app.openscanner.feature.camera.contract.CaptureMode
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.impl.CameraEntries
import app.openscanner.feature.document.impl.DocumentEntries
import app.openscanner.feature.editor.impl.EditorEntries
import app.openscanner.feature.library.impl.LibraryEntries
import app.openscanner.feature.search.impl.SearchEntries
import app.openscanner.feature.sendto.impl.SendToEntries
import app.openscanner.feature.settings.impl.AboutSection
import app.openscanner.feature.settings.impl.AppearanceSection
import app.openscanner.feature.settings.impl.PrivacySection
import app.openscanner.feature.settings.impl.SettingsEntries

/**
 * The shell's contribution points (ADR-0014).
 *
 * Every feature module publishes its navigation entries, its settings sections and its capture
 * modes; the shell collects them here. `app` is the only module allowed to know every feature, so
 * this file is the one place that names them, and it stays a list rather than a graph: each feature
 * constructor says what it needs and the container supplies it. Adding a capture mode is one entry
 * in [captureModes] plus one module - the camera core does not change.
 *
 * ## The first list is going away, one entry at a time (1.1-19)
 *
 * [contributedInstallers] comes from `AppGraph`'s multibinding rather than from this file. Metro's
 * `@ContributesIntoSet` finds a contribution at compile time, so a feature no longer has to be added here
 * to be reachable — *"add, don't edit"*, which this list has never actually delivered for navigation.
 *
 * The remaining installers are hand-listed because contributing one means its dependencies exist in the
 * graph first: each takes an `AppNavigator` plus a repository, an actions object or a registry, and those
 * bindings live in [app.openscanner.app.AppContainer]. They move as the container moves.
 *
 * ## Why [requireContributed] exists
 *
 * A contribution that the graph fails to collect is **a screen that silently does not exist** — the app
 * builds, launches, and navigates nowhere. That is the failure mode this whole mechanism trades for, so it
 * is checked rather than assumed: the assertion runs in the debug flavour only, where somebody will see it.
 */
fun appContainerEntryInstallers(
    container: AppContainer,
    contributedInstallers: List<EntryInstaller>,
): List<EntryInstaller> {
    requireContributed(contributedInstallers, "ShellEntries")
    return listOf(
        SearchEntries(
            navigator = container.navigator,
            searchProvider = container.searchProvider,
            actions = container.documentActions,
        ),
        LibraryEntries(
            navigator = container.navigator,
            repository = container.documentRepository,
            actions = container.documentActions,
        ),
        CameraEntries(
            navigator = container.navigator,
            persistence = container.capturePersistence,
            repository = container.documentRepository,
            actions = container.documentActions,
            modes = container.captureModes,
            detectors = container.detectorRegistry,
        ),
        EditorEntries(
            navigator = container.navigator,
            repository = container.documentRepository,
            renderer = container.pageRenderer,
            filters = container.filterRegistry.all,
        ),
        SendToEntries(
            navigator = container.navigator,
            repository = container.documentRepository,
            exportDocument = container.exportDocument,
        ),
        DocumentEntries(
            navigator = container.navigator,
            session = container.documentSession,
            repository = container.documentRepository,
            actions = container.documentActions,
        ),
        SettingsEntries(
            sections = settingsSections(container),
            navigator = container.navigator,
        ),
        // The shell's own destination. Contributed, not named: see this function's KDoc.
        *contributedInstallers.toTypedArray(),
    )
}

/**
 * Fails in debug when a contribution the shell depends on did not arrive.
 *
 * Silent in release, deliberately: a missing contribution there is a working app with one absent screen,
 * and throwing would turn it into a crash at launch — strictly worse for the user and no more informative
 * than what a debug build already tells a developer.
 */
private fun requireContributed(installers: List<EntryInstaller>, name: String) {
    if (!app.openscanner.core.flags.BuildFlags.isDebug) return
    check(installers.isNotEmpty()) {
        "AppGraph contributed no EntryInstallers, so $name and every other contributed destination is " +
            "unreachable. The likely cause is that the graph was built before Metro's contributions were " +
            "generated, or that `createAppGraph()` was not called at all."
    }
}

/**
 * Every capture mode this build ships, in the order the camera offers them.
 *
 * Phase 3 registers Document; Phase 8 adds ID card, book, whiteboard, receipt and barcode as five
 * more entries and five more modules.
 */
fun captureModes(): List<CaptureMode> = listOf(
    documentCaptureMode,
    bookCaptureMode,
    bookRtlCaptureMode,
    idCardCaptureMode,
    whiteboardCaptureMode,
    receiptCaptureMode,
    barcodeCaptureMode,
)

/** The registry the camera reads; built once per container. */
fun captureModeRegistry(): CaptureModeRegistry = CaptureModeRegistry(captureModes())

/** The settings sections the Settings screen renders, in the order each one asks for. */
fun settingsSections(container: AppContainer): List<SettingsSection> = listOf(
    AppearanceSection(container.settingsStoreFactory),
    PrivacySection(
        auditLog = container.egressAuditLog,
        languagePacks = container.languagePacks,
        onConsentChange = container::setEgressConsent,
    ),
    AboutSection(onOpenLicenses = { container.navigator.goTo(LicensesRoute) }),
)
