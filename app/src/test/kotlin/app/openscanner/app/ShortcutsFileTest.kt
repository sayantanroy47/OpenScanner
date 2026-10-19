// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * A shortcut's intent must name the package the build installs as, and the debug build installs as `app.openscanner.debug`, so
 * the debug build has its own copy of `shortcuts.xml` (M1 1.13-01). This keeps the two saying the same thing: any difference
 * between them that is not the package is a mistake.
 */
class ShortcutsFileTest {
    /** The file without its comments, which are allowed to differ. */
    private fun shortcuts(path: String): String =
        File(path).readText().replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "").trim()

    @Test
    fun the_debug_copy_differs_from_the_release_one_only_in_the_package() {
        val release = shortcuts("src/main/res/xml/shortcuts.xml")
        val debug = shortcuts("src/debug/res/xml/shortcuts.xml")

        assertThat(release).contains("android:targetPackage=\"app.openscanner\"")
        assertThat(debug).doesNotContain("android:targetPackage=\"app.openscanner\"")
        val releasePackage = "android:targetPackage=\"app.openscanner\""
        assertThat(debug).isEqualTo(release.replace(releasePackage, "android:targetPackage=\"app.openscanner.debug\""))
    }

    @Test
    fun every_capture_mode_has_a_shortcut() {
        val text = File("src/main/res/xml/shortcuts.xml").readText()

        listOf("document", "idcard", "book", "whiteboard", "receipt", "barcode").forEach { mode ->
            assertThat(text).contains("android:value=\"$mode\"")
        }
    }
}
