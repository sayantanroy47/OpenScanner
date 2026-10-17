// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.viewer.PdfRect
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AnnotateReviewToolsTest {
    @Test
    fun the_cloud_tool_draws_a_cloudy_box_by_dragging() {
        assertThat(AnnotateTool.CLOUD.kind).isEqualTo(AnnotationKind.RECTANGLE)
        assertThat(AnnotateTool.CLOUD.cloudy).isTrue()
        assertThat(AnnotateTool.CLOUD.gesture).isEqualTo(AnnotateGesture.DRAG_SHAPE)
        assertThat(AnnotateTool.CLOUD.isClosedShape).isTrue()
    }

    @Test
    fun the_plain_box_is_not_a_cloud() {
        assertThat(AnnotateTool.RECTANGLE.cloudy).isFalse()
        assertThat(AnnotateTool.ELLIPSE.cloudy).isFalse()
    }

    @Test
    fun the_callout_tool_writes_a_text_box_with_a_leader() {
        assertThat(AnnotateTool.CALLOUT.kind).isEqualTo(AnnotationKind.FREE_TEXT)
        assertThat(AnnotateTool.CALLOUT.callout).isTrue()
        assertThat(AnnotateTool.CALLOUT.gesture).isEqualTo(AnnotateGesture.DRAG_OR_TAP)
        assertThat(AnnotateTool.TEXT.callout).isFalse()
    }

    @Test
    fun a_callout_leader_runs_from_the_box_corner_down_and_left_to_the_pointer() {
        val leader = AnnotateGeometry.defaultCallout(PdfRect(100f, 200f, 300f, 240f))
        assertThat(leader).containsExactly(PdfPoint(100f, 240f), PdfPoint(100f - 36f, 240f + 36f)).inOrder()
    }

    @Test
    fun a_callout_pointer_at_the_left_edge_of_the_page_stays_on_the_page() {
        val leader = AnnotateGeometry.defaultCallout(PdfRect(10f, 200f, 110f, 240f))
        assertThat(leader[1].x).isEqualTo(0f)
        assertThat(leader[1].y).isEqualTo(240f + AnnotateGeometry.CALLOUT_REACH)
    }

    @Test
    fun the_callout_reach_is_a_positive_distance() {
        assertThat(AnnotateGeometry.CALLOUT_REACH).isGreaterThan(0f)
    }
}
