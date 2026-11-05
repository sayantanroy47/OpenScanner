// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.openscanner.core.data.document.ImportedFile
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.StagedBatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The share target (M1 1.12-05, FR-LIB-001): "Share to OpenScanner" from the gallery, the Files app or any other app.
 *
 * It has no screen of its own. A shared file is a grant to *this* activity for as long as it lives, so the first thing it does
 * is copy what it was sent into the app; then it queues the import, opens the app on the progress of that import, and
 * finishes. When some of what it was sent is already in the library, it queues nothing: it keeps the copies and opens the import
 * screen on the question of what to do with the repeats (X7-012). The translucent theme is what keeps the sender's screen visible behind it for the moment that takes.
 *
 * Only what the manifest promises is handled: `SEND` and `SEND_MULTIPLE` of pictures and PDFs. `VIEW` of a PDF waits for the
 * viewer (Phase 3.1).
 */
class ImportActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as OpenScannerApplication).container
        val shared = sharedUris(intent)
        if (shared.isEmpty()) {
            finish()
            return
        }
        val sourceApp = sourceAppLabel()
        lifecycleScope.launch {
            // The files that could not be copied are named to the import even when none could be copied: it reports them with the
            // rest, so a share that was entirely unreadable is not dropped without a word.
            val batch = container.importStager.stageAll(shared)
            // A file already in the library is asked about first, as an import chosen in the app is (X7-012, A9-D01): the batch is
            // kept, and the import screen opens on the question rather than on a second copy.
            val held = if (hasRepeats(container, batch)) container.importStager.hold(batch, sourceApp) else null
            if (held != null) {
                startActivity(
                    Intent(this@ImportActivity, MainActivity::class.java)
                        .setAction(LaunchRoutes.ACTION_IMPORT_HELD)
                        .putExtra(LaunchRoutes.EXTRA_HELD_BATCH, held)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                )
                finish()
                return@launch
            }
            val workId = container.importScheduler.enqueue(
                ImportRequest(
                    batch.files,
                    sourceApp = sourceApp,
                    unreadable = batch.unreadable,
                    noSpace = batch.noSpace,
                ),
            )
            startActivity(
                Intent(this@ImportActivity, MainActivity::class.java)
                    .setAction(LaunchRoutes.ACTION_IMPORT_PROGRESS)
                    .putExtra(LaunchRoutes.EXTRA_WORK_ID, workId?.toString())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
            finish()
        }
    }

    /**
     * True when a file of [batch] is already in the library, by the hash staging took. A check that fails says no: the import then
     * goes ahead, because a failed check must never lose what was shared.
     */
    private suspend fun hasRepeats(container: AppContainer, batch: StagedBatch): Boolean {
        val hashed = batch.files.mapNotNull { staged -> staged.sha256?.let { ImportedFile(it, staged.file) } }
        if (hashed.isEmpty()) return false
        return try {
            container.documentRepository.alreadyImported(hashed).isNotEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /**
     * The label of the app that shared the files (Milestone R, R.5): what the library shows where a name the person never saw would
     * be. It is the app's own label, never its package id. Android does not always say who sent a share, and when it does not (or
     * the sender is not visible to this app) the result is null, and the library shows the day and time instead.
     */
    private fun sourceAppLabel(): String? {
        val sender = callingPackage ?: referrer?.takeIf { it.scheme == "android-app" }?.host ?: return null
        return runCatching {
            val info = packageManager.getApplicationInfo(sender, 0)
            packageManager.getApplicationLabel(info).toString().trim().ifEmpty { null }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> {
            listOfNotNull(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                },
            )
        }

        Intent.ACTION_SEND_MULTIPLE -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            } else {
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            }
        }

        else -> {
            emptyList()
        }
    }
}
