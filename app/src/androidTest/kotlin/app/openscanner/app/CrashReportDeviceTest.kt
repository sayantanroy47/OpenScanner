// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.CrashConsent
import app.openscanner.core.common.CrashReporter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Crash reports on a device (M1 1.25-03, FR-SEC-012, NFR-PRIV-003): the app installs the handler, nothing is kept without the
 * person's consent, and with it a report is a scrubbed file in the app's own storage.
 */
@RunWith(AndroidJUnit4::class)
class CrashReportDeviceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val folder = File(context.cacheDir, "crash-test")
    private var before = false

    @Before
    fun remember() {
        before = CrashConsent.isOn(context)
        folder.deleteRecursively()
    }

    @After
    fun restore() {
        CrashConsent.set(context, before)
        folder.deleteRecursively()
    }

    private fun reporter() = CrashReporter(
        directory = folder,
        consent = { CrashConsent.isOn(context) },
        describe = { listOf("Phone: test") },
    )

    @Test
    fun theAppHasInstalledTheHandlerAndReportsAreOffUntilTheyAreTurnedOn() {
        assertTrue(Thread.getDefaultUncaughtExceptionHandler() is CrashReporter)
        context.getSharedPreferences("crash_reports", Context.MODE_PRIVATE).edit { clear() }
        assertFalse("reports must start switched off", CrashConsent.isOn(context))
    }

    @Test
    fun withoutConsentACrashLeavesNothingAndWithConsentItLeavesAScrubbedFile() {
        val reporter = reporter()
        val failure = IllegalStateException("could not rename Mortgage statement in /data/user/0/app/files/docs/d1")

        CrashConsent.set(context, false)
        reporter.uncaughtException(Thread.currentThread(), failure)
        assertEquals("a report was kept without consent", 0, reporter.reports().size)

        CrashConsent.set(context, true)
        reporter.uncaughtException(Thread.currentThread(), failure)
        val kept = reporter.reports().single().readText()
        assertTrue(kept, kept.contains("java.lang.IllegalStateException"))
        assertFalse(kept, kept.contains("Mortgage"))
        assertFalse(kept, kept.contains("/data/user"))
        assertTrue(kept, kept.contains("Phone: test"))
    }
}
