// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.security.MessageDigest

/**
 * Installing a pack from files the person brought, with no network at all (M1 1.9-06).
 *
 * The manager here is built with an [EgressClient] whose consent is **None** and a fetcher that would refuse every
 * address, so a sideload that reached for the network would fail the test: the whole point is that none is needed.
 */
class PackSideloaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dispatchers = object : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    private val modelA = ByteArray(5_000) { (it % 97).toByte() }
    private val modelB = ByteArray(6_000) { (it % 89).toByte() }
    private val yamlA = "PostProcess:\n  character_dict:\n  - a\n  - b\n".toByteArray()
    private val yamlB = "PostProcess:\n  character_dict:\n  - x\n".toByteArray()

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun pack(id: String, model: ByteArray, yaml: ByteArray, tags: List<String>) = LanguagePack(
        id = id,
        script = Script.CYRILLIC,
        languageTags = tags,
        files = listOf(
            PackFile(PackCatalogue.MODEL_FILE, listOf("https://x.invalid/$id/m"), sha(model), model.size.toLong()),
            PackFile(
                PackCatalogue.DICTIONARY_SOURCE_FILE,
                listOf("https://x.invalid/$id/d"),
                sha(yaml),
                yaml.size.toLong(),
            ),
        ),
    )

    private val packA = pack("alpha", modelA, yamlA, listOf("aa"))
    private val packB = pack("beta", modelB, yamlB, listOf("bb"))
    private val catalogue = listOf(packA, packB)

    private val store by lazy { PackStore(folder.newFolder("models")) }
    private val egress by lazy { EgressClient(InMemoryEgressAuditLog(), dispatchers) { EgressConsent.None } }
    private val installer by lazy { PackInstaller(egress, store, dispatchers, HttpsFetcher()) }
    private val sideloader by lazy { PackSideloader(installer, store, dispatchers) }

    private fun manager() = LanguagePackManager(
        installer = installer,
        sideloader = sideloader,
        store = store,
        dispatchers = dispatchers,
        catalogue = catalogue,
        scope = TestScope(UnconfinedTestDispatcher()),
    )

    private fun offered(name: String, bytes: ByteArray) = PackSideloader.Offered(name) { ByteArrayInputStream(bytes) }

    @Test
    fun a_complete_pack_is_installed_whatever_its_files_are_called() {
        val outcome = runBlocking {
            sideloader.install(catalogue, listOf(offered("inference.onnx", modelA), offered("inference.yml", yamlA)))
        }

        assertThat(outcome.installed).containsExactly("alpha")
        assertThat(store.isInstalled(packA)).isTrue()
        assertThat(store.modelFile("alpha").readBytes()).isEqualTo(modelA)
        assertThat(store.dictionaryFile("alpha").readText()).isEqualTo("a\nb\n")
        assertThat(store.isInstalled(packB)).isFalse()
    }

    @Test
    fun a_pack_with_a_file_missing_installs_nothing_and_is_reported_as_incomplete() {
        val outcome = runBlocking { sideloader.install(catalogue, listOf(offered("m", modelA))) }

        assertThat(outcome.installed).isEmpty()
        assertThat(outcome.incomplete).containsExactly("alpha")
        assertThat(store.isInstalled(packA)).isFalse()
        assertThat(store.directory("alpha").exists()).isFalse()
    }

    @Test
    fun a_model_with_the_wrong_dictionary_installs_nothing() {
        val outcome = runBlocking { sideloader.install(catalogue, listOf(offered("m", modelA), offered("d", yamlB))) }

        assertThat(outcome.installed).isEmpty()
        assertThat(store.isInstalled(packA)).isFalse()
        assertThat(store.isInstalled(packB)).isFalse()
    }

    @Test
    fun a_file_that_is_not_in_the_catalogue_is_ignored_and_counted() {
        val tampered = modelA.copyOf().also { it[3] = (it[3] + 1).toByte() }

        val outcome = runBlocking {
            val files = listOf(offered("m", tampered), offered("d", yamlA), offered("readme.txt", ByteArray(3)))
            sideloader.install(catalogue, files)
        }

        assertThat(outcome.installed).isEmpty()
        assertThat(outcome.unrecognised).isEqualTo(2)
    }

    @Test
    fun two_packs_in_one_folder_are_both_installed() {
        val files = listOf(
            offered("a.onnx", modelA), offered("a.yml", yamlA), offered("b.onnx", modelB), offered("b.yml", yamlB),
        )

        val outcome = runBlocking { sideloader.install(catalogue, files) }

        assertThat(outcome.installed).containsExactly("alpha", "beta")
    }

    @Test
    fun the_manager_reports_a_sideloaded_pack_as_installed_and_never_touched_the_network() {
        val manager =
            manager()

        val outcome = runBlocking {
            manager.sideload(listOf(offered("m", modelA), offered("d", yamlA)))
        }

        assertThat(outcome.installed).containsExactly("alpha")
        assertThat(manager.registry.value.stateOf("alpha")).isEqualTo(PackState.INSTALLED)
        assertThat(manager.registry.value.stateOf("beta")).isEqualTo(PackState.AVAILABLE)
    }

    @Test
    fun removing_a_sideloaded_pack_takes_it_back_to_available() {
        val manager =
            manager()
        runBlocking { manager.sideload(listOf(offered("m", modelA), offered("d", yamlA))) }

        assertThat(runBlocking { manager.remove("alpha") }.isSuccess).isTrue()

        assertThat(manager.registry.value.stateOf("alpha")).isEqualTo(PackState.AVAILABLE)
    }

    @Test
    fun installing_through_the_manager_without_consent_is_blocked_and_marks_nothing_failed() {
        val manager =
            manager()

        val result = runBlocking { manager.install("alpha") }

        assertThat(result).isEqualTo(PackDownloadResult.BlockedByConsent)
        assertThat(manager.registry.value.stateOf("alpha")).isEqualTo(PackState.AVAILABLE)
    }
}
