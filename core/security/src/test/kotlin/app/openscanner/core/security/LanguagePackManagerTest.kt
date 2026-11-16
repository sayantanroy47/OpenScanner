// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.security.MessageDigest

/** A download that cannot start leaves its pack failed, not downloading, and reports it as a failed download (FR-OCR-005). */
class LanguagePackManagerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dispatchers = object : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    private val model = ByteArray(2_000) { (it % 61).toByte() }
    private val yaml = "PostProcess:\n  character_dict:\n  - a\n".toByteArray()

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** A pack with no download address: installing it fails at once, so it can be left failed. */
    private val tiny = LanguagePack(
        id = "tiny",
        script = Script.LATIN,
        languageTags = listOf("xx"),
        files = listOf(
            PackFile(PackCatalogue.MODEL_FILE, urls = emptyList(), sha256 = sha(model), bytes = model.size.toLong()),
            PackFile(PackCatalogue.DICTIONARY_SOURCE_FILE, urls = emptyList(), sha256 = sha(yaml), bytes = yaml.size.toLong()),
        ),
    )

    private fun managerFor(
        store: PackStore,
        installer: PackInstaller,
        catalogue: List<LanguagePack>,
        scope: CoroutineScope,
    ) = LanguagePackManager(
        installer = installer,
        sideloader = PackSideloader(installer, store, dispatchers),
        store = store,
        dispatchers = dispatchers,
        catalogue = catalogue,
        scope = scope,
    )

    @Test
    fun `a pack with no download address fails cleanly and is not left downloading`() = runBlocking {
        val store = PackStore(folder.newFolder("models"))
        val egress = EgressClient(InMemoryEgressAuditLog(), dispatchers) { EgressConsent.DownloadsOnly }
        val installer = PackInstaller(egress, store, dispatchers, HttpsFetcher(requireTls = false))
        val broken = LanguagePack(
            id = "broken",
            script = Script.LATIN,
            languageTags = listOf("xx"),
            files = listOf(PackFile(PackCatalogue.MODEL_FILE, urls = emptyList(), sha256 = "0".repeat(64), bytes = 10)),
        )
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        try {
            val manager = managerFor(store, installer, listOf(broken), scope)

            val result = manager.install("broken")

            assertEquals(PackDownloadResult.Failed("error_download_failed"), result)
            assertEquals(PackState.FAILED, manager.registry.value.stateOf("broken"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a pack that failed to download is installed once its files are brought in`() = runBlocking {
        val store = PackStore(folder.newFolder("models"))
        val egress = EgressClient(InMemoryEgressAuditLog(), dispatchers) { EgressConsent.DownloadsOnly }
        val installer = PackInstaller(egress, store, dispatchers, HttpsFetcher(requireTls = false))
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        try {
            val manager = managerFor(store, installer, listOf(tiny), scope)
            assertEquals(PackDownloadResult.Failed("error_download_failed"), manager.install("tiny"))
            assertEquals(PackState.FAILED, manager.registry.value.stateOf("tiny"))

            val outcome = manager.sideload(
                listOf(
                    PackSideloader.Offered("m") { ByteArrayInputStream(model) },
                    PackSideloader.Offered("d") { ByteArrayInputStream(yaml) },
                ),
            )

            assertEquals(listOf("tiny"), outcome.installed)
            assertEquals(PackState.INSTALLED, manager.registry.value.stateOf("tiny"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a pack being downloaded is not removed under its own download`() = runBlocking {
        val store = PackStore(folder.newFolder("models"))
        val egress = EgressClient(InMemoryEgressAuditLog(), dispatchers) { EgressConsent.DownloadsOnly }
        val installer = PackInstaller(egress, store, dispatchers, HttpsFetcher(requireTls = false))
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        try {
            val manager = managerFor(store, installer, listOf(tiny), scope)
            manager.sideload(
                listOf(
                    PackSideloader.Offered("m") { ByteArrayInputStream(model) },
                    PackSideloader.Offered("d") { ByteArrayInputStream(yaml) },
                ),
            )
            manager.markQueued("tiny")

            val removed = manager.remove("tiny")

            assertFalse(removed.isSuccess)
            assertTrue(store.isInstalled(tiny))
            manager.markIdle("tiny")
            assertEquals(PackState.INSTALLED, manager.registry.value.stateOf("tiny"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a pack larger than the free space is refused before anything is fetched`() = runBlocking {
        val store = PackStore(folder.newFolder("models"))
        val egress = EgressClient(InMemoryEgressAuditLog(), dispatchers) { EgressConsent.DownloadsOnly }
        val installer = PackInstaller(egress, store, dispatchers, HttpsFetcher(requireTls = false))
        val huge = LanguagePack(
            id = "huge",
            script = Script.CJK,
            languageTags = listOf("zz"),
            files = listOf(
                PackFile(
                    PackCatalogue.MODEL_FILE, urls = listOf("https://x.invalid/huge"), sha256 = "0".repeat(64),
                    bytes =
                        Long.MAX_VALUE / 2,
                ),
            ),
        )

        assertEquals(PackDownloadResult.Failed("error_pack_no_space"), installer.install(huge))
        assertFalse(store.staging("huge").resolve(PackCatalogue.MODEL_FILE + ".part").exists())
    }
}
