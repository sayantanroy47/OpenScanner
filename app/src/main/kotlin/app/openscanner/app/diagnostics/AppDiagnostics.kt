// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.diagnostics

import android.content.Context
import android.os.Build
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import app.openscanner.app.AppContainer
import app.openscanner.app.BuildConfig
import app.openscanner.core.common.DeviceTierDetector
import app.openscanner.core.common.RingLog
import app.openscanner.core.common.TierOverride
import app.openscanner.core.domain.diagnostics.DiagnosticsProvider
import app.openscanner.core.domain.diagnostics.DiagnosticsReport
import app.openscanner.core.domain.work.WorkTags
import app.openscanner.engine.imaging.ml.MlOrientationClassifier
import app.openscanner.engine.imaging.ml.PageCornerModel
import app.openscanner.engine.ml.onnx.ModelSpec
import app.openscanner.engine.ocr.paddle.PaddleRecognizer
import app.openscanner.engine.pdf.PdfTextLayer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * What the app can say about itself (M1 1.25-02, FR-SEC-012): where it is running, which engines and models it has, the packs, the
 * background queue, how much the library holds, and the log.
 *
 * Everything here is a number, a version or a name the app made up; none of it is a document, a title, a path or a word read
 * from a page. [DiagnosticsReport] is plain text so that a person can read what they are about to share.
 */
class AppDiagnostics(
    private val container: AppContainer,
    private val context: Context,
) : DiagnosticsProvider {
    override suspend fun report(): DiagnosticsReport = withContext(container.dispatchers.io) {
        DiagnosticsReport(
            listOf(
                device(),
                engines(),
                packs(),
                work(),
                library(),
                log(),
            ),
        )
    }

    private fun log() = DiagnosticsReport.Section(
        DiagnosticsReport.LOG,
        RingLog.snapshot().ifEmpty { listOf("(nothing yet)") },
    )

    private fun device(): DiagnosticsReport.Section {
        val automatic = DeviceTierDetector.automatic(context)
        val chosen = TierOverride.read(context)
        return DiagnosticsReport.Section(
            "Device",
            listOf(
                "App: OpenScanner ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), ${BuildConfig.BUILD_TYPE}",
                "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                "Phone: ${Build.MANUFACTURER} ${Build.MODEL}",
                "ABIs: ${Build.SUPPORTED_ABIS.joinToString()}",
                "Memory: ${DeviceTierDetector.totalRamMb(context)} MB of RAM",
                "Tier: ${container.deviceTier} in use; $automatic automatic; ${chosen.id} chosen",
            ),
        )
    }

    private fun engines(): DiagnosticsReport.Section {
        val onnx = BuildConfig.ONNX_RUNTIME_VERSION
        fun model(name: String, spec: ModelSpec) = "$name: ${spec.id} ${spec.sha256.take(SHA_SHOWN)}"
        return DiagnosticsReport.Section(
            "Engines and models",
            listOf(
                "Text reading: ${PaddleRecognizer.ENGINE} ${PaddleRecognizer.ENGINE_VERSION}",
                model("Text detector", PaddleRecognizer.DETECTOR_SPEC),
                model("Text recogniser", PaddleRecognizer.RECOGNISER_SPEC),
                model("Page detector", PageCornerModel.SPEC),
                model("Orientation", MlOrientationClassifier.SPEC),
                "Imaging: ${container.imageOps.engineVersion}",
                "PDF writer: ${container.pdfExporter.engineVersion}",
                "ONNX Runtime: $onnx",
            ),
        )
    }

    private fun packs(): DiagnosticsReport.Section {
        val statuses = container.languagePacks.registry.value.statuses()
        return DiagnosticsReport.Section(
            "Language packs",
            statuses.map { status ->
                val bundled = if (status.pack.bundled) ", bundled" else ""
                "${status.pack.id}: ${status.state} (version ${status.pack.version}$bundled)"
            }.ifEmpty { listOf("none") },
        )
    }

    private fun work(): DiagnosticsReport.Section {
        val lines = runCatching {
            val everything = WorkQuery.Builder.fromStates(WorkInfo.State.entries).build()
            val infos = WorkManager.getInstance(context).getWorkInfos(everything).get()
            workLines(infos.map { QueuedJob(it.state, it.tags) })
        }.getOrElse { listOf("the queue could not be read") }
        return DiagnosticsReport.Section("Background work", lines)
    }

    private suspend fun library(): DiagnosticsReport.Section {
        val repository = container.documentRepository
        val counts = repository.libraryCounts()
        val needing = runCatching { container.ocrBackfill.pending() }.getOrNull()
        // How many words of the pages read lately could not be put in the PDF's text layer (the page's text, not a document).
        val recent = repository.observeRecent(RECENT_DOCUMENTS).first()
        var checked = 0
        var unusable = 0
        for (document in recent) {
            for (page in repository.pages(document.id)) {
                if (checked >= MAX_PAGES_CHECKED) break
                val result = container.ocrJob.readRecorded(page) ?: continue
                checked++
                unusable += PdfTextLayer.unusableWords(result)
            }
        }
        return DiagnosticsReport.Section(
            "Library",
            listOfNotNull(
                "Documents: ${counts.documents}, unfinished: ${counts.drafts}, in the trash: ${counts.trashed}",
                "Pages: ${counts.pages}, with text in the search index: ${counts.pagesIndexed}",
                needing?.let { "Pages waiting to be read: $it" },
                "Words that could not go in a PDF's text layer: $unusable (in the $checked pages read most lately)",
            ),
        )
    }

    private companion object {
        const val SHA_SHOWN = 12
        const val RECENT_DOCUMENTS = 20
        const val MAX_PAGES_CHECKED = 300
    }
}

/** One queued job as the work summary reads it: its state and its tags. */
internal data class QueuedJob(val state: WorkInfo.State, val tags: Set<String>)

/**
 * One line per kind of job, counted by state. A job is named by its kind tag (`os.work.<kind>`, see [WorkTags]). The old grouping looked
 * for an `app.openscanner` prefix that no job carries, so every job landed under "other" and the kinds were lost (A13c-001).
 */
internal fun workLines(jobs: List<QueuedJob>): List<String> =
    jobs.groupBy { WorkTags.kindOf(it.tags)?.key ?: "other" }.toSortedMap().map { (name, group) ->
        fun count(vararg states: WorkInfo.State) = group.count { it.state in states }
        "$name: ${count(WorkInfo.State.RUNNING)} running, " +
            "${count(WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED)} waiting, " +
            "${count(WorkInfo.State.SUCCEEDED)} done, ${count(WorkInfo.State.FAILED)} failed, " +
            "${count(WorkInfo.State.CANCELLED)} cancelled"
    }.ifEmpty { listOf("nothing queued") }
