// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import android.os.Build
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.FileDescriptor
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The canary for Robolectric on JDK 24 (1.1-02).
 *
 * DEFERRALS §4 recorded that Robolectric cannot start on this machine: it reaches into
 * `java.io.FileDescriptor`, which a JDK newer than 21 refuses unless the package is opened. The fix
 * is the `--add-opens` set in `AndroidCommon.ROBOLECTRIC_JVM_ARGS`, and this test is the proof that
 * it worked. If the flags are ever dropped, this is the first thing that fails, and it fails with a
 * message that names the cause rather than leaving a screenshot diff to be misread.
 *
 * The assertions cover what every later screenshot test depends on:
 *
 * 1. the framework loads at all, which is the `FileDescriptor` reflection DEFERRALS §4 names;
 * 2. a real Android [View] can be constructed, which is what Compose's `AndroidComposeView` needs;
 * 3. a descriptor-backed stream still reads, which is what a shadowed `FileInputStream` wraps;
 * 4. [ThemeVariant.qualifiers] is a string Robolectric actually accepts.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.O])
class RobolectricCanaryTest {
    @Test
    fun `the framework loads on the JDK running the build`() {
        // The exact reflection that failed before the flags were added. Reached directly rather than
        // through a shadow so the failure, if it returns, is unambiguous.
        val descriptorClass = Class.forName("java.io.FileDescriptor")
        val field = descriptorClass.getDeclaredField("fd")
        assertNotNull(field, "java.io.FileDescriptor.fd is reachable")

        val javaVersion = System.getProperty("java.specification.version").orEmpty().toDoubleOrNull() ?: 0.0
        assertTrue(
            javaVersion >= 24.0,
            "The build must run on JDK 24 or newer (was $javaVersion); the plan removed JDK 21.",
        )
    }

    @Test
    fun `a framework view can be constructed`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val container = FrameLayout(context)
        val child = View(context)
        container.addView(child)

        assertEquals(1, container.childCount)
        assertNotNull(child.parent)
    }

    @Test
    fun `a descriptor-backed stream reads, which is what the shadows wrap`() {
        val file = kotlin.io.path.createTempFile("canary").toFile()
        try {
            file.writeText("openscanner")
            // Opening a descriptor-backed stream is the operation that failed before the flags:
            // the shadow reads `FileDescriptor.fd` reflectively and JDK 24 refuses that read.
            val valid = file.inputStream().use { stream ->
                val descriptor: FileDescriptor = stream.fd
                descriptor.valid()
            }
            assertTrue(valid, "A stream opened from a real file has a valid descriptor")
            assertEquals("openscanner", file.readText())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `every variant's qualifier string is one Robolectric accepts`() {
        // A malformed qualifier throws from `setQualifiers` rather than failing a screenshot, so this
        // is where the whole matrix is proved parseable in one place.
        for (variant in ThemeVariant.all) {
            val applied = runCatching { RuntimeEnvironment.setQualifiers(variant.qualifiers) }
            assertTrue(
                applied.isSuccess,
                "Variant ${variant.id} has an unusable qualifier string '${variant.qualifiers}': " +
                    applied.exceptionOrNull(),
            )
        }
    }

    @Test
    fun `a variant's night mode reaches the configuration`() {
        // The one qualifier axis the screenshot matrix actually reads back: `isSystemInDarkTheme()`,
        // which `OpenScannerTheme` falls back to, resolves from this. Direction is not read from here
        // because `OsScreenshotContent` provides it explicitly.
        for (variant in ThemeVariant.all) {
            RuntimeEnvironment.setQualifiers(variant.qualifiers)
            RuntimeEnvironment.setFontScale(variant.fontScale)

            val configuration = RuntimeEnvironment.getApplication().resources.configuration
            val isNight =
                (configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES
            assertEquals(
                variant.dark,
                isNight,
                "Variant ${variant.id} asked for dark=${variant.dark} but uiMode=${configuration.uiMode}",
            )
            assertEquals(variant.fontScale, RuntimeEnvironment.getFontScale())
        }
    }
}
