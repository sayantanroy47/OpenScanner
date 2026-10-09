// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.openscanner.core.domain.importing.ImportRequest
import kotlinx.coroutines.launch

/**
 * The share target (M1 1.12-05, FR-LIB-001): "Share to OpenScanner" from the gallery, the Files app or any other app.
 *
 * It has no screen of its own. A shared file is a grant to *this* activity for as long as it lives, so the first thing it does
 * is copy what it was sent into the app; then it queues the import, opens the app on the progress of that import, and
 * finishes. The translucent theme is what keeps the sender's screen visible behind it for the moment that takes.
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
        lifecycleScope.launch {
            val staged = container.importStager.stage(shared)
            val workId = if (staged.isEmpty()) null else container.importScheduler.enqueue(ImportRequest(staged))
            startActivity(
                Intent(this@ImportActivity, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_IMPORT_PROGRESS)
                    .putExtra(MainActivity.EXTRA_WORK_ID, workId?.toString())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            )
            finish()
        }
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
