// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Context
import android.content.Intent
import androidx.annotation.StringRes

/** The words for each way a backup or a restore can fail. */
internal object BackupWords {
    @StringRes
    fun error(error: BackupError?): Int = when (error) {
        BackupError.NOT_A_BACKUP -> R.string.os_feature_backup_impl_error_not_a_backup
        BackupError.UNSUPPORTED_FORMAT -> R.string.os_feature_backup_impl_error_unsupported
        BackupError.WRONG_PASSPHRASE -> R.string.os_feature_backup_impl_error_wrong_passphrase
        BackupError.CORRUPT -> R.string.os_feature_backup_impl_error_corrupt
        BackupError.TRUNCATED -> R.string.os_feature_backup_impl_error_truncated
        BackupError.NEWER_SCHEMA -> R.string.os_feature_backup_impl_error_newer_schema
        BackupError.VERIFY_FAILED -> R.string.os_feature_backup_impl_error_verify
        BackupError.NO_SPACE -> R.string.os_feature_backup_impl_error_no_space
        BackupError.TOO_MANY_FILES -> R.string.os_feature_backup_impl_error_too_many_files
        BackupError.LIBRARY_CHANGED -> R.string.os_feature_backup_impl_error_library_changed
        null -> R.string.os_feature_backup_impl_error_generic
    }

    @StringRes
    fun reason(reason: String?): Int = when (reason) {
        BackupReasons.NO_PASSPHRASE -> R.string.os_feature_backup_impl_reason_no_passphrase
        BackupReasons.NO_TARGET -> R.string.os_feature_backup_impl_reason_no_target
        BackupReasons.FOLDER_LOST -> R.string.os_feature_backup_impl_reason_folder_lost
        BackupReasons.NO_SPACE -> R.string.os_feature_backup_impl_reason_no_space
        BackupReasons.NOT_ALLOWED -> R.string.os_feature_backup_impl_reason_not_allowed
        BackupReasons.DESTINATION_GONE -> R.string.os_feature_backup_impl_reason_destination_gone
        BackupReasons.SIGN_IN -> R.string.os_feature_backup_impl_reason_sign_in
        BackupReasons.UPLOAD_FAILED -> R.string.os_feature_backup_impl_reason_upload_failed
        BackupReasons.GAVE_UP -> R.string.os_feature_backup_impl_reason_gave_up
        BackupReasons.LIBRARY_CHANGED -> R.string.os_feature_backup_impl_reason_library_changed
        else -> R.string.os_feature_backup_impl_reason_write_failed
    }

    @StringRes
    fun strength(strength: PassphraseStrength): Int = when (strength) {
        PassphraseStrength.TOO_SHORT -> R.string.os_feature_backup_impl_strength_too_short
        PassphraseStrength.WEAK -> R.string.os_feature_backup_impl_strength_weak
        PassphraseStrength.FAIR -> R.string.os_feature_backup_impl_strength_fair
        PassphraseStrength.STRONG -> R.string.os_feature_backup_impl_strength_strong
    }
}

/**
 * Restarts the app into a new process, which is how a confirmed restore is applied (FR-SND-013).
 *
 * The running process has the old library open: Room's connections and WAL, and caches in every repository and screen. Swapping
 * the files under it would mix two libraries, so the swap runs in [PendingRestore.applyIfAny], in the next process, before
 * anything opens the database. `makeRestartActivityTask` starts the launcher activity as the root of a clean task; the call
 * reaches the system before `exit` returns, and the system starts a new process for that activity. `Runtime.exit(0)` ends this
 * process rather than finishing activities, because a finished activity leaves the process and its open database alive.
 */
internal object AppRestart {
    fun restart(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val component = launch?.component
        if (component != null) context.startActivity(Intent.makeRestartActivityTask(component))
        Runtime.getRuntime().exit(0)
    }
}
