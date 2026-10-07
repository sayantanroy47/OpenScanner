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
 * 1. **the manifest**, read from disk: the `foss` flavour declares no `INTERNET` permission at all, so
 *    a request in it fails in the platform. That is stronger than any flag, because there is no code
 *    path that could be wrong.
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
    fun `the app manifest declares no internet permission`() {
        val manifest = manifestAt("app/src/main/AndroidManifest.xml")

        // The `foss` flavour's whole promise. A permission declared here would be inherited by every
        // flavour, and the `play` flavour's licensing check is the only thing that may ever need it.
        assertThat(manifest).doesNotContain("android.permission.INTERNET")
    }

    @Test
    fun `the app manifest declares no network state permission either`() {
        val manifest = manifestAt("app/src/main/AndroidManifest.xml")

        // ACCESS_NETWORK_STATE is not the network, but an app that asks whether it is online has a
        // reason to want to know, and there is no such reason here.
        assertThat(manifest).doesNotContain("ACCESS_NETWORK_STATE")
        assertThat(manifest).doesNotContain("ACCESS_WIFI_STATE")
    }

    @Test
    fun `the app manifest asks only for the camera`() {
        val manifest = manifestAt("app/src/main/AndroidManifest.xml")

        val permissions = Regex("""<uses-permission android:name="([^"]+)"""")
            .findAll(manifest)
            .map { it.groupValues[1] }
            .toList()

        // One permission, for the feature the app is. Every other capability is reached through a
        // system picker, which needs no permission at all.
        assertThat(permissions).containsExactly("android.permission.CAMERA")
    }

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
    fun `a full-consent client runs everything`() = runTest {
        val log = InMemoryEgressAuditLog()
        val client = EgressClient(log, TestDispatchers()) { EgressConsent.DownloadsAndReports }
        var ran = 0

        EgressPurpose.entries.forEach { purpose ->
            client.request(purpose, "https://example.invalid/$purpose") { ran++ }
        }

        assertThat(ran).isEqualTo(EgressPurpose.entries.size)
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
}

/**
 * The language pack catalogue and its states (FR-OCR-005).
 *
 * The registry holds no I/O, which is what makes "which languages can this device recognise"
 * answerable without touching a disk - the OCR language picker asks it on every recomposition.
 */
class LanguagePackRegistryTest {
    private val catalogue = LanguagePackRegistry.defaultCatalogue()

    private fun registry(
        installed: Set<String> = setOf("en"),
        supported: Set<String> = emptySet(),
        inProgress: Map<String, Float> = emptyMap(),
        failed: Set<String> = emptySet(),
    ) = LanguagePackRegistry(catalogue, installed, supported, inProgress, failed)

    @Test
    fun `the catalogue has a pack for every script the plan names`() {
        val scripts = catalogue.map { it.script }.toSet()

        assertThat(scripts).containsAtLeast(
            Script.LATIN,
            Script.CYRILLIC,
            Script.GREEK,
            Script.ARABIC,
            Script.HEBREW,
            Script.CJK_SIMPLIFIED,
            Script.CJK_TRADITIONAL,
            Script.JAPANESE,
            Script.KOREAN,
        )
    }

    @Test
    fun `every pack has a unique language tag`() {
        val tags = catalogue.map { it.languageTag }

        assertThat(tags.toSet()).hasSize(tags.size)
    }

    @Test
    fun `an installed pack is usable`() {
        val status = registry(installed = setOf("en")).statuses().first { it.pack.languageTag == "en" }

        assertThat(status.state).isEqualTo(PackState.INSTALLED)
    }

    @Test
    fun `an uninstalled pack is available`() {
        val status = registry().statuses().first { it.pack.languageTag == "ja" }

        assertThat(status.state).isEqualTo(PackState.AVAILABLE)
    }

    @Test
    fun `a pack whose script the recogniser cannot run is unsupported rather than installed`() {
        val registry = registry(installed = setOf("en", "ja"), supported = setOf("en"))

        // The honest state: the models are on the device and nothing can use them yet. Telling a user
        // their language is ready when it is not is worse than telling them it is not.
        assertThat(registry.stateOf("ja")).isEqualTo(PackState.UNSUPPORTED)
        assertThat(registry.stateOf("en")).isEqualTo(PackState.INSTALLED)
    }

    @Test
    fun `a downloading pack reports its progress`() {
        val registry = registry(installed = emptySet(), inProgress = mapOf("de" to 0.42f))

        val status = registry.statuses().first { it.pack.languageTag == "de" }

        assertThat(status.state).isEqualTo(PackState.DOWNLOADING)
        assertThat(status.progress).isWithin(0.001f).of(0.42f)
    }

    @Test
    fun `a failed pack offers a retry rather than a dead end`() {
        val registry = registry(installed = emptySet(), failed = setOf("ru"))

        val status = registry.statuses().first { it.pack.languageTag == "ru" }

        assertThat(status.state).isEqualTo(PackState.FAILED)
        assertThat(status.errorKey).isNotNull()
    }

    @Test
    fun `recognition tags are the usable packs, in catalogue order`() {
        val registry = registry(installed = setOf("en", "de", "ja"), supported = setOf("en", "de"))

        // A language the recogniser cannot run must not be handed to it: asking for Japanese and
        // getting a Latin transcription of the shapes is worse than not asking.
        assertThat(registry.recognitionTags()).containsExactly("en", "de").inOrder()
    }

    @Test
    fun `the installed size counts what is on the device and not what is downloading`() {
        val registry = registry(installed = setOf("en", "de"), inProgress = mapOf("fr" to 0.5f))

        val expected = catalogue.filter { it.languageTag in setOf("en", "de") }.sumOf { it.installedBytes }
        assertThat(registry.installedBytes()).isEqualTo(expected)
    }

    @Test
    fun `the available list is largest first so the big ones are visible before committing`() {
        val available = registry(installed = setOf("en")).available()

        val sizes = available.map { it.downloadBytes }
        assertThat(sizes).isEqualTo(sizes.sortedDescending())
    }

    @Test
    fun `a small pack is flagged as installable without asking`() {
        val small = catalogue.first { it.languageTag == "en" }
        val large = catalogue.first { it.languageTag == "ja" }

        assertThat(small.isSmall).isTrue()
        // Above 8 MB the UI asks first, because a user on mobile data cares.
        assertThat(large.isSmall).isFalse()
    }

    @Test
    fun `the default pack follows the system locale`() {
        val registry = registry(installed = setOf("en", "de", "fr"))

        assertThat(registry.defaultFor(Locale.GERMANY).languageTag).isEqualTo("de")
        assertThat(registry.defaultFor(Locale.FRANCE).languageTag).isEqualTo("fr")
    }

    @Test
    fun `a regional locale falls back to its language`() {
        val registry = registry(installed = setOf("en", "de"))

        // de-AT has no pack of its own and de is the right answer.
        assertThat(registry.defaultFor(Locale.forLanguageTag("de-AT")).languageTag).isEqualTo("de")
    }

    @Test
    fun `a locale with no pack falls back to English rather than to nothing`() {
        val registry = registry(installed = setOf("en", "de"))

        // An OCR pass with no language is meaningless, and a wrong-but-real attempt the user can
        // correct beats a feature that silently does nothing.
        assertThat(registry.defaultFor(Locale.forLanguageTag("sw")).languageTag).isEqualTo("en")
    }

    @Test
    fun `with nothing installed the default is still a real pack`() {
        val registry = registry(installed = emptySet())

        assertThat(registry.defaultFor(Locale.US)).isNotNull()
    }

    @Test
    fun `hasUsablePack is the gate the OCR feature reads`() {
        assertThat(registry(installed = setOf("en")).hasUsablePack).isTrue()
        assertThat(registry(installed = emptySet()).hasUsablePack).isFalse()
        // Installed but unsupported is not usable, which is what stops the feature claiming readiness.
        assertThat(registry(installed = setOf("ja"), supported = setOf("en")).hasUsablePack).isFalse()
    }

    @Test
    fun `with copies the registry with different sets`() {
        val base = registry(installed = setOf("en"))

        val updated = base.with(installed = setOf("en", "de"), inProgress = mapOf("fr" to 0.1f))

        assertThat(updated.stateOf("de")).isEqualTo(PackState.INSTALLED)
        assertThat(updated.stateOf("fr")).isEqualTo(PackState.DOWNLOADING)
        // The catalogue is shared, not copied: it is the same list every time.
        assertThat(updated.statuses()).hasSize(base.statuses().size)
    }
}
