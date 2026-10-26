// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.app.result.ScanForResultActivity
import app.openscanner.app.result.ScanIntentRequest
import app.openscanner.app.result.ScanResultDelivery
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.ReturnRoute
import app.openscanner.feature.camera.contract.ScanContract
import app.openscanner.feature.camera.contract.ScanFormat
import app.openscanner.feature.camera.contract.ScanIntents
import app.openscanner.feature.camera.contract.ScanRequest
import app.openscanner.feature.camera.contract.ScanResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The scanner answering another app (M1 1.13-05, 1.13-06).
 *
 * The camera is not driven here - there is no hand to hold a page up to it - so each test starts from a document that was
 * scanned (imported from the corpus, which is how a scanned page arrives too) and checks what the caller would receive. The
 * activity tests check the other end: what it does when it is started, and when the person cancels.
 */
@RunWith(AndroidJUnit4::class)
class ScanForResultTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val application get() = context as OpenScannerApplication
    private val container get() = application.container

    @Before
    fun cameraPermission() {
        // The camera asks for its permission the first time it is shown, and the system's dialog would cover the screen the
        // test is about. Granting it is what a person who has used the app before has already done.
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("pm grant ${context.packageName} android.permission.CAMERA").close()
    }

    private fun firstFive(uri: android.net.Uri): ByteArray =
        context.contentResolver.openInputStream(uri)!!.use { stream -> ByteArray(5).also { stream.read(it) } }

    private fun scannedDocument(pages: Int = 2): DocumentId = runBlocking {
        val folder = File(context.cacheDir, "scan-${System.nanoTime()}").apply { mkdirs() }
        val files = (0 until pages).map { index ->
            val target = File(folder, "$index.jpg")
            InstrumentationRegistry.getInstrumentation().context.assets.open("import/photo.jpg").use { input ->
                target.outputStream().use { input.copyTo(it) }
            }
            StagedFile(target, "page-$index.jpg")
        }
        container.importJob.run(ImportRequest(files)).documents.single()
    }

    private suspend fun export(documentId: DocumentId, spec: ExportSpec): ExportArtifact {
        val document = container.documentRepository.document(documentId) ?: error("no document $documentId")
        val result = container.exportDocument.export(document, spec)
        return result.getOrNull() ?: error("export failed: ${result.errorOrNull()}")
    }

    private fun request(
        kind: ScanIntentRequest.Kind = ScanIntentRequest.Kind.SCAN,
        format: ScanFormat = ScanFormat.PDF,
        output: Uri? = null,
    ) = ScanIntentRequest(kind, mode = null, format = format, maxBytes = null, keepCopy = false, output = output)

    @Test
    fun aPlainRequestGetsAContentUriItCanReadAndNothingElse() = runBlocking {
        val artifact = export(scannedDocument(), ExportSpec(ExportFormat.PDF))

        val answer = ScanResultDelivery(context).deliver(request(), artifact, pages = 2, documentId = null)

        val uri = answer.data!!
        assertEquals("content", uri.scheme)
        assertEquals("application/pdf", answer.type)
        assertTrue(answer.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(2, answer.getIntExtra(ScanIntents.EXTRA_PAGES, 0))
        assertNull(answer.getStringExtra(ScanIntents.EXTRA_DOCUMENT))
        val head = firstFive(uri)
        assertEquals("%PDF-", String(head))
    }

    @Test
    fun aCallerThatNamedAFileOutputIsNotWrittenToAndGetsTheSharedAnswer() = runBlocking {
        val artifact = export(scannedDocument(), ExportSpec(ExportFormat.PDF))
        val target = File(context.cacheDir, "caller-output-${System.nanoTime()}.pdf")
        val asked = ScanIntentRequest.from(
            Intent(ScanIntents.ACTION_SCAN).putExtra(MediaStore.EXTRA_OUTPUT, Uri.fromFile(target)),
        )!!

        val answer = ScanResultDelivery(context).deliver(asked, artifact, pages = 2, documentId = null)

        assertFalse(target.exists())
        assertEquals("content", answer.data!!.scheme)
        assertTrue(answer.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }

    @Test
    fun anImageCaptureWithNoOutputGetsASmallThumbnailLikeThePlatformCamera() = runBlocking {
        val artifact = export(
            scannedDocument(),
            ExportSpec(ExportFormat.LONG_IMAGE, pageRange = PageRange.Single(0)),
        )

        val answer = ScanResultDelivery(context).deliver(
            request(ScanIntentRequest.Kind.IMAGE_CAPTURE, ScanFormat.IMAGE),
            artifact,
            pages = 1,
            documentId = null,
        )

        val thumbnail = answer.getParcelableExtra<Bitmap>("data")
        assertNotNull(thumbnail)
        assertTrue(maxOf(thumbnail!!.width, thumbnail.height) <= 512)
        assertNull(answer.data)
    }

    @Test
    fun aSizeCapIsMetByTheExportTheCallerAsksFor() = runBlocking {
        val documentId = scannedDocument(pages = 3)
        val original = export(documentId, ExportSpec(ExportFormat.PDF))

        val capped = export(documentId, ExportSpec(ExportFormat.PDF, maxBytes = original.sizeBytes / 2))

        assertTrue(
            "${capped.sizeBytes} is not under half of ${original.sizeBytes}",
            capped.sizeBytes < original.sizeBytes,
        )
        assertEquals(original.sizeBytes / 2, capped.capBytes)
    }

    @Test
    fun theContractReadsTheActivitysAnswerBackIntoTheCallersTypes() = runBlocking {
        val artifact = export(scannedDocument(), ExportSpec(ExportFormat.PDF))
        val answer = ScanResultDelivery(context).deliver(request(), artifact, pages = 2, documentId = "doc-7")

        val result = ScanContract().parseResult(Activity.RESULT_OK, answer)

        result as ScanResult.Success
        assertEquals(answer.data, result.uri)
        assertEquals("application/pdf", result.mimeType)
        assertEquals(2, result.pages)
        assertEquals(File(artifact.path).length(), result.sizeBytes)
        assertEquals("doc-7", result.documentId)
    }

    @Test
    fun anIntentItDoesNotAnswerFinishesAtOnceAsCancelled() {
        val intent = Intent(Intent.ACTION_VIEW).setClassName(context.packageName, ScanForResultActivity.NAME)

        ActivityScenario.launchActivityForResult<ScanForResultActivity>(intent).use { scenario ->
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
    }

    @Test
    fun theCallersRequestOpensTheCameraAndLeavingItCancelsTheRequest() {
        val intent = ScanContract(context.packageName).createIntent(
            context,
            ScanRequest(mode = "receipt", format = ScanFormat.PDF, maxBytes = 200_000L),
        )

        ActivityScenario.launchActivityForResult<ScanForResultActivity>(intent).use { scenario ->
            waitFor { container.navigator.current is app.openscanner.core.navigation.CameraRoute }
            val camera = container.navigator.current as app.openscanner.core.navigation.CameraRoute
            assertEquals("receipt", camera.modeId)
            assertEquals(200_000L, container.scanRequests.request?.maxBytes)

            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            waitFor { scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED }

            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
        assertNull(container.scanRequests.request)
    }

    @Test
    fun confirmingOnTheReturnSheetSendsTheScanAndRemovesItFromTheLibraryUnlessKept() {
        val documentId = scannedDocument()
        val intent = ScanContract(context.packageName).createIntent(context, ScanRequest(format = ScanFormat.PDF))

        ActivityScenario.launchActivityForResult<ScanForResultActivity>(intent).use { scenario ->
            waitFor { container.scanRequests.request != null }
            // The review has finished: the scan is a document, and the activity turns "open it" into "share it".
            scenario.onActivity { container.navigator.replaceAll(ReturnRoute(documentId.value)) }
            compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText("Share").fetchSemanticsNodes().isNotEmpty() }
            compose.waitUntil(TIMEOUT_MS) { sendIsEnabled() }
            compose.onNodeWithText("Share").performClick()
            waitFor("the activity to finish; on screen: ${screen()}") {
                scenario.state == androidx.lifecycle.Lifecycle.State.DESTROYED
            }

            val answer = scenario.result
            assertEquals(Activity.RESULT_OK, answer.resultCode)
            val uri = answer.resultData.data!!
            val head = firstFive(uri)
            assertEquals("%PDF-", String(head))
            assertEquals(2, answer.resultData.getIntExtra(ScanIntents.EXTRA_PAGES, 0))
        }
        // The caller did not ask to keep a copy, so nothing is left in the library.
        assertNull(runBlocking { container.documentRepository.document(documentId) })
    }

    private fun sendIsEnabled(): Boolean = runCatching {
        compose.onNodeWithText("Share").assertIsEnabled()
        true
    }.getOrDefault(false)

    private fun waitFor(what: String = "a condition", condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(100)
        assertTrue("timed out waiting for $what", condition())
    }

    private fun screen(): String = runCatching {
        compose.onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().joinToString { node ->
            node.config.toString()
        }
    }.getOrDefault("nothing")

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
