// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.evidence

import app.openscanner.core.evidence.EvidenceManifest
import app.openscanner.core.evidence.EvidenceProblem
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The verify screen's three answers in every variant of the matrix: it holds, it does not, and there is nothing to check. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VerifyScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    @get:Rule
    val rule: TestRule get() = screenshot.rule

    private val manifest = EvidenceManifest(
        documentId = "doc-1",
        createdAt = "2026-10-09T09:41:07Z",
        app = EvidenceManifest.AppInfo("OpenScanner", "1.0.0", 10000),
        device = EvidenceManifest.DeviceInfo("Acme", "Phone-1", 36),
        location = EvidenceManifest.LocationInfo(51.5007, -0.1246, 12f, "2026-10-09T09:41:05Z"),
        stamp = true,
        pages = listOf(
            page(0, "ab", 2_400_000, "2026-10-09T09:41:07Z"),
            page(1, "ef", 2_300_000, "2026-10-09T09:41:30Z"),
        ),
    )

    private fun page(index: Int, hash: String, bytes: Long, at: String) = EvidenceManifest.PageEntry(
        index,
        "pages/page-00${index + 1}.jpg",
        hash.repeat(32),
        bytes,
        "cd".repeat(32),
        at,
    )

    private fun show(state: VerifyUiState, name: String) {
        screenshot.setContent {
            VerifyContent(
                state = state,
                onBack = {},
                onShare = {},
                onCheckExport = {},
                onRecheck = {},
            )
        }
        screenshot.capture(name)
    }

    @Test
    fun holds() = show(
        VerifyUiState(checking = false, valid = true, manifest = manifest, signedByThisPhone = true),
        "verify_holds",
    )

    @Test
    fun doesNotHold() = show(
        VerifyUiState(
            checking = false,
            valid = false,
            manifest = manifest,
            signedByThisPhone = true,
            problems = listOf(
                EvidenceProblem.PageChanged("pages/page-002.jpg"),
                EvidenceProblem.PageExtra("pages/page-003.jpg"),
            ),
        ),
        "verify_fails",
    )

    @Test
    fun noRecord() = show(VerifyUiState(checking = false, hasRecord = false), "verify_no_record")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}
