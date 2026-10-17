// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.pdf.mupdf.MuPdfEngine
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Reads a PDF the way the viewer reads a file another app granted (M3 3.2, FR-VWR-008): through a descriptor, in place.
 *
 * Written, not run in this build: it needs a device or emulator, so the orchestrator's device lane runs it.
 */
@RunWith(AndroidJUnit4::class)
class DescriptorOpenDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Copies an asset into the app's cache, as a sender's file would be if the app were given a read grant to it. */
    private fun granted(asset: String): File {
        val target = File(instrumentation.targetContext.cacheDir, "granted-${asset.substringAfterLast('/')}")
        instrumentation.context.assets.open(asset).use { input -> target.outputStream().use { input.copyTo(it) } }
        return target
    }

    @Test
    fun a_pdf_is_read_through_its_descriptor_and_the_caller_may_close_its_own_copy_at_once() = runBlocking {
        val file = granted("import/two-pages.pdf")
        val engine = MuPdfEngine(DefaultAppDispatchers())

        val document = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            engine.open(PdfSource.Descriptor(descriptor.fd))
        }

        // The descriptor is closed; the document still reads, because the engine holds its own duplicate.
        assertThat(document.pageCount).isEqualTo(2)
        assertThat(document.pageSize(0).width).isGreaterThan(0f)
        document.close()
    }

    @Test
    fun two_descriptors_on_one_file_open_two_documents() = runBlocking {
        val file = granted("import/two-pages.pdf")
        val engine = MuPdfEngine(DefaultAppDispatchers())

        val first = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { engine.open(PdfSource.Descriptor(it.fd)) }
        val second = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { engine.open(PdfSource.Descriptor(it.fd)) }

        assertThat(first.pageCount).isEqualTo(second.pageCount)
        first.close()
        second.close()
    }

    @Test
    fun a_descriptor_to_something_that_is_not_a_pdf_is_refused_as_unreadable() = runBlocking {
        val file = granted("import/broken.pdf")
        val engine = MuPdfEngine(DefaultAppDispatchers())

        val failure = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { engine.open(PdfSource.Descriptor(it.fd)) }
        }.exceptionOrNull()

        assertThat(failure).isInstanceOf(PdfOpenException::class.java)
        assertThat((failure as PdfOpenException).reason).isEqualTo(PdfOpenFailure.UNREADABLE)
    }
}
