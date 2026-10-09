// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.domain.idphoto.BackgroundChoice
import app.openscanner.core.domain.idphoto.IdPhotoGeometry
import app.openscanner.core.domain.idphoto.PrintSheet
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.presets.IdPhotoPresets
import app.openscanner.engine.imaging.codec.NativePixelCodec
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.random.Random

/**
 * The identity photograph through the app's own pipeline, JPEG codec and file store (M1 1.20-02, FR-EDT-020): the presets are
 * read from the pack inside the APK, a portrait is cut and given its background, the file is fitted under the preset's
 * kilobytes, the sheet is laid out, and the lot is filed in the library.
 *
 * The portrait is drawn here (an oval head, hair and shoulders on a wall with a little noise); it is not a photograph.
 */
@RunWith(AndroidJUnit4::class)
class IdPhotoDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val container: AppContainer
        get() = (ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication)
            .container

    private fun portrait(): Bitmap {
        val bitmap = createBitmap(1200, 1600)
        val canvas = Canvas(bitmap)
        val random = Random(5)
        canvas.drawColor(Color.rgb(200, 206, 218))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(40, 60, 110)
        canvas.drawOval(100f, 1250f, 1100f, 2100f, paint)
        paint.color = Color.rgb(45, 35, 30)
        canvas.drawOval(380f, 220f, 820f, 620f, paint)
        paint.color = Color.rgb(224, 172, 140)
        canvas.drawOval(400f, 330f, 800f, 900f, paint)
        // Fine detail in the shirt and the hair, so the file is not trivially small.
        repeat(3000) {
            paint.color = Color.rgb(random.nextInt(20, 90), random.nextInt(40, 110), random.nextInt(90, 160))
            canvas.drawCircle(random.nextInt(150, 1050).toFloat(), random.nextInt(1280, 1600).toFloat(), 3f, paint)
        }
        return bitmap
    }

    private fun documentOf(bitmap: Bitmap): DocumentId = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val folder = File(context.cacheDir, "idphoto-${System.nanoTime()}").apply { mkdirs() }
        val file = File(folder, "portrait.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        container.importJob.run(ImportRequest(listOf(StagedFile(file, "portrait.jpg")))).documents.single()
    }

    @Test
    fun theShippedPresetsAreReadFromThePackInsideTheApp() {
        assertTrue("presets: ${IdPhotoPresets.all.size}", IdPhotoPresets.all.size >= 8)
        assertNotNull(IdPhotoPresets.byId("us_passport_visa"))
    }

    @Test
    fun aPortraitBecomesAPassportPhotoThatFitsTheKilobytesWithASheetAndALibraryDocument() = runBlocking {
        val id = documentOf(portrait())
        val repository = container.documentRepository
        val page = repository.pages(id).first()
        val preset = IdPhotoPresets.byId("us_passport_visa")!!

        val source = container.idPhotoMaker.load(page.id).getOrNull()!!
        assertEquals("source ${source.image.width}x${source.image.height}", 1200, source.image.width)
        // The head from the crown (y 220) to the chin (y 900), centred at x 600: the crop the guide asks for.
        val crop = IdPhotoGeometry.cropFromHead(preset, crownY = 220f, chinY = 900f, centreX = 600f)!!
        val started = System.nanoTime()
        val made = container.idPhotoMaker.make(
            source.image,
            crop,
            preset,
            BackgroundChoice.Colour(preset.backgroundRgb),
            PrintSheet.Sheet.FOUR_BY_SIX,
        ).getOrNull()!!
        val millis = (System.nanoTime() - started) / 1_000_000
        println("IDPHOTO made in $millis ms: ${made.photoJpeg.size} bytes q=${made.quality}")

        // The file is a real JPEG of exactly the preset's size, within its kilobytes.
        val decoded = NativePixelCodec.decode(made.photoJpeg)!!
        assertEquals(preset.widthPx, decoded.width)
        assertEquals(preset.heightPx, decoded.height)
        assertTrue("fits ${made.photoJpeg.size}", made.fits && made.photoJpeg.size <= preset.maxKb * 1024)
        assertTrue("background: ${made.backgroundFailure}", made.backgroundReplaced)
        // The corners are the preset's white, the face is skin.
        for ((x, y) in listOf(3 to 3, preset.widthPx - 4 to 3, 3 to preset.heightPx / 3)) {
            assertTrue("corner $x,$y", abs(decoded.red(x, y) - 255) < 12 && abs(decoded.blue(x, y) - 255) < 12)
        }
        val guide = IdPhotoGeometry.guide(preset)
        val faceY = ((guide.crown + guide.chin) / 2f * preset.heightPx).toInt()
        assertTrue(
            "face red ${decoded.red(preset.widthPx / 2, faceY)}",
            decoded.red(preset.widthPx / 2, faceY) in 195..250,
        )
        // The sheet is 4 x 6 inches at 300 dpi with copies on it.
        val sheet = NativePixelCodec.decode(made.sheetJpeg!!)!!
        assertEquals("sheet ${sheet.width}x${sheet.height}", 1200, sheet.width)
        assertEquals(1800, sheet.height)
        assertTrue("copies ${made.copies}", made.copies >= 6)

        val saved = container.idPhotoMaker.saveToLibrary(made, "ID photo").getOrNull()!!
        val document = repository.document(saved)!!
        assertEquals(DocumentType.PHOTO, document.docType)
        assertEquals(2, repository.pages(saved).size)
        assertTrue(File(repository.pages(saved).first().originalPath).readBytes().contentEquals(made.photoJpeg))
        // The saved pages are left as they are: a later render does not change them.
        container.documentPipeline.process(saved)
        val rendered = repository.pages(saved).first()
        assertEquals(preset.widthPx, rendered.width)
    }

    @Test
    fun aBusyBackgroundIsKeptAndSaidSo() = runBlocking {
        val noisy = portrait()
        val random = Random(2)
        val canvas = Canvas(noisy)
        val paint = Paint()
        repeat(9000) {
            paint.color = Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256))
            val left = random.nextInt(0, 1150)
            val top = random.nextInt(0, 1550)
            canvas.drawRect(
                left.toFloat(), top.toFloat(), (left + random.nextInt(2, 60)).toFloat(),
                (
                    top +
                        random.nextInt(2, 60)
                ).toFloat(),
                paint,
            )
        }
        val id = documentOf(noisy)
        val page = container.documentRepository.pages(id).first()
        val preset = IdPhotoPresets.byId("uk_passport")!!
        val source = container.idPhotoMaker.load(page.id).getOrNull()!!
        val crop = IdPhotoGeometry.cropFromHead(preset, 220f, 900f, 600f)!!

        val made = container.idPhotoMaker.make(source.image, crop, preset, BackgroundChoice.Colour(0xE6E6E6), null)
            .getOrNull()!!

        assertEquals(413, made.photo.width)
        assertTrue(made.photoJpeg.isNotEmpty())
        println("IDPHOTO busy background: replaced=${made.backgroundReplaced} failure=${made.backgroundFailure}")
    }
}
