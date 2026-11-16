// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import app.openscanner.app.AppContainer
import app.openscanner.app.result.ReturnEntries
import app.openscanner.capture.barcode.barcodeCaptureMode
import app.openscanner.capture.book.bookCaptureMode
import app.openscanner.capture.book.bookRtlCaptureMode
import app.openscanner.capture.businesscard.businessCardCaptureMode
import app.openscanner.capture.document.documentCaptureMode
import app.openscanner.capture.evidence.evidenceCaptureMode
import app.openscanner.capture.idcard.idCardCaptureMode
import app.openscanner.capture.passport.passportCaptureMode
import app.openscanner.capture.photo.idPhotoCaptureMode
import app.openscanner.capture.photo.photoCaptureMode
import app.openscanner.capture.receipt.longCaptureMode
import app.openscanner.capture.receipt.receiptCaptureMode
import app.openscanner.capture.table.tableCaptureMode
import app.openscanner.capture.textgrab.textGrabCaptureMode
import app.openscanner.capture.whiteboard.whiteboardCaptureMode
import app.openscanner.core.enterprise.EnterpriseSection
import app.openscanner.core.navigation.AutomationOtherAppsRoute
import app.openscanner.core.navigation.BackupRoute
import app.openscanner.core.navigation.CrashReportRoute
import app.openscanner.core.navigation.DiagnosticsRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.InboxRoute
import app.openscanner.core.navigation.LicensesRoute
import app.openscanner.core.navigation.SettingsNetworkRoute
import app.openscanner.core.navigation.SheetsAndLabelsRoute
import app.openscanner.core.navigation.StorageRoute
import app.openscanner.core.ui.SettingsSection
import app.openscanner.feature.applock.impl.AppLockSection
import app.openscanner.feature.backup.impl.BackupSection
import app.openscanner.feature.camera.contract.CaptureMode
import app.openscanner.feature.camera.contract.CaptureModeRegistry
import app.openscanner.feature.camera.impl.settings.ScanningSection
import app.openscanner.feature.document.impl.settings.RecognitionSection
import app.openscanner.feature.history.impl.VersionRetentionSection
import app.openscanner.feature.inbox.impl.InboxSettingsSection
import app.openscanner.feature.rules.impl.RulesSection
import app.openscanner.feature.sendto.impl.DestinationsSection
import app.openscanner.feature.settings.impl.AboutSection
import app.openscanner.feature.settings.impl.AppearanceSection
import app.openscanner.feature.settings.impl.NamingSection
import app.openscanner.feature.settings.impl.PerformanceSection
import app.openscanner.feature.settings.impl.PrivacySection
import app.openscanner.feature.settings.impl.StorageSection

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
    requireContributed(contributedInstallers, "the contributed installers")
    // The return screen needs the scan request this activity is serving, which only the container holds (1.13-05).
    return (contributedInstallers + ReturnEntries(container)).sortedBy { it.order }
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
    idCardCaptureMode,
    documentCaptureMode,
    bookCaptureMode,
    bookRtlCaptureMode,
    whiteboardCaptureMode,
    receiptCaptureMode,
    longCaptureMode,
    businessCardCaptureMode,
    passportCaptureMode,
    barcodeCaptureMode,
    textGrabCaptureMode,
    photoCaptureMode,
    idPhotoCaptureMode,
    tableCaptureMode,
    evidenceCaptureMode,
)

/** The registry the camera reads; built once per container. */
fun captureModeRegistry(): CaptureModeRegistry = CaptureModeRegistry(captureModes(), defaultId = "document")

/** The settings sections the Settings screen renders, in the order each one asks for. */
fun settingsSectionsOf(container: AppContainer): List<SettingsSection> = listOfNotNull(
    // Ordered by each section's own `order`: Appearance 10, Scanning 100, Text recognition 150, Privacy 210,
    // Privacy and security 220 (the app lock, FR-SEC-004), About 900. The list is unsorted because the screen sorts it — that is what `SettingsSection.order` is
    // for, and what lets a feature module contribute a section without `app` knowing where it goes.
    //
    // **Two are contributed by feature modules** (1.2-07), each because it owns the behaviour those rows
    // control: `ScanningSection` by `feature:camera:impl` (the capture pipeline reads `ScanningSettings`) and
    // `RecognitionSection` by `feature:document:impl` (it owns the recognised-text panel). They are constructed
    // here rather than `@ContributesIntoSet` because a `SettingsSection` is a *value* the screen renders in
    // order and not a binding — and neither takes anything, so there is nothing to inject.
    AppearanceSection(),
    // The separator sheet and the numbered labels print from Sheets and labels (R.13), which the Scanning room links to.
    ScanningSection(onOpenSheets = { container.navigator.goTo(SheetsAndLabelsRoute) }),
    RecognitionSection(onOpenNetwork = { container.navigator.goTo(SettingsNetworkRoute()) }),
    NamingSection(),
    // The review inbox's row (M6 6.1): the count of suggestions waiting, and the way into the inbox.
    InboxSettingsSection(
        pendingCount = container.suggestionRepository.observePendingCount(),
        onOpen = { container.navigator.goTo(InboxRoute) },
    ),
    RulesSection(),
    DestinationsSection(
        onOpenNetwork = { container.navigator.goTo(SettingsNetworkRoute()) },
        onOpenAutomationApps = { container.navigator.goTo(AutomationOtherAppsRoute) },
    ),
    // Encrypted backup and restore, now or on a schedule (M7 7.3, FR-SND-013).
    BackupSection(onOpenBackup = { container.navigator.goTo(BackupRoute()) }),
    // What the organisation enforces (M7 7.6, FR-INT-004): only on a managed device or in a work profile.
    EnterpriseSection(container.enterprisePolicy, container.workProfile, container.egressAuditLog)
        .takeIf { EnterpriseSection.isShown(container.enterprisePolicy.value, container.workProfile) },
    PrivacySection(
        onOpenNetwork = { container.navigator.goTo(SettingsNetworkRoute()) },
        onOpenCrashReports = { container.navigator.goTo(CrashReportRoute) },
    ),
    // The automation API's switch and key (M7 7.5, FR-WFL-004).
    AppLockSection(),
    PerformanceSection(),
    StorageSection(
        onOpenStorage = { container.navigator.goTo(StorageRoute) },
        usageBytes = { container.storageRepository.usage().totalBytes },
    ),
    // The "Keep versions" choice for the version history (FR-LIB-012), beside the storage it saves.
    VersionRetentionSection(),
    AboutSection(
        onOpenLicenses = { container.navigator.goTo(LicensesRoute) },
        onOpenDiagnostics = { container.navigator.goTo(DiagnosticsRoute) },
    ),
)
