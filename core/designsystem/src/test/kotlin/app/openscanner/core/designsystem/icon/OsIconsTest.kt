// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.icon

import androidx.compose.ui.graphics.vector.ImageVector
import org.junit.Test
import java.lang.reflect.Modifier
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The gallery and the icon check read `OsIcons.all`. An icon declared on the object but left out of that list is one the
 * gallery never shows, so every icon the object exposes must be listed, once.
 */
class OsIconsTest {
    /**
     * The public getters of the object. Each `by lazy` icon also compiles to a private static lambda that returns an
     * ImageVector; those are the object's own plumbing, not icons the object exposes, so they are skipped.
     */
    private fun declaredIcons(): List<ImageVector> = OsIcons::class.java.declaredMethods
        .filter { Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) }
        .filter { it.returnType == ImageVector::class.java && it.parameterCount == 0 }
        .map { it.invoke(OsIcons) as ImageVector }

    @Test
    fun every_declared_icon_is_in_the_gallery_list() {
        val declared = declaredIcons()
        assertTrue(declared.size > 40, "the reflection found the icons (found ${declared.size})")
        val listed = OsIcons.all
        for (icon in declared) {
            assertTrue(icon in listed, "${icon.name} is declared but not listed in OsIcons.all")
        }
    }

    @Test
    fun the_gallery_list_has_no_icon_twice() {
        val listed = OsIcons.all
        assertEquals(listed.size, listed.distinct().size)
    }
}
