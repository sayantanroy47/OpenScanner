// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

class SplitPlannerTest {
    private fun info(pages: Int, bookmarks: List<PdfBookmark> = emptyList()) = PdfInfo(
        pageCount = pages,
        pages = List(pages) { PdfPageInfo(612f, 792f, 0) },
        bookmarks = bookmarks,
        encrypted = false,
        permissions = PdfPermissions.ALL,
    )

    /** A page measured as [bytes] for every page. Modes that never measure pages must never call it. */
    private val never: suspend (Int) -> Long = { error("this mode must not measure pages") }

    @Test
    fun `ranges make one part per comma separated item`() = runTest {
        val plan = SplitPlanner.plan(SplitMode.Ranges("1-2, 4"), info(5), pageBytes = never)

        assertThat(plan).isEqualTo(SplitPlan.Parts(listOf(listOf(0, 1), listOf(3))))
    }

    @Test
    fun `an invalid range is refused with the range reason`() = runTest {
        val plan = SplitPlanner.plan(SplitMode.Ranges("9"), info(5), pageBytes = never)

        assertThat(plan).isEqualTo(SplitPlan.Invalid(PageRanges.REASON_OUTSIDE))
    }

    @Test
    fun `every N pages makes parts of N, with the last part holding what is left`() = runTest {
        val plan = SplitPlanner.plan(SplitMode.EveryPages(4), info(10), pageBytes = never)

        assertThat(plan).isEqualTo(
            SplitPlan.Parts(listOf(listOf(0, 1, 2, 3), listOf(4, 5, 6, 7), listOf(8, 9))),
        )
    }

    @Test
    fun `every N pages with N at least the page count is one part`() = runTest {
        val plan = SplitPlanner.plan(SplitMode.EveryPages(20), info(3), pageBytes = never)

        assertThat(plan).isEqualTo(SplitPlan.Parts(listOf(listOf(0, 1, 2))))
    }

    @Test
    fun `every zero pages is refused`() = runTest {
        val plan = SplitPlanner.plan(SplitMode.EveryPages(0), info(3), pageBytes = never)

        assertThat(plan).isEqualTo(SplitPlan.Invalid(SplitPlanner.REASON_COUNT))
    }

    @Test
    fun `by bookmarks each top-level bookmark starts a part that runs to the next`() = runTest {
        val bookmarks = listOf(PdfBookmark("One", 0, 0), PdfBookmark("Two", 3, 0), PdfBookmark("Two a", 4, 1))

        val plan = SplitPlanner.plan(SplitMode.ByBookmarks, info(6, bookmarks), pageBytes = never)

        assertThat(plan).isEqualTo(SplitPlan.Parts(listOf(listOf(0, 1, 2), listOf(3, 4, 5))))
    }

    @Test
    fun `by bookmarks, the pages before the first top-level bookmark form a part of their own`() = runTest {
        val bookmarks = listOf(PdfBookmark("Body", 2, 0))

        val plan = SplitPlanner.plan(SplitMode.ByBookmarks, info(4, bookmarks), pageBytes = never)

        assertThat(plan).isEqualTo(SplitPlan.Parts(listOf(listOf(0, 1), listOf(2, 3))))
    }

    @Test
    fun `by bookmarks ignores nested bookmarks and those that name no page`() = runTest {
        val bookmarks = listOf(PdfBookmark("Only", 0, 0), PdfBookmark("Nested", 1, 1), PdfBookmark("Broken", -1, 0))

        val plan = SplitPlanner.plan(SplitMode.ByBookmarks, info(2, bookmarks), pageBytes = never)

        assertThat(plan).isEqualTo(SplitPlan.Parts(listOf(listOf(0, 1))))
    }

    @Test
    fun `by bookmarks with none at the top level is refused`() = runTest {
        val plan = SplitPlanner.plan(SplitMode.ByBookmarks, info(3, listOf(PdfBookmark("Nested", 0, 1))), pageBytes = never)

        assertThat(plan).isEqualTo(SplitPlan.Invalid(SplitPlanner.REASON_NO_BOOKMARKS))
    }

    @Test
    fun `by target size fills each part with pages until the next would not fit under the margin`() = runTest {
        // Target 250 with the 0.96 margin is a budget of 240: two 100-byte pages fit, a third does not.
        val sizes = mapOf(0 to 100L, 1 to 100L, 2 to 100L, 3 to 100L)

        val plan = SplitPlanner.plan(SplitMode.ToTargetSize(250), info(4)) { sizes.getValue(it) }

        assertThat(plan).isEqualTo(SplitPlan.Parts(listOf(listOf(0, 1), listOf(2, 3)), oversizedPages = emptyList()))
    }

    @Test
    fun `a page larger than the target on its own is its own part and is reported as oversized`() = runTest {
        val sizes = mapOf(0 to 100L, 1 to 900L, 2 to 100L)

        val plan = SplitPlanner.plan(SplitMode.ToTargetSize(500), info(3)) { sizes.getValue(it) }

        assertThat(plan).isEqualTo(SplitPlan.Parts(listOf(listOf(0), listOf(1), listOf(2)), oversizedPages = listOf(1)))
    }

    @Test
    fun `a page that fills the budget exactly leaves the next page to a new part`() = runTest {
        val sizes = mapOf(0 to 240L, 1 to 1L)

        val plan = SplitPlanner.plan(SplitMode.ToTargetSize(250), info(2)) { sizes.getValue(it) }

        assertThat((plan as SplitPlan.Parts).parts).containsExactly(listOf(0), listOf(1)).inOrder()
    }

    @Test
    fun `without a pair measurement a part is the sum of its single-page sizes`() = runTest {
        // Text pages of 50 000 bytes against a budget of 288 000: five fit (250 000), a sixth would not (300 000).
        val plan = SplitPlanner.plan(SplitMode.ToTargetSize(300_000), info(6)) { 50_000L }

        assertThat((plan as SplitPlan.Parts).parts).containsExactly(listOf(0, 1, 2, 3, 4), listOf(5)).inOrder()
    }

    @Test
    fun `text pages fill a part by their own share once the fixed part of the file is counted once`() = runTest {
        // Each single page is 50 000 bytes: 30 000 fixed and 20 000 of its own. A pair is 70 000 (the fixed part once).
        // Twelve pages come to 30 000 + 12 * 20 000 = 270 000, under the 288 000 budget; thirteen would be 290 000.
        val plan = SplitPlanner.plan(
            SplitMode.ToTargetSize(300_000),
            info(24),
            pairBytes = { _, _ -> 70_000L },
            pageBytes = { 50_000L },
        )

        assertThat((plan as SplitPlan.Parts).parts).containsExactly((0..11).toList(), (12..23).toList()).inOrder()
    }

    @Test
    fun `image pages fill a part within the budget with the fixed part counted once`() = runTest {
        // Each single page is 200 000 bytes: 5 000 fixed and 195 000 of its own. Budget 960 000: four pages come to 785 000, five to 980 000.
        val plan = SplitPlanner.plan(
            SplitMode.ToTargetSize(1_000_000),
            info(8),
            pairBytes = { _, _ -> 395_000L },
            pageBytes = { 200_000L },
        )

        assertThat((plan as SplitPlan.Parts).parts).containsExactly((0..3).toList(), (4..7).toList()).inOrder()
        // Every part, counted as the planner counts it, is under the budget.
        for (part in plan.parts) assertThat(5_000L + part.size * 195_000L).isAtMost(960_000L)
    }

    @Test
    fun `a target of zero bytes or less is refused`() = runTest {
        assertThat(SplitPlanner.plan(SplitMode.ToTargetSize(0), info(2), pageBytes = never))
            .isEqualTo(SplitPlan.Invalid(SplitPlanner.REASON_TARGET))
        assertThat(SplitPlanner.plan(SplitMode.ToTargetSize(-5), info(2), pageBytes = never))
            .isEqualTo(SplitPlan.Invalid(SplitPlanner.REASON_TARGET))
    }
}
