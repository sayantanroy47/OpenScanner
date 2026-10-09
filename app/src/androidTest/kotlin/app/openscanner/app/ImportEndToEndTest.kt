// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.model.SourceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Import through the whole real stack (M1 1.12-03, 1.12-05, 1.12-06): the app's own container, its Room database, its file
 * store, the platform decoders and MuPDF. Only the files come from outside - the corpus Pillow wrote
 * (`tools/import/make_fixtures.py`).
 */
@RunWith(AndroidJUnit4::class)
class ImportEndToEndTest {
    // The fifty-file import leaves fifty pages being read in the background; the next test class must not find them (M1 1.24).
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val application: OpenScannerApplication
        get() = ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication

    private val container: AppContainer get() = application.container

    private fun stage(vararg names: String, copies: Int = 1): List<StagedFile> {
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val folder = File(cache, "e2e-${System.nanoTime()}")
        folder.mkdirs()
        return names.flatMap { name ->
            (0 until copies).map { copy ->
                val target = File(folder, "$copy-$name")
                InstrumentationRegistry.getInstrumentation().context.assets.open("import/$name").use { input ->
                    target.outputStream().use { input.copyTo(it) }
                }
                StagedFile(target, name)
            }
        }
    }

    @Test
    fun picturesAndDocumentsBecomeDocumentsWithPagesAndAreHandedToTheFilePipeline() = runBlocking {
        val files = stage("photo.jpg", "rotated.jpg", "photo.png", "two-pages.pdf", "three-pages.tiff")

        val outcome = container.importJob.run(ImportRequest(files))

        assertEquals(emptyList<String>(), outcome.failed)
        // One document for the three pictures, one per PDF or TIFF.
        assertEquals(3, outcome.documents.size)
        assertEquals(8, outcome.pagesImported)
        val repository = container.documentRepository
        val pagesOf = outcome.documents.map { repository.pages(it) }
        assertEquals(listOf(3, 2, 3), pagesOf.map { it.size })
        assertTrue(outcome.documents.all { repository.document(it)!!.sourceMode == SourceMode.IMPORT })
        // Every page is a real file the pipeline can read, with the size the importer reported.
        pagesOf.flatten().forEach { page ->
            assertTrue("missing ${page.originalPath}", File(page.originalPath).length() > 0)
            assertTrue(page.width > 0 && page.height > 0)
        }
        // The picture that was stored sideways is upright: 80 wide, 60 high.
        val rotated = pagesOf[0][1]
        assertEquals(80, rotated.width)
        assertEquals(60, rotated.height)
        // The staged copies are gone.
        assertTrue(files.none { it.file.exists() })
    }

    @Test
    fun fiftyFilesImportWhileTheLibraryStaysResponsive() = runBlocking {
        val files = stage("photo.jpg", copies = 50)
        val repository = container.documentRepository
        val latencies = mutableListOf<Long>()
        // The first query opens the database and loads its classes; that is start-up, not what an import does to a library.
        repository.observeLiveCount().first()

        val import = launch(Dispatchers.Default) { container.importJob.run(ImportRequest(files)) }
        // The library's own queries, on the main thread, while the import is running.
        while (import.isActive) {
            withContext(Dispatchers.Main) {
                val started = System.nanoTime()
                repository.observeLiveCount().first()
                latencies += (System.nanoTime() - started) / 1_000_000
            }
            kotlinx.coroutines.delay(20)
        }
        import.join()

        assertTrue("no query ran during the import", latencies.isNotEmpty())
        // The 95th percentile: one query can land on a garbage collection or a scheduler hiccup, and that is not the import.
        val slowest = latencies.sorted()[(latencies.size * PERCENTILE / 100).coerceAtMost(latencies.size - 1)]
        assertTrue("the 95th percentile library query took $slowest ms during the import", slowest < 250)
        val live = repository.observeLive().first()
        val imported = live.first { it.sourceMode == SourceMode.IMPORT && it.pageCount == 50 }
        assertNotNull(imported)
    }

    @Test
    fun sharingToTheAppQueuesAnImportAndMakesTheDocument() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = stage("photo.png").single().file
        val before = container.documentRepository.observeLive().first().count { it.sourceMode == SourceMode.IMPORT }

        val share = Intent(Intent.ACTION_SEND)
            .setClassName(context.packageName, "app.openscanner.app.ImportActivity")
            .setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, Uri.fromFile(file))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(share)

        // The activity copies the file in, queues the work and finishes; the work runs in WorkManager.
        var after = before
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (after == before && System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(250)
            after = container.documentRepository.observeLive().first().count { it.sourceMode == SourceMode.IMPORT }
        }
        assertEquals("the shared picture did not become a document", before + 1, after)
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
        const val PERCENTILE = 95
    }
}
