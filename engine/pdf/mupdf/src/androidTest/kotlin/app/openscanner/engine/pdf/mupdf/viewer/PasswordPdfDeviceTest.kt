// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.pdf.mupdf.MuPdfEngine
import app.openscanner.engine.pdf.mupdf.NativePdfReader
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSource
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A password-protected PDF, made at run time, opened through the engine the way the viewer opens one (M3 3.2, FR-VWR-007).
 *
 * No protected file is kept in the repository. The test copies a plain PDF from its assets and writes an AES-256 copy with an owner
 * and a user password, through the reader's own writer. Then it checks the three attempts the viewer makes: none, a wrong one, and
 * the right one; the owner password opens it too; and a descriptor opens it the same way as a path.
 *
 * Written, not run in this build: it needs a device or emulator, so the orchestrator's device lane runs it.
 */
@RunWith(AndroidJUnit4::class)
class PasswordPdfDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = MuPdfEngine(DefaultAppDispatchers())

    /** Writes the protected copy into the app's cache and returns it. Fails the test when the writer refuses the plain source. */
    private fun protectedCopy(): File {
        val cache = instrumentation.targetContext.cacheDir
        val plain = File(cache, "plain-two-pages.pdf")
        instrumentation.context.assets.open("import/two-pages.pdf").use { input -> plain.outputStream().use { input.copyTo(it) } }
        val locked = File(cache, "protected-two-pages.pdf")
        locked.delete()

        val handle = NativePdfReader.open(plain.absolutePath)
        try {
            assertThat(NativePdfReader.isOpen(handle)).isTrue()
            assertThat(NativePdfReader.saveEncrypted(handle, locked.absolutePath, OWNER, USER)).isTrue()
        } finally {
            NativePdfReader.close(handle)
        }
        // The encryption dictionary is written in the clear, so a file that is really protected names it.
        assertThat(String(locked.readBytes(), Charsets.ISO_8859_1)).contains("/Encrypt")
        return locked
    }

    /** The reason an open was refused, or null when it opened (the document is then closed). */
    private suspend fun refusalOf(source: PdfSource, password: String?): PdfOpenFailure? = try {
        val document = engine.open(source, password)
        document.close()
        null
    } catch (refused: PdfOpenException) {
        refused.reason
    }

    @Test
    fun a_protected_pdf_needs_a_password_when_none_is_given() = runBlocking {
        assertThat(refusalOf(PdfSource.FilePath(protectedCopy()), password = null)).isEqualTo(PdfOpenFailure.PASSWORD_REQUIRED)
    }

    @Test
    fun a_protected_pdf_refuses_a_wrong_password() = runBlocking {
        assertThat(refusalOf(PdfSource.FilePath(protectedCopy()), password = "not-the-password"))
            .isEqualTo(PdfOpenFailure.WRONG_PASSWORD)
    }

    @Test
    fun a_protected_pdf_opens_with_its_user_password_and_reads_its_pages() = runBlocking {
        val document = engine.open(PdfSource.FilePath(protectedCopy()), password = USER)

        assertThat(document.pageCount).isEqualTo(2)
        assertThat(document.pageSize(0).width).isGreaterThan(0f)
        document.close()
    }

    @Test
    fun the_owner_password_opens_a_protected_pdf_too() = runBlocking {
        assertThat(refusalOf(PdfSource.FilePath(protectedCopy()), password = OWNER)).isNull()
    }

    @Test
    fun a_protected_pdf_read_through_a_descriptor_needs_the_same_password() = runBlocking {
        val file = protectedCopy()
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            assertThat(refusalOf(PdfSource.Descriptor(descriptor.fd), password = null)).isEqualTo(PdfOpenFailure.PASSWORD_REQUIRED)
        }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            val document = engine.open(PdfSource.Descriptor(descriptor.fd), password = USER)
            assertThat(document.pageCount).isEqualTo(2)
            document.close()
        }
    }

    private companion object {
        const val OWNER = "owner-passphrase"
        const val USER = "user-passphrase"
    }
}
