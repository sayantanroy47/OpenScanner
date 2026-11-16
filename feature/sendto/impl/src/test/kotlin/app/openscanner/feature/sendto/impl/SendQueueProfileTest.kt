// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.send.UploadQueueRepository
import app.openscanner.core.database.UploadJobState
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.sendto.SendToSettings
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.ReasonKeys
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * What a destination profile changes about a send (M7 phase 7.1, FR-SND-008): the destination it goes to, the format, the name, the
 * compression, the password, the subfolder and the conflict rule, and what the policy and a deleted profile do to a send already queued.
 */
class SendQueueProfileTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var dao: FakeUploadJobDao
    private lateinit var source: FakeSendSource
    private lateinit var scheduler: RecordingScheduler
    private lateinit var settings: TypedSettingsStore<SendToSettings>
    private lateinit var profiles: ProfileStore
    private lateinit var vault: MemorySecretVault
    private lateinit var folder: ScriptedDestination
    private lateinit var drive: ScriptedDestination
    private val docId = DocumentId("doc-1")

    @Before
    fun setUp() {
        dao = FakeUploadJobDao()
        source = FakeSendSource(temp.newFolder("exports"))
        scheduler = RecordingScheduler()
        // A folder is chosen, so a profile that sends to the folder can be queued.
        settings = settingsStore(SendToSettings(defaultFolderUri = "content://tree/exports"))
        vault = MemorySecretVault()
        profiles = profileStore(vault = vault)
        folder = ScriptedDestination(
            id = DestinationIds.FOLDER,
            results = mutableListOf(UploadResult.Stored("remote-1", remoteSize = 18)),
        )
        drive = ScriptedDestination(
            id = DestinationIds.DRIVE,
            order = 2,
            results = mutableListOf(UploadResult.Stored("drive-1", remoteSize = null)),
        )
        source.documents[docId] = document()
    }

    private fun queue(
        policy: DestinationPolicy = DestinationPolicy.ALLOW_ALL,
        destinations: Set<UploadDestination> = setOf(folder, drive),
    ): SendQueue = sendQueueOf(
        queue = UploadQueueRepository(dao, TestDispatchers(eager = true)),
        destinations = destinations,
        source = source,
        settings = settings,
        scheduler = scheduler,
        profiles = profiles,
        policy = policy,
    )

    /** Saves a profile and returns it as stored. A [password] is written to the vault, as the editor writes it. */
    private suspend fun profile(
        name: String = "Accounts",
        destination: String = DestinationIds.FOLDER,
        subfolder: String? = null,
        format: ExportFormat = ExportFormat.PDF,
        template: String? = null,
        preset: String? = null,
        conflict: ConflictPolicy = ConflictPolicy.KEEP_BOTH,
        password: String? = null,
    ): DestinationProfile = profiles.save(
        DestinationProfile(
            id = 0,
            name = name,
            destinationId = destination,
            subfolder = subfolder,
            format = format.id,
            namingTemplate = template,
            compressionPresetId = preset,
            hasPassword = false,
            conflict = conflict.name,
            order = 0,
            createdAt = 0,
        ),
        password?.let { PasswordChange.Set(it) } ?: PasswordChange.Keep,
    )

    private fun DestinationProfile.ref(): String = DestinationIds.profile(id)

    // --- resolving a profile ---------------------------------------------------------------

    @Test
    fun `a send to a profile is queued under the profile's id, not its destination's`() = runBlocking {
        val accounts = profile()
        val result = queue().request(docId, accounts.ref())
        assertTrue("expected Queued but was $result", result is SendRequest.Queued)
        assertEquals("profile:${accounts.id}", dao.all().single().destinationId)
        assertEquals(1, scheduler.scheduled.size)
    }

    @Test
    fun `running a profile send uses its destination, its subfolder, its name, its conflict rule and the document id`() = runBlocking {
        val accounts = profile(
            destination = DestinationIds.FOLDER,
            subfolder = "Invoices/2026",
            template = "{title} paid",
            conflict = ConflictPolicy.REPLACE,
        )
        val queue = queue()
        queue.request(docId, accounts.ref())
        assertEquals(SendStep.DONE, queue.run(dao.all().single().id))

        val sent = folder.requests.single()
        assertEquals("Invoices/2026", sent.subfolder)
        assertEquals(ConflictPolicy.REPLACE, sent.conflict)
        assertEquals("doc-1", sent.documentId)
        assertEquals("Invoice March paid.pdf", sent.displayName)
        assertEquals("Invoice March paid", source.exports.single().filename)
        assertEquals(UploadJobState.SENT.name, dao.all().single().state)
    }

    @Test
    fun `a profile that names no template takes the template from the send settings`() = runBlocking {
        settings = settingsStore(SendToSettings(defaultFolderUri = "content://tree/exports", filenameTemplate = "Receipt {title}"))
        val accounts = profile(template = null)
        val queue = queue()
        queue.request(docId, accounts.ref())
        queue.run(dao.all().single().id)
        assertEquals("Receipt Invoice March.pdf", folder.requests.single().displayName)
    }

    @Test
    fun `a profile writes its own format, not the one the settings ask for`() = runBlocking {
        settings = settingsStore(SendToSettings(defaultFolderUri = "content://tree/exports", sendFormat = "pdf"))
        val accounts = profile(format = ExportFormat.ZIP)
        val queue = queue()
        queue.request(docId, accounts.ref())
        queue.run(dao.all().single().id)
        assertEquals(ExportFormat.ZIP, source.exports.single().format)
        assertEquals("Invoice March.zip", folder.requests.single().displayName)
    }

    @Test
    fun `a compression preset applies when it makes the profile's format, and is ignored when it does not`() = runBlocking {
        val small = profile(name = "Small", preset = "email_5mb", format = ExportFormat.PDF)
        val queue = queue()
        queue.request(docId, small.ref())
        queue.run(dao.all().single().id)
        assertEquals(5L * 1024 * 1024, source.exports.single().maxBytes)

        val zipped = profile(name = "Zipped", preset = "email_5mb", format = ExportFormat.ZIP)
        queue.request(docId, zipped.ref())
        queue.run(dao.all().first { it.destinationId == zipped.ref() }.id)
        assertNull("a PDF preset must not change a ZIP", source.exports.last().maxBytes)
    }

    @Test
    fun `a profile with a password sends the protected copy, made with that password`() = runBlocking {
        val locked = profile(password = "s3cret")
        val queue = queue()
        queue.request(docId, locked.ref())
        queue.run(dao.all().single().id)

        assertEquals(listOf("s3cret"), source.protections)
        val sent = folder.requests.single()
        assertTrue("the protected copy is what is sent: ${sent.file.name}", sent.file.name.endsWith(".protected.pdf"))
        assertEquals(UploadJobState.SENT.name, dao.all().single().state)
    }

    @Test
    fun `a password the vault cannot give fails the send with a reason, and sends nothing`() = runBlocking {
        val locked = profile(password = "s3cret")
        vault.values.clear()
        val queue = queue()
        queue.request(docId, locked.ref())
        queue.run(dao.all().single().id)

        assertEquals(UploadJobState.FAILED.name, dao.all().single().state)
        assertEquals(SendQueue.REASON_PASSWORD_MISSING, dao.all().single().reasonKey)
        assertTrue(folder.requests.isEmpty())
    }

    @Test
    fun `a PDF that cannot be protected fails the send with a reason`() = runBlocking {
        val locked = profile(password = "s3cret")
        source.protectFails = true
        val queue = queue()
        queue.request(docId, locked.ref())
        queue.run(dao.all().single().id)

        assertEquals(SendQueue.REASON_PROTECT_FAILED, dao.all().single().reasonKey)
        assertTrue(folder.requests.isEmpty())
    }

    /**
     * A source whose export is a folder of two parts, as ExportDocument.inParts makes a PDF cut to fit a size cap. Its protect writes each
     * part into a protected folder of its own, or fails as [protectFails] says, and records what it was asked to protect.
     */
    private fun partsSource(protectFails: Boolean, protectedFrom: MutableList<String>): SendSource = object : SendSource by source {
        override suspend fun export(document: Document, spec: ExportSpec): OsResult<ExportArtifact> {
            val parts = File(temp.root, "parts-${document.id.value}").apply {
                mkdirs()
                File(this, "Invoice (1 of 2).pdf").writeText("part one")
                File(this, "Invoice (2 of 2).pdf").writeText("part two")
            }
            return OsResult.success(
                ExportArtifact(
                    path = parts.absolutePath,
                    format = ExportFormat.PDF,
                    mimeType = ExportFormat.PDF.mimeType,
                    sizeBytes = 16,
                    displayName = "Invoice.pdf",
                    parts = 2,
                ),
            )
        }

        override suspend fun protect(artifact: ExportArtifact, password: String): OsResult<ExportArtifact> {
            protectedFrom += artifact.path
            if (protectFails) return OsResult.failure(OsError.Failed(SendQueue.REASON_PROTECT_FAILED, null))
            val locked = File(temp.root, "locked-${File(artifact.path).name}").apply { mkdirs() }
            ShareIntents.partFilesOf(File(artifact.path)).forEach { File(locked, it.name).writeText("locked ${it.name}") }
            return OsResult.success(
                artifact.copy(path = locked.absolutePath, sizeBytes = locked.listFiles().orEmpty().sumOf { it.length() }),
            )
        }
    }

    @Test
    fun `a password-protected PDF cut into parts is protected part by part, and every part is sent`() = runBlocking {
        val locked = profile(password = "s3cret")
        val protectedFrom = mutableListOf<String>()
        val twoParts = ScriptedDestination(
            id = DestinationIds.FOLDER,
            results = mutableListOf(
                UploadResult.Stored("part-1", remoteSize = null),
                UploadResult.Stored("part-2", remoteSize = null),
            ),
        )
        val queue = sendQueueOf(
            queue = UploadQueueRepository(dao, TestDispatchers(eager = true)),
            destinations = setOf(twoParts),
            source = partsSource(protectFails = false, protectedFrom = protectedFrom),
            settings = settings,
            scheduler = scheduler,
            profiles = profiles,
        )
        queue.request(docId, locked.ref())
        queue.run(dao.all().single().id)

        assertEquals(1, protectedFrom.size)
        assertEquals(UploadJobState.SENT.name, dao.all().single().state)
        assertEquals(
            listOf("Invoice (1 of 2).pdf", "Invoice (2 of 2).pdf"),
            twoParts.requests.map { it.file.name },
        )
        assertTrue(twoParts.requests.all { it.file.path.contains("locked-") })
    }

    @Test
    fun `a password-protected PDF cut into parts that fails to protect sends nothing, and says it could not be protected`() = runBlocking {
        val locked = profile(password = "s3cret")
        val twoParts = ScriptedDestination(id = DestinationIds.FOLDER, results = mutableListOf())
        val queue = sendQueueOf(
            queue = UploadQueueRepository(dao, TestDispatchers(eager = true)),
            destinations = setOf(twoParts),
            source = partsSource(protectFails = true, protectedFrom = mutableListOf()),
            settings = settings,
            scheduler = scheduler,
            profiles = profiles,
        )
        queue.request(docId, locked.ref())
        queue.run(dao.all().single().id)

        assertEquals(SendQueue.REASON_PROTECT_FAILED, dao.all().single().reasonKey)
        assertTrue(twoParts.requests.isEmpty())
    }

    @Test
    fun `a request for a profile that does not exist is refused`() = runBlocking {
        assertEquals(SendRequest.NoDestination, queue().request(docId, DestinationIds.profile(99)))
        assertTrue(dao.all().isEmpty())
    }

    @Test
    fun `a queued send whose profile was deleted fails with a reason`() = runBlocking {
        val accounts = profile()
        val queue = queue()
        queue.request(docId, accounts.ref())
        profiles.delete(accounts.id)

        queue.run(dao.all().single().id)

        assertEquals(UploadJobState.FAILED.name, dao.all().single().state)
        assertEquals(SendQueue.REASON_PROFILE_GONE, dao.all().single().reasonKey)
        assertTrue(folder.requests.isEmpty())
    }

    @Test
    fun `the same profile sending the same revision twice is not sent twice`() = runBlocking {
        val accounts = profile()
        val queue = queue()
        queue.request(docId, accounts.ref())
        queue.run(dao.all().single().id)
        scheduler.scheduled.clear()

        val again = queue.request(docId, accounts.ref())

        assertTrue("expected AlreadySent but was $again", again is SendRequest.AlreadySent)
        assertTrue(scheduler.scheduled.isEmpty())
        assertEquals(1, folder.requests.size)
    }

    @Test
    fun `two profiles on the same destination are two sends of the same document`() = runBlocking {
        val first = profile(name = "Accounts", subfolder = "A")
        val second = profile(name = "Archive", subfolder = "B")
        val queue = queue()
        queue.request(docId, first.ref())
        queue.request(docId, second.ref())
        assertEquals(2, dao.all().size)
    }

    // --- the policy (D6) -----------------------------------------------------------------------

    @Test
    fun `a destination the policy refuses cannot be asked for, directly or through a profile`() = runBlocking {
        val onlyFolder = DestinationPolicy { it == DestinationIds.FOLDER }
        val onDrive = profile(name = "Drive", destination = DestinationIds.DRIVE)
        val queue = queue(policy = onlyFolder)
        assertEquals(SendRequest.NoDestination, queue.request(docId, DestinationIds.DRIVE))
        assertEquals(SendRequest.NoDestination, queue.request(docId, onDrive.ref()))
        assertTrue(dao.all().isEmpty())
    }

    @Test
    fun `a queued send is failed as not allowed when the policy stops the destination before it runs`() = runBlocking {
        var folderAllowed = true
        val policy = DestinationPolicy { id -> id != DestinationIds.FOLDER || folderAllowed }
        val accounts = profile()
        val queue = queue(policy = policy)
        queue.request(docId, accounts.ref())

        folderAllowed = false
        queue.run(dao.all().single().id)

        assertEquals(UploadJobState.FAILED.name, dao.all().single().state)
        assertEquals(ReasonKeys.NOT_ALLOWED, dao.all().single().reasonKey)
        assertTrue(folder.requests.isEmpty())
    }

    @Test
    fun `the rules see every allowed destination and every profile on an allowed destination, and nothing else`() = runBlocking {
        val onDrive = profile(name = "Drive", destination = DestinationIds.DRIVE)
        val onFolder = profile(name = "Folder")
        val sender = SendQueueRuleSender(queue(policy = DestinationPolicy { it != DestinationIds.DRIVE }))
        val offered = sender.offered()
        assertEquals(setOf(DestinationIds.FOLDER, onFolder.ref()), offered)
        assertTrue(onDrive.ref() !in offered)
        assertTrue(DestinationIds.DRIVE !in offered)
    }
}
