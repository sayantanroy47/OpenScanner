// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.feature.sendto.api.DestinationPolicy
import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import androidx.test.core.app.ApplicationProvider
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.privacy.PrivacySettings
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.navigation.AppNavigator
import app.openscanner.core.navigation.SendingRoute
import app.openscanner.core.security.EgressConsent
import app.openscanner.core.security.EgressConsentWriter
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.DestinationIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The Destinations settings' rules: every change is saved, a connection turns the destinations consent on, and Sending opens. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DestinationsSettingsViewModelTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var settings: TypedSettingsStore<SendToSettings>
    private lateinit var privacy: TypedSettingsStore<PrivacySettings>
    private lateinit var navigator: RecordingNavigator
    private lateinit var consentChanges: MutableList<EgressConsent>
    private lateinit var drive: ScriptedDestination

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        settings = settingsStore()
        privacy = TypedSettingsStore(MemoryDataStore(PrivacySettings.Default), PrivacySettings.Default)
        navigator = RecordingNavigator()
        consentChanges = mutableListOf()
        drive = ScriptedDestination(id = DestinationIds.DRIVE, order = 30, labelText = "Google Drive")
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(vararg destinations: ScriptedDestination): DestinationsSettingsViewModel =
        DestinationsSettingsViewModel(
            settings = settings,
            privacy = privacy,
            uploads = setOf(*destinations),
            queue = UploadQueueRepository(FakeUploadJobDao(), TestDispatchers(eager = true)),
            navigator = navigator,
            policy = DestinationPolicy.ALLOW_ALL,
            profiles = profileStore(),
            folders = noFolders(),
            consentWriter = EgressConsentWriter { consent ->
                consentChanges += consent
                true
            },
        )

    @Test
    fun `turning auto-export on is saved`() = runBlocking {
        val vm = viewModel(drive)
        vm.setFolder("content://tree/receipts")
        vm.setAutoExport(true)
        assertTrue(settings.get().autoExport)
    }

    @Test
    fun `choosing no folder turns auto-export off with it`() = runBlocking {
        val vm = viewModel(drive)
        vm.setFolder("content://tree/receipts")
        vm.setAutoExport(true)
        vm.setFolder(null)
        assertEquals(null, settings.get().defaultFolderUri)
        assertFalse(settings.get().autoExport)
    }

    @Test
    fun `inbox mode, the format and the network rules are each saved on their own`() = runBlocking {
        val vm = viewModel(drive)
        vm.setInboxMode(true)
        vm.setSendFormat(ExportFormat.ZIP)
        vm.setWifiOnly(false)
        vm.setChargingOnly(true)
        val saved = settings.get()
        assertTrue(saved.inboxMode)
        assertEquals("zip", saved.sendFormat)
        assertFalse(saved.wifiOnly)
        assertTrue(saved.chargingOnly)
    }

    @Test
    fun `the folder sent documents move to is saved, and clearing it goes back to the default`() = runBlocking {
        val vm = viewModel(drive)
        vm.setInboxMode(true)
        vm.setInboxFolder("f-sent")
        assertEquals("f-sent", settings.get().inboxFolderId)
        vm.setInboxFolder(null)
        assertEquals(null, settings.get().inboxFolderId)
        assertTrue("the old switch still means move", settings.get().inboxMode)
    }

    @Test
    fun `the email fields are saved as the person types them`() = runBlocking {
        val vm = viewModel(drive)
        vm.setEmailRecipient("office@example.org")
        vm.setEmailSelfAddress("me@example.org")
        vm.setEmailSubject("{title}")
        vm.setEmailBody("Attached: {title}\nPages: {pages}")
        val saved = settings.get()
        assertEquals("office@example.org", saved.emailRecipient)
        assertEquals("me@example.org", saved.emailSelfAddress)
        assertEquals("{title}", saved.emailSubject)
        assertEquals("Attached: {title}\nPages: {pages}", saved.emailBody)
    }

    @Test
    fun `beginning a connection turns the destinations consent on when only downloads were allowed`() = runBlocking {
        val vm = viewModel(drive)
        vm.connect(context, DestinationIds.DRIVE)
        assertEquals(listOf(EgressConsent.Destinations), consentChanges)
    }

    @Test
    fun `a connection does not lower a report consent the person already gave`() = runBlocking {
        privacy.update { it.copy(consent = EgressConsent.DownloadsAndReports.name) }
        val vm = viewModel(drive)
        vm.connect(context, DestinationIds.DRIVE)
        assertTrue(consentChanges.isEmpty())
    }

    @Test
    fun `a connection for a destination this build does not have starts nothing`() = runBlocking {
        val vm = viewModel(drive)
        assertEquals(null, vm.connect(context, "nowhere"))
        assertTrue(consentChanges.isEmpty())
    }

    @Test
    fun `opening Sending goes to the Sending list`() {
        viewModel(drive).openSending()
        assertEquals(listOf<NavKey>(SendingRoute), navigator.visited)
    }

    @Test
    fun `the account list leaves out the folder, which needs no account`() = runBlocking {
        val folder = ScriptedDestination(id = DestinationIds.FOLDER, order = 10)
        val vm = viewModel(folder, drive)
        val accounts = vm.state.first { it.accounts.isNotEmpty() }.accounts.map { it.id }
        assertEquals(listOf(DestinationIds.DRIVE), accounts)
    }
}

/** Records where a screen asked to go. The rules here only ever navigate forward to the Sending list. */
internal class RecordingNavigator : AppNavigator {
    val visited = mutableListOf<NavKey>()

    override val current: NavKey? get() = visited.lastOrNull()
    override val canGoBack: Boolean get() = visited.size > 1

    override fun attach(backStack: NavBackStack<NavKey>) = Unit

    override fun goTo(key: NavKey) {
        visited += key
    }

    override fun replaceTop(key: NavKey) {
        visited += key
    }

    override fun replaceAll(vararg keys: NavKey) {
        visited += keys
    }

    override fun popToRoot() = Unit

    override fun popUpTo(key: NavKey) = Unit

    override fun back(): Boolean = false
}

/** An intent destination with its label and hand-off left simple, for tests that only count what is listed. */
internal class FakeIntentDestination(
    override val id: String,
    override val order: Int,
) : app.openscanner.feature.sendto.api.IntentDestination {
    override val icon: ImageVector get() = OsIcons.Share

    override fun label(context: Context): String = id

    override suspend fun intent(
        context: Context,
        message: app.openscanner.feature.sendto.api.MessageContext,
    ): android.content.Intent = android.content.Intent(android.content.Intent.ACTION_SEND)
}
