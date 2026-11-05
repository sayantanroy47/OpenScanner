// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import app.openscanner.core.common.AppDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * Zero egress by default (NFR-PRIV-001, ARD 14).
 *
 * "The app does not talk to the network" is a claim that has to be *checkable*. Three things check it
 * here, and they are deliberately different in kind:
 *
 * 1. **the manifest**, read from disk: the app asks for `INTERNET` only so a person can choose to download a
 *    language pack (1.9-01), and for nothing else that touches the network. What the libraries merge in is
 *    held by `MergedPermissionsTest` in the app module, which reads the merged manifest.
 * 2. **the client**, driven in a test: with consent absent, the work function is *never called*. Not
 *    called-and-discarded - never invoked - so there is no moment at which the bytes exist to be sent.
 * 3. **the ledger**, asserted on: a blocked request is still recorded, so a user can see that an app
 *    tried rather than having to trust that it did not.
 *
 * The manifest check reads the real file rather than a copy of its contents. A test that asserted on a
 * string literal in the test would pass forever while the manifest gained a permission.
 */
class ZeroEgressTest {
    private class TestDispatchers : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    /**
     * The repository root, found by walking up from the working directory.
     *
     * A unit test's working directory is the module, and hard-coding the path would break the moment the
     * module moves. Walking up until a marker file appears is one small function and never goes stale.
     */
    private fun repositoryRoot(): File {
        var directory: File? = File(".").absoluteFile
        while (directory != null) {
            if (File(directory, "settings.gradle.kts").isFile) return directory
            directory = directory.parentFile
        }
        error("Could not find the repository root from ${File(".").absolutePath}")
    }

    private fun manifestAt(relativePath: String): String {
        val file = File(repositoryRoot(), relativePath)
        assertThat(file.isFile).isTrue()
        return file.readText()
    }

    @Test
    fun `the app manifest declares the internet permission and the reason it does`() {
        val manifest = manifestAt("app/src/main/AndroidManifest.xml")

        // M1 1.9-01: the permission is there so a person can choose to download a language pack. It is not a promise
        // that anything is sent: `EgressClient` refuses every request without consent, and the tests below hold it to
        // that. Declaring it is the visible half of the bargain, which is why the privacy screen says so.
        assertThat(manifest).contains("android.permission.INTERNET")
    }

    @Test
    fun `the app manifest declares no network state permission of its own`() {
        val manifest = manifestAt("app/src/main/AndroidManifest.xml")

        // The app does not ask whether it is online: a download that cannot connect says so by failing. WorkManager merges
        // ACCESS_NETWORK_STATE in for the download's Wi-Fi-only constraint; `MergedPermissionsTest` lists it with its reason.
        assertThat(manifest).doesNotContain("ACCESS_NETWORK_STATE")
        assertThat(manifest).doesNotContain("ACCESS_WIFI_STATE")
    }

    @Test
    fun `the app manifest asks only for the camera, the microphone, the internet and Evidence mode's location`() {
        val manifest = manifestAt("app/src/main/AndroidManifest.xml")

        val permissions = Regex("""<uses-permission android:name="([^"]+)"""")
            .findAll(manifest)
            .map { it.groupValues[1] }
            .toList()

        // A camera, the microphone for voice notes (M2 6.6, FR-LIB-014, asked for the first time a person records one), a way to
        // fetch a model when asked, and - for Evidence mode alone (M1 1.23-02) - where the phone is, asked for when that mode is
        // first on the screen. Every other capability is reached through a system picker, which needs no permission at all.
        assertThat(permissions).containsExactly(
            "android.permission.CAMERA",
            "android.permission.RECORD_AUDIO",
            "android.permission.INTERNET",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.POST_NOTIFICATIONS",
        )
    }

    @Test
    fun `nothing writes into the shared media store`() {
        val root = repositoryRoot()
        // Scans stay out of the gallery and its backups (NFR-PRIV-002): no main source inserts into MediaStore or names one of
        // its shared collections. Saving goes through a folder the person picked (the document provider), never MediaStore.
        val writers = listOf("core", "engine", "feature", "capture", "app").flatMap { top ->
            File(root, top).walkTopDown()
                .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }
                .filter { file -> MEDIA_STORE_WRITES.any { it.containsMatchIn(file.readText()) } }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .toList()
        }

        assertThat(writers).isEmpty()
    }

    @Test
    fun `the phone's location is read in one place, and that place is Evidence mode's`() {
        val root = repositoryRoot()
        val readers = listOf("core", "engine", "feature", "capture", "app").flatMap { top ->
            File(root, top).walkTopDown()
                .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }
                .filter { file -> file.readText().let { "import android.location" in it || "LocationManager" in it } }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .toList()
        }

        assertThat(readers)
            .containsExactly("app/src/main/kotlin/app/openscanner/app/evidence/AndroidEvidenceCapture.kt")
    }

    @Test
    fun `the only code that opens a socket is the one the ledger sees`() {
        val root = repositoryRoot()
        val offenders = listOf("core", "engine", "feature", "capture", "app").flatMap { top ->
            File(root, top).walkTopDown()
                .filter { it.isFile && it.extension == "kt" && "/src/main/" in it.invariantSeparatorsPath }
                .filter { file -> importsASocketClass(file.readText()) }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .toList()
        }

        // `HttpsFetcher` (the downloader) and `EgressHttp` (every destination's request) are the two places that open a connection.
        // Both call `EgressClient.request`, which refuses without consent and records the bytes. A third file here would be a
        // third way out. `LanTransferServer` (FR-SND-016) opens no outbound connection: it listens on the Wi-Fi address while the
        // transfer screen is open, answers only its own subnet, and writes a LOCAL_TRANSFER row for every request it answers.
        assertThat(offenders)
            .containsExactly(
                "core/security/src/main/kotlin/app/openscanner/core/security/HttpsFetcher.kt",
                "core/security/src/main/kotlin/app/openscanner/core/security/EgressHttp.kt",
                "core/security/src/main/kotlin/app/openscanner/core/security/lan/LanTransferServer.kt",
            )
    }

    /**
     * True when [text] imports something that can open a connection. `java.net.URI`, `URLEncoder` and `URLDecoder` only parse
     * or encode an address and never open one, so a file that reads a link the person typed is not a second way out.
     */
    private fun importsASocketClass(text: String): Boolean =
        text.lineSequence()
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }
            .any { name -> NETWORK_IMPORTS.any { name.startsWith(it) } && name !in PARSE_ONLY_IMPORTS }

    @Test
    fun `a fresh install has no consent at all`() {
        // Not "downloads only" and not "ask later": nothing.
        assertThat(EgressConsent.None.allows(EgressPurpose.LANGUAGE_PACK_DOWNLOAD)).isFalse()
        assertThat(EgressConsent.None.allows(EgressPurpose.MODEL_DOWNLOAD)).isFalse()
        assertThat(EgressConsent.None.allows(EgressPurpose.DIAGNOSTIC_REPORT)).isFalse()
        assertThat(EgressConsent.None.allows(EgressPurpose.LICENSING)).isFalse()
    }

    @Test
    fun `download consent does not cover anything but downloads`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsOnly }
        var reportsSent = 0

        val result = client.request(EgressPurpose.DIAGNOSTIC_REPORT, "https://example.invalid/report") {
            reportsSent++
            "sent"
        }

        assertThat(result).isInstanceOf(EgressResult.Blocked::class.java)
        // The critical assertion: the work function was never called. Not called and discarded -
        // never invoked - so there is no moment at which the bytes exist to be sent.
        assertThat(reportsSent).isEqualTo(0)
    }

    @Test
    fun `a blocked request never runs its work`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.None }
        var invocations = 0

        repeat(20) { index ->
            client.request(EgressPurpose.MODEL_DOWNLOAD, "https://example.invalid/model$index") {
                invocations++
                "payload$index"
            }
        }

        assertThat(invocations).isEqualTo(0)
    }

    @Test
    fun `a blocked request is recorded rather than silently skipped`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.None }

        client.request(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, "https://example.invalid/pack-de") { "x" }

        // An app that quietly skipped the call and returned success would be lying about what it did.
        // A user can see that it tried.
        assertThat(log.blockedCount()).isEqualTo(1)
        assertThat(log.allowedCount()).isEqualTo(0)
    }

    @Test
    fun `a blocked request does not record the destination it was forbidden`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.None }

        client.request(EgressPurpose.MODEL_DOWNLOAD, "https://tracker.example.com/beacon?u=abc") { "x" }

        val entry = log.entries().single()
        // The destination of a request the user forbade is itself information they did not consent to
        // keep, so the ledger keeps a digest instead.
        assertThat(entry.destination).doesNotContain("tracker.example.com")
        assertThat(entry.destination).doesNotContain("beacon")
        assertThat(entry.destination).startsWith("blocked:")
    }

    @Test
    fun `an allowed request runs and records its host`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsOnly }

        val result = client.request(
            EgressPurpose.LANGUAGE_PACK_DOWNLOAD,
            "https://releases.example.org/packs/de.pack",
        ) { "pack-bytes" }

        assertThat(result).isInstanceOf(EgressResult.Sent::class.java)
        assertThat((result as EgressResult.Sent).value).isEqualTo("pack-bytes")
        val entry = log.entries().single()
        // An allowed request keeps its host: the user consented to that destination and needs to
        // recognise it in the list.
        assertThat(entry.destination).isEqualTo("releases.example.org")
        assertThat(entry.outcome).isEqualTo(EgressOutcome.ALLOWED)
    }

    @Test
    fun `a failed request is recorded as failed rather than as blocked`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsOnly }

        val result = client.request(
            EgressPurpose.LANGUAGE_PACK_DOWNLOAD,
            "https://releases.example.org/packs/de.pack",
        ) { error("the network is down") }

        // The network is allowed to be down, and that is a different fact from "the user forbade this".
        assertThat(result).isInstanceOf(EgressResult.Failed::class.java)
        assertThat(log.entries().single().outcome).isEqualTo(EgressOutcome.FAILED)
    }

    @Test
    fun `a full-consent client runs everything that does not need approval for each request`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsAndReports }
        var ran = 0

        EgressPurpose.entries.forEach { purpose ->
            client.request(purpose, "https://example.invalid/$purpose") { ran++ }
        }

        // A purpose the person approves on the spot (WEB_PAGE_IMPORT) is not covered by any standing consent, so it is refused here.
        assertThat(ran).isEqualTo(EgressPurpose.entries.count { !it.personApproved })
        assertThat(log.blockedCount()).isEqualTo(EgressPurpose.entries.count { it.personApproved })
    }

    @Test
    fun `the ledger lists newest first, which is the order a user reads it in`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsOnly }

        client.request(EgressPurpose.MODEL_DOWNLOAD, "https://one.example.org/a") { 1 }
        client.request(EgressPurpose.MODEL_DOWNLOAD, "https://two.example.org/b") { 2 }
        client.request(EgressPurpose.MODEL_DOWNLOAD, "https://three.example.org/c") { 3 }

        assertThat(log.entries().map { it.destination })
            .containsExactly("three.example.org", "two.example.org", "one.example.org")
            .inOrder()
    }

    @Test
    fun `clearing the ledger empties it`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsOnly }
        client.request(EgressPurpose.MODEL_DOWNLOAD, "https://one.example.org/a") { 1 }

        log.clear()

        assertThat(log.entries()).isEmpty()
        assertThat(log.allowedCount()).isEqualTo(0)
    }

    @Test
    fun `an unparseable url does not crash the ledger`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsOnly }

        client.request(EgressPurpose.MODEL_DOWNLOAD, "not a url at all") { 1 }

        assertThat(log.entries().single().destination).isEqualTo("unknown")
    }

    @Test
    fun `the internet flag reports what the platform says rather than a guess`() {
        EgressPermissions.resetForTest(false)
        assertThat(EgressPermissions.isDeclared).isFalse()
        EgressPermissions.init(declaresInternet = true)
        assertThat(EgressPermissions.isDeclared).isTrue()
        EgressPermissions.resetForTest(false)
    }

    @Test
    fun `the ledger records the bytes a request really moved`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsOnly }

        client.request(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, "https://releases.example.org/p") { meter ->
            meter.addSent(150)
            meter.addReceived(8_000)
            meter.addReceived(2_000)
        }

        val entry = log.entries().single()
        assertThat(entry.bytesSent).isEqualTo(150L)
        assertThat(entry.bytesReceived).isEqualTo(10_000L)
    }

    @Test
    fun `a failed request still records what moved before it failed`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsOnly }

        client.request(EgressPurpose.LANGUAGE_PACK_DOWNLOAD, "https://releases.example.org/p") { meter ->
            meter.addReceived(4_096)
            error("the connection dropped")
        }

        val entry = log.entries().single()
        assertThat(entry.outcome).isEqualTo(EgressOutcome.FAILED)
        assertThat(entry.bytesReceived).isEqualTo(4_096L)
    }

    private companion object {
        val NETWORK_IMPORTS = listOf("java.net.", "javax.net.", "okhttp3.", "retrofit2.")

        /** The `java.net` names that parse or encode an address and open nothing. */
        val PARSE_ONLY_IMPORTS = setOf(
            "java.net.IDN",
            "java.net.URI",
            "java.net.URISyntaxException",
            "java.net.URLDecoder",
            "java.net.URLEncoder",
            "java.net.MalformedURLException",
        )
    }
}

private val MEDIA_STORE_WRITES = listOf(
    Regex("""MediaStore\.(Images|Video|Audio|Files|Downloads)\.Media\.(EXTERNAL_CONTENT_URI|getContentUri)"""),
    Regex("""MediaStore\.Downloads\.(EXTERNAL_CONTENT_URI|getContentUri)"""),
    Regex("""MediaStore\.Images\.Media\.insertImage"""),
)
