// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.time.Instant

/**
 * The PNG export (A10a-011): one PNG per page in a folder, opaque, so the file holds no alpha channel. Runs under Robolectric with the
 * native graphics, as the other picture exports' tests do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PngExporterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val document = Document(
        id = DocumentId("d1"),
        title = "Contract",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    /** A page of one colour, held as the JPEG the app keeps pages in. */
    private fun jpegPage(index: Int): ExportPage {
        val bitmap = createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(200, 30, 30))
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        bitmap.recycle()
        return ExportPage(index, bytes, 40, 60)
    }

    @Test
    fun each_page_is_a_png_in_one_folder_with_no_alpha_channel() = runTest {
        val folder = temp.root.resolve("contract_png").path

        val artifact = PngExporter(TestDispatchers(eager = true))
            .export(document, listOf(jpegPage(0), jpegPage(1)), ExportSpec(ExportFormat.PNG), folder)

        assertThat(artifact.format).isEqualTo(ExportFormat.PNG)
        assertThat(artifact.mimeType).isEqualTo("image/png")
        val files = File(artifact.path).listFiles().orEmpty().sortedBy { it.name }
        assertThat(files).hasSize(2)
        assertThat(files.map { it.extension }).containsExactly("png", "png").inOrder()
        // The IHDR chunk follows the 8-byte signature, the 4-byte length and the "IHDR" tag: its colour type is the byte at 25.
        // 2 is RGB; 6 would be RGB with an alpha channel.
        val header = files.first().readBytes()
        assertThat(header[25].toInt()).isEqualTo(2)
        val decoded = BitmapFactory.decodeFile(files.first().path)
        assertThat(decoded.width).isEqualTo(40)
        assertThat(decoded.height).isEqualTo(60)
        // JPEG loses a few levels, so the red is near 200, not exact.
        val red = decoded[20, 30] shr 16 and 0xFF
        assertThat(red in 190..210).isTrue()
    }

    @Test
    fun a_document_with_no_pages_is_refused_by_name() = runTest {
        val refused = try {
            PngExporter(TestDispatchers(eager = true))
                .export(document, emptyList(), ExportSpec(ExportFormat.PNG), temp.root.resolve("none").path)
            null
        } catch (failure: ExportException) {
            failure.reasonKey
        }

        assertThat(refused).isEqualTo("export_no_pages")
    }
}
