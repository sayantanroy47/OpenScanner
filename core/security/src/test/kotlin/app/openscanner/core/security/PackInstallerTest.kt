// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetSocketAddress
import java.security.MessageDigest

/**
 * Downloading, resuming, verifying and installing a pack, against a real HTTP server on the loopback (M1 1.9-05).
 *
 * The server is plain HTTP because a test server with a certificate would test certificates; the fetcher's TLS-only rule
 * is switched off for these and asserted on separately. Everything else is the real code: sockets, `Range` headers, files,
 * hashes, the ledger and the manifest.
 */
class PackInstallerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dispatchers = object : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    private val model = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val yaml = "PostProcess:\n  character_dict:\n  - a\n  - b\n  - c\n".toByteArray()

    private lateinit var server: HttpServer
    private val requests = mutableListOf<Pair<String, String?>>()
    private var supportsRange = true
    private var failPaths = emptySet<String>()
    private var corrupt = false
    private var cutOffAfter = -1

    @Before
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> serve(exchange) }
        server.start()
    }

    @After
    fun stop() = server.stop(0)

    private fun base() = "http://127.0.0.1:${server.address.port}"

    private fun serve(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        requests += path to exchange.requestHeaders.getFirst("Range")
        if (path in failPaths) {
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
            return
        }
        if (path == "/old/model") {
            exchange.responseHeaders.add("Location", "/model.onnx")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
            return
        }
        var body = when (path) {
            "/model.onnx" -> model
            "/dict.yml" -> yaml
            else -> ByteArray(0)
        }
        if (corrupt && path == "/model.onnx") body = body.copyOf().also { it[10] = (it[10] + 1).toByte() }
        val range = exchange.requestHeaders.getFirst("Range")
        if (range != null && supportsRange) {
            val from = range.removePrefix("bytes=").removeSuffix("-").toInt()
            if (from >= body.size) {
                exchange.sendResponseHeaders(416, -1)
            } else {
                exchange.sendResponseHeaders(206, (body.size - from).toLong())
                exchange.responseBody.write(body, from, body.size - from)
            }
        } else {
            exchange.sendResponseHeaders(200, body.size.toLong())
            val send = if (cutOffAfter in 0 until body.size) cutOffAfter else body.size
            exchange.responseBody.write(body, 0, send)
        }
        exchange.close()
    }

    private fun sha(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun pack(modelUrls: List<String> = listOf("${base()}/model.onnx")) = LanguagePack(
        id = "test",
        script = Script.CYRILLIC,
        languageTags = listOf("xx"),
        files = listOf(
            PackFile(PackCatalogue.MODEL_FILE, modelUrls, sha(model), model.size.toLong()),
            PackFile(PackCatalogue.DICTIONARY_SOURCE_FILE, listOf("${base()}/dict.yml"), sha(yaml), yaml.size.toLong()),
        ),
    )

    private val log = InMemoryEgressAuditLog()
    private var consent = EgressConsent.DownloadsOnly
    private val egress by lazy { EgressClient(log, dispatchers) { consent } }
    private val store by lazy { PackStore(folder.newFolder("models")) }
    private val installer by lazy { PackInstaller(egress, store, dispatchers, HttpsFetcher(requireTls = false)) }

    private fun install(pack: LanguagePack) = runBlocking { installer.install(pack) }

    @Test
    fun a_pack_is_downloaded_verified_and_installed_with_its_dictionary() {
        val pack = pack()

        assertThat(install(pack)).isEqualTo(PackDownloadResult.Installed("test"))

        assertThat(store.isInstalled(pack)).isTrue()
        assertThat(store.modelFile("test").readBytes()).isEqualTo(model)
        assertThat(store.dictionaryFile("test").readText()).isEqualTo("a\nb\nc\n")
        assertThat(store.modelSha256("test")).isEqualTo(sha(model))
        // The yml was an intermediate; only the plain dictionary stays.
        assertThat(store.directory("test").list()!!.toSet()).containsExactly("rec.onnx", "dict.txt", "pack.json")
    }

    @Test
    fun the_ledger_records_the_host_and_the_bytes_that_really_moved() {
        install(pack())

        val entry = runBlocking { log.entries() }.single()
        assertThat(entry.outcome).isEqualTo(EgressOutcome.ALLOWED)
        assertThat(entry.purpose).isEqualTo(EgressPurpose.LANGUAGE_PACK_DOWNLOAD)
        assertThat(entry.destination).isEqualTo("127.0.0.1")
        assertThat(entry.bytesReceived).isAtLeast((model.size + yaml.size).toLong())
        assertThat(entry.bytesSent).isGreaterThan(0L)
    }

    @Test
    fun without_consent_nothing_is_requested_at_all() {
        consent = EgressConsent.None

        assertThat(install(pack())).isEqualTo(PackDownloadResult.BlockedByConsent)

        assertThat(requests).isEmpty()
        assertThat(store.isInstalled(pack())).isFalse()
        assertThat(runBlocking { log.entries() }.single().outcome).isEqualTo(EgressOutcome.BLOCKED)
    }

    @Test
    fun a_download_that_stopped_is_continued_not_restarted() {
        val pack = pack()
        val part = java.io.File(store.staging("test"), "rec.onnx.part").apply {
            parentFile.mkdirs()
            writeBytes(model.copyOf(200_000))
        }

        assertThat(install(pack)).isEqualTo(PackDownloadResult.Installed("test"))

        assertThat(requests.first { it.first == "/model.onnx" }.second).isEqualTo("bytes=200000-")
        assertThat(store.modelFile("test").readBytes()).isEqualTo(model)
        assertThat(part.exists()).isFalse()
        // Only the rest of the file crossed the wire.
        assertThat(runBlocking { log.entries() }.single().bytesReceived).isLessThan((model.size + yaml.size).toLong())
    }

    @Test
    fun a_server_that_ignores_the_range_still_gives_a_correct_file() {
        supportsRange = false
        val pack = pack()
        java.io.File(store.staging("test"), "rec.onnx.part").apply {
            parentFile.mkdirs()
            writeBytes(model.copyOf(100_000))
        }

        assertThat(install(pack)).isEqualTo(PackDownloadResult.Installed("test"))

        assertThat(store.modelFile("test").readBytes()).isEqualTo(model)
    }

    @Test
    fun a_file_that_does_not_match_its_hash_is_refused_and_deleted() {
        corrupt = true
        val pack = pack()

        assertThat(install(pack)).isEqualTo(PackDownloadResult.ChecksumMismatch)

        assertThat(store.isInstalled(pack)).isFalse()
        assertThat(java.io.File(store.staging("test"), "rec.onnx.part").exists()).isFalse()
        assertThat(store.directory("test").exists()).isFalse()
    }

    @Test
    fun a_first_source_that_fails_falls_back_to_the_mirror() {
        failPaths = setOf("/primary/model.onnx")
        val pack = pack(listOf("${base()}/primary/model.onnx", "${base()}/model.onnx"))

        assertThat(install(pack)).isEqualTo(PackDownloadResult.Installed("test"))

        assertThat(requests.map { it.first }).containsAtLeast("/primary/model.onnx", "/model.onnx")
    }

    @Test
    fun `every host the download reaches is in the ledger, not only the first`() {
        failPaths = setOf("/primary/model.onnx")
        // The same server under a second host name stands in for a mirror: the ledger must name it as a host of its own.
        val mirror = "http://localhost:${server.address.port}"
        val pack = pack(listOf("${base()}/primary/model.onnx", "$mirror/model.onnx"))

        assertThat(install(pack)).isEqualTo(PackDownloadResult.Installed("test"))

        assertThat(runBlocking { log.entries() }.map { it.destination }).containsExactly("127.0.0.1", "localhost")
    }

    @Test
    fun a_redirect_is_followed() {
        val pack = pack(listOf("${base()}/old/model"))

        assertThat(install(pack)).isEqualTo(PackDownloadResult.Installed("test"))
    }

    @Test
    fun a_server_error_is_a_failure_with_nothing_installed() {
        failPaths = setOf("/model.onnx")

        val result = install(pack())

        assertThat(result).isEqualTo(PackDownloadResult.Failed("error_download_failed"))
        assertThat(store.isInstalled(pack())).isFalse()
        assertThat(runBlocking { log.entries() }.single().outcome).isEqualTo(EgressOutcome.FAILED)
    }

    @Test
    fun a_cleartext_address_is_refused_when_tls_is_required() {
        val strict = PackInstaller(egress, store, dispatchers, HttpsFetcher(requireTls = true))

        val result = runBlocking { strict.install(pack()) }

        assertThat(result).isEqualTo(PackDownloadResult.Failed("error_pack_insecure"))
        assertThat(requests).isEmpty()
    }

    @Test
    fun an_install_that_was_interrupted_before_the_manifest_is_not_installed() {
        val pack = pack()
        install(pack)
        java.io.File(store.directory("test"), PackStore.MANIFEST).delete()

        assertThat(store.isInstalled(pack)).isFalse()
        assertThat(store.installedIds(listOf(pack))).isEmpty()
    }

    @Test
    fun a_pack_whose_file_was_truncated_since_is_no_longer_installed() {
        val pack = pack()
        install(pack)
        store.modelFile("test").writeBytes(ByteArray(10))

        assertThat(store.isInstalled(pack)).isFalse()
    }

    @Test
    fun installing_again_replaces_the_pack_in_one_step() {
        val pack = pack()
        install(pack)
        requests.clear()

        assertThat(install(pack)).isEqualTo(PackDownloadResult.Installed("test"))
        assertThat(store.isInstalled(pack)).isTrue()
    }

    @Test
    fun removing_a_pack_removes_its_files() {
        val pack = pack()
        install(pack)

        assertThat(store.remove("test")).isTrue()

        assertThat(store.directory("test").exists()).isFalse()
        assertThat(store.isInstalled(pack)).isFalse()
    }

    @Test
    fun a_pack_with_an_empty_dictionary_is_refused() {
        val emptyYaml = "PostProcess:\n  name: x\n".toByteArray()
        val bad = pack().copy(
            files = listOf(
                pack().files[0],
                PackFile(
                    PackCatalogue.DICTIONARY_SOURCE_FILE,
                    listOf("${base()}/empty.yml"),
                    sha(emptyYaml),
                    emptyYaml.size.toLong(),
                ),
            ),
        )
        server.createContext("/empty.yml") {
            it.sendResponseHeaders(200, emptyYaml.size.toLong())
            it.responseBody.write(emptyYaml)
            it.close()
        }

        assertThat(install(bad)).isEqualTo(PackDownloadResult.Failed("error_pack_dictionary"))
        assertThat(store.isInstalled(bad)).isFalse()
    }
}
