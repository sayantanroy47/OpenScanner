// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.openscanner.core.ui.share.SaveToPhone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Save to phone" from the system share sheet (DF1-024). The chooser starts this activity with the shared file's content URI, and its
 * type and name as extras ([SaveToPhone]). It asks where to keep the copy, copies the bytes there and says so. Only the chooser's own
 * PendingIntent starts it, so it is not exported.
 */
class SaveCopyActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = intent.data
        if (source == null) {
            finish()
            return
        }
        val mimeType = intent.getStringExtra(SaveToPhone.EXTRA_MIME) ?: DEFAULT_MIME
        val name = intent.getStringExtra(SaveToPhone.EXTRA_NAME).orEmpty()
        val create = registerForActivityResult(ActivityResultContracts.CreateDocument(mimeType)) { destination ->
            // Cancelled in the picker: nothing is saved and nothing is said.
            if (destination == null) finish() else copy(source, destination, name)
        }
        // A recreated activity gets its picker result back from the registry; it must not open the picker a second time.
        if (savedInstanceState == null) create.launch(name)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun copy(source: Uri, destination: Uri, name: String) {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                SaveAsWriter.write(contentResolver, destination) { contentResolver.openInputStream(source) }
            }
            // The toast says where the file went, as the share sheet's confirmation does (F2).
            val message = if (saved) {
                saveConfirmation(this@SaveCopyActivity, destination, name)
            } else {
                getString(R.string.os_feature_sendto_impl_save_copy_failed)
            }
            Toast.makeText(this@SaveCopyActivity, message, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private companion object {
        const val DEFAULT_MIME = "application/octet-stream"
    }
}
