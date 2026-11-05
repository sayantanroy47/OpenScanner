// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.common.OsDates
import app.openscanner.core.domain.convert.ImageSource
import app.openscanner.core.domain.convert.ImagesToPdfOptions

/**
 * What the Images to PDF screen is building: the pictures in page order, and the options the PDF is made with.
 *
 * Pure data with no Android types, so the list rules (order, removal, the title) are tested without a device. The
 * ViewModel holds one of these and changes it through these functions only.
 */
data class ImagesToPdfPlan(
    val images: List<ImageSource> = emptyList(),
    val options: ImagesToPdfOptions = ImagesToPdfOptions(),
) {
    /** A PDF needs at least one picture. */
    val canCreate: Boolean get() = images.isNotEmpty()

    /** The plan with [more] pictures added at the end, in the order given. */
    fun added(more: List<ImageSource>): ImagesToPdfPlan = copy(images = images + more)

    /** The plan with [image] put back at [index], where [removed] took it from (A5b-022's undo). */
    fun restored(index: Int, image: ImageSource): ImagesToPdfPlan =
        copy(images = images.toMutableList().apply { add(index.coerceIn(0, size), image) })

    /**
     * The picture at [index] moved one place: [step] is -1 to move it up (earlier) and 1 to move it down. A move that would
     * leave the list, or a bad index, changes nothing.
     */
    fun moved(index: Int, step: Int): ImagesToPdfPlan {
        val target = index + step
        if (index !in images.indices || target !in images.indices) return this
        val reordered = images.toMutableList()
        reordered[index] = images[target]
        reordered[target] = images[index]
        return copy(images = reordered)
    }

    /** The plan without the picture at [index]. A bad index changes nothing. */
    fun removed(index: Int): ImagesToPdfPlan {
        if (index !in images.indices) return this
        return copy(images = images.filterIndexed { position, _ -> position != index })
    }

    /**
     * The name of the document the PDF becomes in the library.
     *
     * One picture is named after its file, as a single PDF is. Several are "Imported" and the time, which is how an import of
     * pictures is named too, because no one file names them all.
     */
    fun titleAt(nowMillis: Long): String {
        val single = images.singleOrNull() ?: return importedTitle(nowMillis)
        return single.name.substringBeforeLast('.').ifBlank { single.name }
    }

    companion object {
        /**
         * "Imported" and the day and clock time in the app's own words, written exactly as the import names a batch of pictures
         * ("Imported 26 Oct, 16:57", A13-024), so a PDF made here and one imported look like one family in the library.
         */
        fun importedTitle(nowMillis: Long): String = "Imported " + OsDates.dayMonthClock(OsDates.at(nowMillis))
    }
}
