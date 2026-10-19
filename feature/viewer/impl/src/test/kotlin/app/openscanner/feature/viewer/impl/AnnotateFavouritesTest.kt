// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.datastore.annotation.AnnotationStyleSettings
import app.openscanner.core.datastore.annotation.PenPresetSettings
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfColor
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Favourite pens and presets, the colour and picture helpers, and the new tools (FR-ANN-003, 004, 005). */
class AnnotateFavouritesTest {
    private val red = PdfColor(1f, 0f, 0f)
    private val blue = PdfColor(0f, 0f, 1f)

    private fun preset(tool: AnnotateTool = AnnotateTool.INK, width: Float = 3f) =
        PenPreset(tool, red, width, 1f, null)

    @Test
    fun a_new_favourite_goes_to_the_front_and_an_existing_one_moves_instead_of_repeating() {
        val styles = RecentStyles()
            .withFavourite(preset(AnnotateTool.INK))
            .withFavourite(preset(AnnotateTool.LINE))
            .withFavourite(preset(AnnotateTool.INK))
        assertThat(styles.favourites.map { it.tool }).containsExactly(AnnotateTool.INK, AnnotateTool.LINE).inOrder()
    }

    @Test
    fun only_the_most_recent_eight_favourites_are_kept() {
        var styles = RecentStyles()
        repeat(RecentStyles.MAX_FAVOURITES + 3) { index -> styles = styles.withFavourite(preset(width = index + 1f)) }
        assertThat(styles.favourites).hasSize(RecentStyles.MAX_FAVOURITES)
        assertThat(styles.favourites.first().width).isEqualTo(RecentStyles.MAX_FAVOURITES + 3f)
    }

    @Test
    fun a_favourite_is_removed_by_its_position_and_an_absent_position_changes_nothing() {
        // The newest favourite is at the front, so position 0 is the line; removing it leaves the ink pen.
        val styles = RecentStyles().withFavourite(preset(AnnotateTool.INK)).withFavourite(preset(AnnotateTool.LINE))
        val removed = styles.withoutFavourite(0)
        assertThat(removed.favourites.map { it.tool }).containsExactly(AnnotateTool.INK)
        assertThat(styles.withoutFavourite(5)).isEqualTo(styles)
        assertThat(styles.withoutFavourite(-1)).isEqualTo(styles)
    }

    @Test
    fun a_preset_with_the_same_content_is_the_same_favourite() {
        assertThat(preset()).isEqualTo(preset())
        assertThat(preset(width = 4f)).isNotEqualTo(preset())
    }

    @Test
    fun a_saved_preset_reads_back_as_the_preset_it_was() {
        val saved = PenPreset(AnnotateTool.RECTANGLE, blue, 6f, 0.5f, red)
        val settings = RecentStyles(favourites = listOf(saved)).toSettings()
        assertThat(settings.favourites.single().tool).isEqualTo("RECTANGLE")
        assertThat(settings.toRecentStyles().favourites).containsExactly(saved)
    }

    @Test
    fun a_preset_with_a_tool_the_viewer_does_not_know_is_dropped_and_the_rest_kept() {
        val settings = AnnotationStyleSettings(
            favourites = listOf(
                PenPresetSettings(tool = "FUTURE_TOOL", color = "FF0000", width = 2f),
                PenPresetSettings(tool = "INK", color = "0000FF", width = 2f),
            ),
        )
        val favourites = settings.toRecentStyles().favourites
        assertThat(favourites.map { it.tool }).containsExactly(AnnotateTool.INK)
    }

    @Test
    fun a_preset_with_a_bad_colour_width_opacity_or_fill_is_dropped() {
        val good = PenPresetSettings(tool = "INK", color = "FF0000", width = 2f, opacity = 0.5f, fill = null)
        assertThat(presetFromSettings(good)).isNotNull()
        assertThat(presetFromSettings(good.copy(color = "XYZ"))).isNull()
        assertThat(presetFromSettings(good.copy(width = 0f))).isNull()
        assertThat(presetFromSettings(good.copy(width = Float.NaN))).isNull()
        assertThat(presetFromSettings(good.copy(opacity = 2f))).isNull()
        assertThat(presetFromSettings(good.copy(fill = "nope"))).isNull()
    }

    @Test
    fun a_fill_that_is_not_set_stays_not_set() {
        val settings = PenPresetSettings(tool = "RECTANGLE", color = "FF0000", width = 2f)
        assertThat(presetFromSettings(settings)?.fill).isNull()
    }

    @Test
    fun a_colour_packs_to_an_argb_value_with_its_opacity_as_the_alpha() {
        assertThat(argbOf(red, 1f)).isEqualTo(0xFFFF0000.toInt())
        assertThat(argbOf(red, 0.5f)).isEqualTo(0x80FF0000.toInt())
        assertThat(argbOf(blue, 0f)).isEqualTo(0x000000FF)
    }

    @Test
    fun a_picture_is_sampled_down_until_its_longest_edge_fits() {
        assertThat(sampleSizeFor(1000)).isEqualTo(1)
        assertThat(sampleSizeFor(MAX_EDGE)).isEqualTo(1)
        assertThat(sampleSizeFor(MAX_EDGE + 1)).isEqualTo(2)
        assertThat(sampleSizeFor(8192)).isEqualTo(4)
        assertThat(8192 / sampleSizeFor(8192)).isAtMost(MAX_EDGE)
    }

    @Test
    fun the_polygon_and_the_polyline_are_tools_of_the_poly_gesture() {
        assertThat(AnnotateTool.POLYLINE.gesture).isEqualTo(AnnotateGesture.POLY)
        assertThat(AnnotateTool.POLYLINE.kind).isEqualTo(AnnotationKind.POLYLINE)
        assertThat(AnnotateTool.POLYGON.kind).isEqualTo(AnnotationKind.POLYGON)
        assertThat(AnnotateTool.POLYGON.isClosedShape).isTrue()
        assertThat(AnnotateTool.POLYLINE.isClosedShape).isFalse()
    }

    @Test
    fun the_picture_tool_places_a_stamp_by_tap() {
        assertThat(AnnotateTool.IMAGE.gesture).isEqualTo(AnnotateGesture.PLACE_IMAGE)
        assertThat(AnnotateTool.IMAGE.kind).isEqualTo(AnnotationKind.STAMP)
        assertThat(AnnotateTool.IMAGE.isTextMarkup).isFalse()
    }

    @Test
    fun the_closed_shapes_are_the_ones_that_can_take_a_fill() {
        // A cloud is a rectangle drawn with a cloudy edge, so it is a closed shape too and can take a fill.
        val closed = AnnotateTool.entries.filter { it.isClosedShape }
        assertThat(closed).containsExactly(AnnotateTool.RECTANGLE, AnnotateTool.CLOUD, AnnotateTool.ELLIPSE, AnnotateTool.POLYGON)
    }

    @Test
    fun a_removed_favourite_list_is_empty_and_its_settings_are_empty_too() {
        val settings = RecentStyles().toSettings()
        assertThat(settings.favourites).isEmpty()
        assertThat(settings.toRecentStyles().favourites).isEmpty()
    }
}
