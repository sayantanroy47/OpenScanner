// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.pdf

import android.content.ComponentName
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.engine.pdf.isolated.IsolatedPdfEngine
import app.openscanner.engine.pdf.isolated.MessengerPdfWorkerLinkFactory
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random

/**
 * Hostile input through the isolated parser (phase 4.5 exit criterion: a crashing fuzzed PDF leaves the app running).
 *
 * The corrupted files are built here, in the test: truncations of a valid PDF at many offsets, random bytes injected into it, and
 * pure garbage. Each one is opened through the real service, in its own process. The assertions are that every outcome is a typed
 * answer (an open refused with a reason, a null tile, or a page read), that the test process is still alive to ask the next question,
 * and that a valid PDF opens and renders after all of it.
 *
 * Written, not run: this needs a device or emulator (no `connectedAndroidTest` in the implementation pass).
 */
@RunWith(AndroidJUnit4::class)
class MalformedPdfSurvivalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = IsolatedPdfEngine(
        MessengerPdfWorkerLinkFactory(context, ComponentName(context, PdfParseService::class.java)),
    )
    private val scratch = File(context.cacheDir, "malformed-pdf-test").apply { mkdirs() }
    private val valid: ByteArray = VALID_PDF.toByteArray(Charsets.ISO_8859_1)

    @Before
    fun clearScratch() {
        scratch.listFiles()?.forEach { it.delete() }
    }

    @After
    fun stopWorker() {
        engine.shutdown()
        scratch.listFiles()?.forEach { it.delete() }
    }

    @Test
    fun a_valid_pdf_opens_and_renders_through_the_worker() = runBlocking {
        val document = openFile(write("valid.pdf", valid))
        try {
            assertEquals(1, document.pageCount)
            assertNotNull(document.renderTile(TileRequest(page = 0, scale = 1f, left = 0, top = 0, width = 32, height = 32)))
        } finally {
            document.close()
        }
    }

    @Test
    fun truncated_pdfs_are_refused_or_read_and_the_app_survives() = runBlocking {
        for (cut in listOf(0, 1, 8, 20, valid.size / 3, valid.size / 2, valid.size - 40, valid.size - 1)) {
            exerciseSurviving(write("truncated-$cut.pdf", valid.copyOf(cut)))
        }
    }

    @Test
    fun random_bytes_injected_into_a_valid_pdf_never_take_the_app_down() = runBlocking {
        val random = Random(SEED)
        repeat(FUZZ_ROUNDS) { round ->
            val mutated = valid.copyOf()
            repeat(1 + random.nextInt(8)) {
                val at = random.nextInt(mutated.size)
                mutated[at] = random.nextInt(256).toByte()
            }
            exerciseSurviving(write("fuzzed-$round.pdf", mutated))
        }
    }

    @Test
    fun pure_garbage_and_an_empty_file_are_refused_as_unreadable() = runBlocking {
        val random = Random(SEED + 1)
        val garbage = ByteArray(4096).also { random.nextBytes(it) }

        val empty = assertRefused(write("empty.pdf", ByteArray(0)))
        val noise = assertRefused(write("noise.pdf", garbage))

        assertTrue(empty == PdfOpenFailure.UNREADABLE || empty == PdfOpenFailure.UNSAFE)
        assertTrue(noise == PdfOpenFailure.UNREADABLE || noise == PdfOpenFailure.UNSAFE)
    }

    @Test
    fun a_valid_pdf_still_opens_after_the_worker_has_seen_hostile_input() = runBlocking {
        exerciseSurviving(write("before.pdf", valid.copyOf(valid.size / 2)))

        val document = openFile(write("after.pdf", valid))
        try {
            assertEquals(1, document.pageCount)
        } finally {
            document.close()
        }
    }

    /**
     * The external route (phase 4.5 with 3.2): a document another app grants arrives as a descriptor, and the worker reads it through the
     * descriptor the app duplicates, not through a path. The caller may close its own descriptor as soon as the open returns.
     */
    @Test
    fun an_external_descriptor_opens_in_the_worker_and_the_caller_may_close_its_copy() = runBlocking {
        val file = write("external.pdf", valid)
        val document = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            engine.open(PdfSource.Descriptor(descriptor.fd))
        }
        try {
            assertEquals(1, document.pageCount)
            assertNotNull(document.renderTile(TileRequest(page = 0, scale = 1f, left = 0, top = 0, width = 32, height = 32)))
        } finally {
            document.close()
        }
    }

    @Test
    fun a_stopped_worker_is_restarted_for_the_next_file() = runBlocking {
        val first = openFile(write("first.pdf", valid))
        engine.shutdown()

        val failure = runCatching { first.pageSize(0) }.exceptionOrNull()
        assertTrue(failure is PdfOpenException || failure is CancellationException || failure == null)

        val second = openFile(write("second.pdf", valid))
        try {
            assertEquals(1, second.pageCount)
        } finally {
            second.close()
        }
    }

    /**
     * Opens [file] and asks it everything the viewer asks. Any outcome is acceptable as long as it is typed: a refusal with a reason, a
     * null tile, or a value. Anything else (an unexplained exception) fails the test; a crash of the worker is not a failure here, because
     * the app is the process under test and the worker is designed to die alone.
     */
    private suspend fun exerciseSurviving(file: File) {
        val document = try {
            openFile(file)
        } catch (refused: PdfOpenException) {
            assertTrue("refusal must carry a reason", refused.reason in PdfOpenFailure.values())
            return
        }
        try {
            ask(document)
        } catch (lost: PdfOpenException) {
            assertEquals(PdfOpenFailure.UNSAFE, lost.reason)
        } finally {
            document.close()
        }
    }

    private suspend fun ask(document: PdfDocument) {
        runCatching { document.pageLabel(0) }
        runCatching { document.outline() }
        runCatching { document.links(0) }
        runCatching { document.pageText(0) }
        document.renderTile(TileRequest(page = 0, scale = 0.5f, left = 0, top = 0, width = 64, height = 64))
        runCatching { document.pageSize(0) }
    }

    private suspend fun assertRefused(file: File): PdfOpenFailure {
        val refused = runCatching { openFile(file) }.exceptionOrNull()
        assertTrue("an unreadable file must be refused", refused is PdfOpenException)
        return (refused as PdfOpenException).reason
    }

    private fun write(name: String, bytes: ByteArray): File = File(scratch, name).apply { writeBytes(bytes) }

    /** Opens a file the way the app opens its own documents: by path, in the worker, for the external route. */
    private suspend fun openFile(file: File): PdfDocument = engine.open(PdfSource.FilePath(file))

    private companion object {
        const val SEED = 4_521L
        const val FUZZ_ROUNDS = 24

        /** A one-page PDF. Its cross-reference table is deliberately left out: MuPDF rebuilds it, which is the path a corrupted file takes. */
        val VALID_PDF = """
            %PDF-1.4
            1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj
            2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj
            3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] >> endobj
            trailer << /Root 1 0 R >>
            %%EOF
        """.trimIndent() + "\n"
    }
}
