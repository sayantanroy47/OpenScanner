// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.evidence.EvidenceProblem
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Quad
import app.openscanner.core.model.RecipeOp
import app.openscanner.core.model.RecipeOpIds
import app.openscanner.engine.imaging.codec.NativePixelCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipFile

/**
 * An evidence document through the app's own pipeline on a device (M1 1.23): sealed with the phone's Keystore key when it is
 * finished, checked, stamped in its render and not in its original, exported with its record, and found broken when a page
 * is changed afterwards.
 *
 * The photograph is drawn. This shows the chain works on the real Keystore, JPEG codec and file store; it says nothing about
 * what a person does with a phone's location or clock.
 */
@RunWith(AndroidJUnit4::class)
class EvidenceDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val container: AppContainer
        get() = (ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication)
            .container

    private fun picture(): ByteArray {
        val bitmap = createBitmap(640, 480)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(235, 235, 225))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(40, 60, 120) }
        canvas.drawRect(80f, 60f, 560f, 120f, paint)
        canvas.drawRect(80f, 160f, 400f, 200f, paint)
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        return out.toByteArray()
    }

    @Test
    fun a_finished_evidence_document_is_sealed_stamped_exported_and_found_broken_when_changed() = runBlocking {
        val repository = container.documentRepository
        val doc = repository.create(title = "Evidence", docType = DocumentType.EVIDENCE, isDraft = false)
        val id = Ids.page()
        val original = container.fileStore.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(picture())
        }
        repository.addPage(doc.id, original.absolutePath, "hash", "capture", pageId = id, width = 640, height = 480)
        val stamp = "2026-10-09 09:41:07 UTC"
        repository.updateRecipe(
            id,
            repository.page(id)!!.recipe.copy(
                quad = Quad.FULL,
                capturedQuad = Quad.FULL,
                filter = FilterRef(FilterIds.ORIGINAL),
                orientationChecked = true,
                straighten = 0f,
                ops = listOf(RecipeOp(RecipeOpIds.STAMP, parameters = mapOf("text" to stamp))),
            ),
        )
        container.evidenceService.note(doc.id, null, stamp = true)

        val processed = container.documentPipeline.process(doc.id)
        assertTrue(processed.toString(), processed.isSuccess)

        // Sealed by the pipeline, with the Keystore key, and the record holds.
        val verdict = container.evidenceService.verify(doc.id)
        assertNotNull("no record was made", verdict)
        assertTrue(verdict!!.problems.toString(), verdict.valid)
        assertEquals(container.evidenceService.ownKeyFingerprint(), verdict.keyFingerprint)
        assertTrue(verdict.manifest!!.stamp)
        assertTrue(container.evidenceSigner.isNonExportable())

        // The stamp is in the render and not in the original: the band along the bottom left (here, its padding beside the
        // first letter) is dark only in the render.
        val render = NativePixelCodec.decode(File(repository.page(id)!!.renderPath!!).readBytes())!!
        val plain = NativePixelCodec.decode(original.readBytes())!!
        fun bottomLeft(image: app.openscanner.engine.imaging.PixelImage) =
            image.grey(1, image.height - 3)
        assertTrue("render ${bottomLeft(render)}", bottomLeft(render) < 100)
        assertTrue("original ${bottomLeft(plain)}", bottomLeft(plain) > 180)

        // Exported with its record, and the file checks out on its own.
        val artifact = container.exportDocument
            .export(repository.document(doc.id)!!, ExportSpec(ExportFormat.EVIDENCE))
            .getOrNull()
        assertNotNull(artifact)
        ZipFile(artifact!!.path).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            assertTrue(names.toString(), names.containsAll(listOf("pages/page-001.jpg", "evidence/manifest.json")))
        }
        val exported = File(artifact.path).inputStream().use { container.evidenceService.verifyExport(it) }
        assertTrue(exported!!.problems.toString(), exported.valid)

        // A page changed afterwards is found, by name.
        original.writeBytes(original.readBytes().also { it[100] = (it[100] + 1).toByte() })
        val broken = container.evidenceService.verify(doc.id)!!
        assertFalse(broken.valid)
        assertEquals(listOf<EvidenceProblem>(EvidenceProblem.PageChanged("pages/page-001.jpg")), broken.problems)
    }
}
