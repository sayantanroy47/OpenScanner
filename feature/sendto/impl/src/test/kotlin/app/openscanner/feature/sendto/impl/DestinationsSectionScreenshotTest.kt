// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.feature.sendto.api.DestinationPolicy
import android.content.ComponentName
import app.openscanner.feature.sendto.api.RecentShareControl
import androidx.compose.ui.Modifier
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.security.EgressConsentWriter
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.feature.sendto.api.DestinationIds
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings > Destinations in the repo's screenshot matrix (phase 2.4). Baselines are not recorded in this pass: the
 * orchestrator's build records them.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DestinationsSectionScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun destinationsSettings() {
        val settings: TypedSettingsStore<SendToSettings> = settingsStore(
            SendToSettings(defaultFolderUri = "content://tree/receipts", autoExport = true),
        )
        val privacy = TypedSettingsStore(MemoryDataStore(PrivacySettings.Default), PrivacySettings.Default)
        val uploads = setOf(
            ScriptedDestination(id = DestinationIds.FOLDER, order = 10, labelText = "Save to a folder"),
            ScriptedDestination(id = DestinationIds.DRIVE, order = 30, labelText = "Google Drive"),
        )
        val recentApps = object : RecentShareControl {
            override suspend fun record(component: ComponentName) = Unit
            override suspend fun clear() = Unit
        }
        val factory = TestViewModelFactory(
            RecentAppsSettingsViewModel::class to { RecentAppsSettingsViewModel(recent = recentApps) },
            DestinationsSettingsViewModel::class to {
                DestinationsSettingsViewModel(
                    settings = settings,
                    privacy = privacy,
                    uploads = uploads,
                    queue = UploadQueueRepository(FakeUploadJobDao(), TestDispatchers(eager = true)),
                    navigator = RecordingNavigator(),
                    policy = DestinationPolicy.ALLOW_ALL,
                    profiles = profileStore(),
                    folders = noFolders(),
                    consentWriter = EgressConsentWriter { true },
                )
            },
        )
        screenshot.setContent {
            LocalViewModelFactoryProvider(factory) {
                DestinationsSection().Content(Modifier, null)
            }
        }
        screenshot.capture("destinations_settings")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
