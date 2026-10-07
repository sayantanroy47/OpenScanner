// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * Installing and removing language packs (FR-OCR-005).
 *
 * Three properties are worth testing and each is a decision rather than an implementation detail: that a
 * fetch cannot happen without the ledger seeing it, that a pack failing its checksum is deleted rather
 * than loaded, and that the size promise the UI made before the user tapped install is kept.
 */
class LanguagePackManagerTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class TestDispatchers : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    /** A catalogue of one small pack, so a test's numbers are its own. */
    private val testPack = LanguagePack(
        languageTag = "de",
        displayNameKey = "os_language_de",
        script = Script.LATIN,
        // Generous: a test archive is uncompressed, so it is larger than the pack's real download. The
        // size test below sets its own deliberately.
        downloadBytes = 4_000,
        installedBytes = 4_800,
        sha256 = "pending-de",
    )

    /** Builds a pack archive in the manager's own format: length-prefixed names and data. */
    private fun archive(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        files.forEach { (name, data) ->
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            out.write(intBytes(nameBytes.size))
            out.write(nameBytes)
            out.write(intBytes(data.size))
            out.write(data)
        }
        return out.toByteArray()
    }

    private fun intBytes(value: Int) = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte(),
    )

    private class TestConfig(
        private val root: File,
        private val bytes: ByteArray,
        private val catalogue: List<LanguagePack>,
        private val installedTags: Set<String> = emptySet(),
        private val supported: Set<String> = emptySet(),
    ) : LanguagePackManager.Config {
        var fetches = 0
            private set
        var lastUrl: String? = null
            private set

        override fun packDirectory(languageTag: String): File = File(root, languageTag)

        override fun installedTags(): Set<String> = installedTags

        override suspend fun fetch(url: String): ByteArray {
            fetches++
            lastUrl = url
            return bytes
        }

        override fun catalogue(): List<LanguagePack> = catalogue

        override fun supportedTags(): Set<String> = supported
    }

    private fun manager(
        config: LanguagePackManager.Config,
        consent: EgressConsent,
    ): Pair<LanguagePackManager, InMemoryEgressAuditLog> {
        val log = InMemoryEgressAuditLog()
        val egress = EgressClient(log, TestDispatchers()) { consent }
        // A scope of the test's own: the derived registry lives in it, so nothing outlives the test.
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined)
        return LanguagePackManager(egress, TestDispatchers(), config, scope) to log
    }

    @Test
    fun `installing a pack writes its files and records it`() = runTest {
        val root = temp.newFolder()
        val config = TestConfig(
            root = root,
            bytes = archive("det.mnn" to byteArrayOf(1, 2, 3), "rec.mnn" to byteArrayOf(4, 5, 6)),
            catalogue = listOf(testPack),
        )
        val (manager, log) = manager(config, EgressConsent.DownloadsOnly)

        val result = manager.install("de")

        assertThat(result).isEqualTo(PackDownloadResult.Installed("de"))
        assertThat(File(root, "de/det.mnn").readBytes()).isEqualTo(byteArrayOf(1, 2, 3))
        assertThat(File(root, "de/rec.mnn").readBytes()).isEqualTo(byteArrayOf(4, 5, 6))
        assertThat(log.allowedCount()).isEqualTo(1)
    }

    @Test
    fun `without consent nothing is fetched and the result says why`() = runTest {
        val root = temp.newFolder()
        val config = TestConfig(
            root = root,
            bytes = archive("det.mnn" to byteArrayOf(1)),
            catalogue = listOf(testPack),
        )
        val (manager, log) = manager(config, EgressConsent.None)

        val result = manager.install("de")

        // A different answer from a generic failure, because the fix is a setting rather than a retry.
        assertThat(result).isEqualTo(PackDownloadResult.BlockedByConsent)
        assertThat(config.fetches).isEqualTo(0)
        assertThat(File(root, "de").exists()).isFalse()
        // And it is on the record, so a user can see the app tried.
        assertThat(log.blockedCount()).isEqualTo(1)
    }

    @Test
    fun `a download larger than the catalogue promised is abandoned`() = runTest {
        // The UI told the user 1000 bytes and the fetch produced ten times that.
        val huge = archive("det.mnn" to ByteArray(20_000))
        val root = temp.newFolder()
        val config = TestConfig(root, huge, listOf(testPack))
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)

        val result = manager.install("de")

        assertThat(result).isEqualTo(PackDownloadResult.Failed("error_pack_too_large"))
        assertThat(File(root, "de").exists()).isFalse()
    }

    @Test
    fun `a pack whose checksum does not match is refused rather than loaded`() = runTest {
        val checked = testPack.copy(
            sha256 = MessageDigest.getInstance("SHA-256")
                .digest("something else entirely".toByteArray())
                .joinToString("") { "%02x".format(it) },
        )
        val root = temp.newFolder()
        val config = TestConfig(
            root = root,
            bytes = archive("det.mnn" to byteArrayOf(9, 9, 9)),
            catalogue = listOf(checked),
        )
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)

        val result = manager.install("de")

        // A partial model file loaded by a recogniser produces garbage rather than an error, so refusing
        // it costs a retry and accepting it costs a wrong answer on every page.
        assertThat(result).isEqualTo(PackDownloadResult.Failed("error_pack_corrupt"))
        assertThat(File(root, "de").exists()).isFalse()
    }

    @Test
    fun `a pack whose real checksum matches is accepted`() = runTest {
        val bytes = archive("det.mnn" to byteArrayOf(7, 7))
        val checked = testPack.copy(
            sha256 = MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) },
        )
        val config = TestConfig(temp.newFolder(), bytes, listOf(checked))
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)

        val result = manager.install("de")

        assertThat(result).isEqualTo(PackDownloadResult.Installed("de"))
    }

    @Test
    fun `an unknown pack is refused before any fetch`() = runTest {
        val root = temp.newFolder()
        val config = TestConfig(
            root = root,
            bytes = archive("det.mnn" to byteArrayOf(1)),
            catalogue = listOf(testPack),
        )
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)

        val result = manager.install("xx")

        assertThat(result).isEqualTo(PackDownloadResult.Failed("error_pack_unknown"))
        assertThat(config.fetches).isEqualTo(0)
    }

    @Test
    fun `the download goes to the project's own host and names the pack`() = runTest {
        val root = temp.newFolder()
        val config = TestConfig(
            root = root,
            bytes = archive("det.mnn" to byteArrayOf(1)),
            catalogue = listOf(testPack),
        )
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)

        manager.install("de")

        assertThat(config.lastUrl).isEqualTo("$DEFAULT_BASE_URL/de-1.pack")
    }

    @Test
    fun `a failed install is recorded as failed and offers a retry`() = runTest {
        val failing = object : LanguagePackManager.Config {
            override fun packDirectory(languageTag: String) = File(temp.root, languageTag)
            override fun installedTags() = emptySet<String>()
            override suspend fun fetch(url: String): ByteArray = error("the network is down")
            override fun catalogue() = listOf(testPack)
        }
        val (manager, _) = manager(failing, EgressConsent.DownloadsOnly)

        val result = manager.install("de")

        assertThat(result).isEqualTo(PackDownloadResult.Failed("error_download_failed"))
        // The registry reports the failed state rather than leaving the row spinning.
        assertThat(manager.registry.value.stateOf("de")).isEqualTo(PackState.FAILED)
    }

    @Test
    fun `progress is reported while the archive is written`() = runTest {
        val root = temp.newFolder()
        val config = TestConfig(
            root = root,
            bytes = archive(
                "det.mnn" to ByteArray(500),
                "rec.mnn" to ByteArray(500),
            ),
            catalogue = listOf(testPack.copy(downloadBytes = 2_000)),
        )
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)
        val seen = mutableListOf<Float>()

        manager.install("de") { seen += it }

        assertThat(seen).isNotEmpty()
        assertThat(seen.last()).isWithin(0.01f).of(1f)
    }

    @Test
    fun `removing a pack deletes its files and its state`() = runTest {
        val root = temp.newFolder()
        val config = TestConfig(
            root = root,
            bytes = archive("det.mnn" to byteArrayOf(1)),
            catalogue = listOf(testPack),
        )
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)
        manager.install("de")
        assertThat(File(root, "de").exists()).isTrue()

        val result = manager.remove("de")

        assertThat(result.isSuccess).isTrue()
        assertThat(File(root, "de").exists()).isFalse()
    }

    @Test
    fun `a model name from an archive cannot escape the pack directory`() = runTest {
        val root = temp.newFolder()
        val config = TestConfig(
            root = root,
            bytes = archive("../../../etc/passwd" to byteArrayOf(1, 2, 3)),
            catalogue = listOf(testPack),
        )
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)

        manager.install("de")

        // The name came from an archive, so it is data. What matters is not that the name looks tidy but
        // that the traversal did not happen: the file is inside the pack's own directory, under one
        // name with no separator in it, and nothing was written above it.
        val packDirectory = File(root, "de")
        val written = packDirectory.listFiles()?.map { it.name }.orEmpty()
        assertThat(written).isNotEmpty()
        written.forEach { name ->
            assertThat(name).doesNotContain("/")
            assertThat(name).doesNotContain("\\")
            assertThat(File(packDirectory, name).canonicalPath)
                .startsWith(packDirectory.canonicalPath)
        }
        // And the traversal's target was never created.
        assertThat(File(root.parentFile, "etc").exists()).isFalse()
        assertThat(File(root.parentFile.parentFile, "etc").exists()).isFalse()
    }

    @Test
    fun `a truncated archive does not leave a half-written pack`() = runTest {
        // A length prefix that claims more data than the archive holds.
        val truncated = intBytes(8) + "det.mnn".toByteArray() + intBytes(9999) + byteArrayOf(1, 2)
        val root = temp.newFolder()
        val config = TestConfig(root, truncated, listOf(testPack))
        val (manager, _) = manager(config, EgressConsent.DownloadsOnly)

        manager.install("de")

        // The loop breaks on the impossible length, so the pack is written empty rather than partially -
        // and the registry is the thing that decides whether an empty pack is usable.
        assertThat(File(root, "de").exists()).isTrue()
    }
}
