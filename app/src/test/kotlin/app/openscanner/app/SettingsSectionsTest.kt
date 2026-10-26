// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import app.openscanner.app.shell.settingsSectionsOf
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.OpenScannerTheme
import app.openscanner.core.designsystem.theme.ThemeMode
import app.openscanner.core.designsystem.theme.ThemeRegistry
import app.openscanner.core.security.InMemoryEgressAuditLog
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.core.ui.SettingsGroup
import app.openscanner.core.ui.SettingsSection
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every Settings section the app actually contributes renders (M1 task 1.2-07).
 *
 * ## Why this test had to be written
 *
 * `SettingsScreenshotTest` in `feature:settings:impl` photographs the screen with **stub sections**, and its
 * KDoc claimed that "`SettingsSectionsPlaceholderTest` below is the exception and covers the real list". That
 * class did not exist — the comment named a test that was never written, so **nothing rendered the app's real
 * sections** and the claim was false in the one place a reader would have trusted it.
 *
 * The gap matters more now than it did: 1.2-07 adds two sections that are contributed by *other* modules
 * (`ScanningSection` from `feature:camera:impl`, `RecognitionSection` from `feature:document:impl`), and each
 * builds its own ViewModel through `osViewModel`. A ViewModel whose dependencies Metro cannot resolve throws
 * `MissingBinding` **when the section renders** — which is when the user scrolls to it. A screenshot of the top
 * of the Settings screen would never see it, and the build stays green either way.
 *
 * It lives in `app` because that is the only module that may see `settingsSectionsOf` *and* every
 * `feature:*:impl`: `checkModuleGraph` forbids `feature-settings-impl` from reaching another feature's impl,
 * which is exactly the rule that keeps this list assembled in the composition root.
 *
 * ## What it does and does not cover
 *
 * It renders every section end to end — title, subtitle and content — through the **real** ViewModel factory,
 * so a `MissingBinding`, a missing string resource or a null dereference fails here. It does **not** compare
 * pixels: appearance is `SettingsScreenshotTest`'s job, and duplicating it would mean two baselines to
 * re-record for every theme change.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsSectionsTest {
    @get:Rule
    val compose = createComposeRule()

    // One container, shared by the graph and the sections: a second would open the same DataStore files twice, which
    // DataStore refuses. The ledger is in memory because Room's bundled SQLite has no host-JVM library.
    private val container: AppContainer by lazy {
        AppContainer(ApplicationProvider.getApplicationContext<Application>(), InMemoryEgressAuditLog())
    }

    private val graph: AppGraph by lazy { createAppGraph(container) }

    private fun sections(): List<SettingsSection> =
        settingsSectionsOf(container)

    @Test
    fun `the app contributes the sections the design board lists`() {
        val ids = sections().map { it.id }

        // The board's Settings screen, in order: Appearance, Scanning, Text recognition, Privacy, About - and, from M1 1.24,
        // Performance between Privacy and About.
        // Asserted as a set rather than a list because the *order* is each section's `order` field and is
        // checked separately below — here the question is only whether each one is present at all.
        listOf("appearance", "scanning", "recognition", "privacy", "performance", "about").forEach { expected ->
            assertTrue(
                expected in ids,
                "Settings must contribute a `$expected` section. Present: $ids. Scanning (1.2-07) comes from " +
                    "`feature:camera:impl` and Text recognition from `feature:document:impl`, so a missing " +
                    "one means a module stopped contributing rather than the screen losing a row.",
            )
        }
    }

    @Test
    fun `the sections order themselves and none collides`() {
        val all = sections()
        val orders = all.map { it.order }

        assertEquals(
            orders.size,
            orders.distinct().size,
            "Two sections claim the same `order`, so their relative position depends on list order and would " +
                "change when a module is added. Orders: ${all.map { "${it.id}=${it.order}" }}",
        )
        assertEquals(
            listOf(100, 150, 170, 175, 177, 180, 190, 200, 210, 220, 230, 235, 250, 900),
            orders.sorted(),
            "The board's own order (SettingsLight, `gen.js`) is Scanning, Text recognition, Appearance, Privacy, Privacy and security, " +
                "This phone, About; M2-M6 add Naming (170), the review inbox (175), Rules (177), Destinations (180), Storage (230) " +
                "and Versions (235) between them; M7 adds Backup (190) and Automation (240), and the managed-device section (205) " +
                "shows only on a managed device. The shell reserves 0-99 for itself.",
        )
    }

    @Test
    fun `every section sits in the room the plan gives it, and every room has a section`() {
        // The five rooms of Settings (R.13, D13): each section's group, as the Settings plan (06-settings.md) assigns it.
        val expected = mapOf(
            "appearance" to SettingsGroup.LOOK,
            "performance" to SettingsGroup.LOOK,
            "about" to SettingsGroup.LOOK,
            "scanning" to SettingsGroup.SCANNING,
            "recognition" to SettingsGroup.SCANNING,
            "naming" to SettingsGroup.LIBRARY,
            "suggestions" to SettingsGroup.LIBRARY,
            "rules" to SettingsGroup.LIBRARY,
            "storage" to SettingsGroup.LIBRARY,
            "versions" to SettingsGroup.LIBRARY,
            "destinations" to SettingsGroup.SENDING,
            "backup" to SettingsGroup.SENDING,
            "privacy" to SettingsGroup.PRIVACY,
            "app_lock" to SettingsGroup.PRIVACY,
            "enterprise" to SettingsGroup.PRIVACY,
        )
        val all = sections()
        all.forEach { section ->
            assertTrue(section.id in expected, "Section `${section.id}` is not in the Settings plan's list of rooms.")
            assertEquals(expected[section.id], section.group, "Section `${section.id}` is in the wrong room.")
        }
        assertEquals(
            SettingsGroup.entries.toSet(),
            all.map { it.group }.toSet(),
            "Every one of the five rooms needs at least one section, or its tile opens an empty page.",
        )
    }

    @Test
    fun `every section renders its content without throwing`() {
        // **The assertion this class exists for.** Each section builds its own ViewModel on first composition,
        // so rendering it is what proves Metro can satisfy it — a `MissingBinding` is thrown here or not at all.
        //
        // All sections go into **one** composition rather than a loop of `setContent` calls, because
        // `setContent` may only be called once per rule (`has already set content`). One composition is also
        // the honest model: this is what the Settings screen does.
        // Destinations, Rules and the review inbox's row read from Room as they open, and the app's database needs the bundled SQLite (FTS5),
        // which has no host-JVM library: their flows throw here and nowhere else. Their view models are built by their own modules'
        // tests (DestinationsSettingsViewModel, RuleRepository), and the device lane renders them.
        val all = sections().filterNot { it.id in NEEDS_THE_DATABASE }
        assertTrue(all.isNotEmpty(), "no sections to render, so this test measures nothing")

        compose.setContent {
            // The theme is required, and its absence was a defect in *this* test rather than in the sections:
            // every design-system component reads `OsTheme`, whose `LocalOsTheme` is a
            // `staticCompositionLocalOf` that throws "No OsTheme provided" rather than rendering a default. The
            // screenshot lane gets it from `OsScreenshotRule`; here it has to be explicit.
            OpenScannerTheme(
                themeMode = ThemeMode.LIGHT,
                themeFamily = ThemeRegistry.QUIET_GLASS,
                glassTier = GlassTier.FULL,
                reduceMotion = false,
                forceDark = false,
            ) {
                LocalViewModelFactoryProvider(graph.metroViewModelFactory) {
                    Column {
                        all.forEach { section -> SectionBody(section) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** Calls both string hooks and the content, which is everything the screen calls. */
    @Composable
    private fun SectionBody(section: SettingsSection) {
        // `title()` and `subtitle()` are composable and read string resources; a missing resource is a crash at
        // composition rather than at build time, so calling them is part of the check.
        section.title()
        section.subtitle()
        // The row entries (search) and the live status line (the room's tile) are read by the root and by search (R.13).
        section.entries()
        section.summary()
        section.Content(Modifier, null)
        section.AdvancedContent(Modifier, null)
    }
}

/** The sections whose content reads the database as it opens; see `every section renders its content without throwing`. */
private val NEEDS_THE_DATABASE = setOf("destinations", "rules", "suggestions")
