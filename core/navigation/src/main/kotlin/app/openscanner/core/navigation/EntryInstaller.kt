// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.navigation

import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirectiveWithTwoPanesOnMediumWidth
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.serialization.NavBackStackSerializer
import androidx.navigation3.ui.NavDisplay
import androidx.savedstate.serialization.SavedStateConfiguration
import kotlinx.serialization.PolymorphicSerializer
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

/**
 * The navigation seam (ADR-0014).
 *
 * Each feature installs its own entries for its own keys; `app` never lists screens, so adding a
 * feature adds no code to the navigation host.
 */
interface EntryInstaller {
    fun EntryProviderScope<NavKey>.install()

    /**
     * The order this installer's entries are registered in. Only matters when two features claim the
     * same key, which the app never does; it exists so the shell's list is deterministic.
     */
    val order: Int get() = 0
}

/**
 * The navigation host: one `EntryProvider` built from every registered [EntryInstaller], rendering
 * the current back stack (ARD §6: single activity, Navigation 3, saveable back stack).
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun OpenScannerNavHost(
    backStack: NavBackStack<NavKey>,
    installers: List<EntryInstaller>,
    modifier: Modifier = Modifier,
) {
    // Medium and expanded windows put a list and its detail side by side (FR-UX-008). The directive is the
    // Material-recommended one with two panes on medium width too, and it keeps panes off a vertical hinge. A
    // compact window gets one pane, so the strategy declines every stack and the host draws the top entry alone.
    val directive = calculatePaneScaffoldDirectiveWithTwoPanesOnMediumWidth(currentWindowAdaptiveInfoV2())
    NavDisplay(
        backStack = backStack,
        modifier = modifier,
        sceneStrategies = listOf(rememberListDetailSceneStrategy(directive = directive)),
        // Each entry gets its own ViewModelStore, cleared when the entry leaves the stack. Without it every screen's ViewModel
        // belonged to the activity and outlived the screen: the import sheet reopened on the last import's "Imported 1 page", and
        // the camera reopened on a session that had been discarded.
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
        ),
        entryProvider = entryProvider<NavKey> {
            installers.forEach { installer -> with(installer) { install() } }
        },
    )
}

/**
 * Registers every route so the back stack survives process death and configuration changes with
 * Navigation 3's own serializer. A feature with argument-carrying routes adds its key here (its
 * `api` module owns the route; this list only teaches the navigation core how to serialise it).
 */
val AppRouteSerializers: SerializersModule = SerializersModule {
    polymorphic(NavKey::class) {
        subclass(LibraryRoute::class)
        subclass(SearchRoute::class)
        subclass(TimelineRoute::class)
        subclass(CameraRoute::class)
        subclass(SettingsRoute::class)
        subclass(SettingsSectionRoute::class)
        subclass(DesignGalleryRoute::class)
        subclass(LicensesRoute::class)
        subclass(RuleEditRoute::class)
        subclass(RuleLogRoute::class)
        subclass(TrashRoute::class)
        subclass(AllToolsRoute::class)
        subclass(PdfCopyRoute::class)
        subclass(ConvertFileRoute::class)
        subclass(SettingsGroupRoute::class)
        subclass(SettingsSearchRoute::class)
        subclass(SheetsAndLabelsRoute::class)
        subclass(SettingsAdvancedRoute::class)
        subclass(SettingsNetworkRoute::class)
        subclass(AutomationsRoute::class)
        subclass(AutomationEditRoute::class)
        subclass(AutomationLogRoute::class)
        subclass(AutomationOtherAppsRoute::class)
        subclass(AutomationOtherAppsAdvancedRoute::class)
        subclass(DocumentRoute::class)
        subclass(ViewerRoute::class)
        subclass(ExternalViewerRoute::class)
        subclass(EditorRoute::class)
        subclass(ShareRoute::class)
        subclass(SendingRoute::class)
        subclass(SearchResultsRoute::class)
        subclass(PageViewerRoute::class)
        subclass(BarcodeHistoryRoute::class)
        subclass(ImportRoute::class)
        subclass(ReturnRoute::class)
        subclass(DiagnosticsRoute::class)
        subclass(CrashReportRoute::class)
        subclass(OnboardingRoute::class)
        subclass(IdPhotoRoute::class)
        subclass(TableRoute::class)
        subclass(VerifyRoute::class)
        subclass(LedgerRoute::class)
        subclass(ExpenseReportRoute::class)
        subclass(ExpenseRoute::class)
        subclass(WarrantiesRoute::class)
        subclass(WarrantyRoute::class)
        subclass(ReceiptReadRoute::class)
        subclass(InvoiceFileRoute::class)
        subclass(ShelfRoute::class)
        subclass(CardRoute::class)
        subclass(PeopleRoute::class)
        subclass(PersonRoute::class)
        subclass(KitsRoute::class)
        subclass(KitRoute::class)
        subclass(NotesRoute::class)
        subclass(StorageRoute::class)
        subclass(InboxRoute::class)
        subclass(PdfOrganizeRoute::class)
        subclass(PdfMergeRoute::class)
        subclass(PdfSplitRoute::class)
        subclass(PdfCompressRoute::class)
        subclass(PdfProtectRoute::class)
        subclass(PdfUnlockRoute::class)
        subclass(PdfWorkbenchRoute::class)
        subclass(PdfExpertCompressRoute::class)
        subclass(PdfContentEditRoute::class)
        subclass(PdfFillSignRoute::class)
        subclass(PdfFormDesignerRoute::class)
        subclass(ToolsRoute::class)
        subclass(ImagesToPdfRoute::class)
        subclass(PdfToImagesRoute::class)
        subclass(PdfToOfficeRoute::class)
        subclass(PdfStructureRoute::class)
        subclass(ArchivalImagesRoute::class)
        subclass(FlowToPdfRoute::class)
        subclass(SmartFolderRoute::class)
        subclass(DocumentHistoryRoute::class)
        subclass(RecipesRoute::class)
        subclass(RecipeEditRoute::class)
        subclass(RecipeRunSetupRoute::class)
        subclass(RecipeRunRoute::class)
        subclass(ProfileEditorRoute::class)
        subclass(SharePointLibraryRoute::class)
        subclass(OneNoteSectionRoute::class)
        subclass(MigrationImportRoute::class)
        subclass(LibraryExportRoute::class)
        subclass(TransferRoute::class)
        subclass(BackupRoute::class)
    }
}

/** The configuration `rememberAppBackStack` needs. */
val AppSavedStateConfiguration: SavedStateConfiguration = SavedStateConfiguration {
    serializersModule = AppRouteSerializers
}

/**
 * The app's saveable back stack (Try it step 4 in Phase 0: kill the app, reopen, the back stack is
 * restored).
 */
@Composable
fun rememberAppBackStack(start: NavKey): NavBackStack<NavKey> = rememberSerializable(
    configuration = AppSavedStateConfiguration,
    serializer = NavBackStackSerializer(PolymorphicSerializer(NavKey::class)),
) {
    NavBackStack(start)
}

/** A stack built from explicit keys; used by the Scan orb path and by tests. */
fun backStackOf(vararg keys: NavKey): NavBackStack<NavKey> = NavBackStack(*keys)
