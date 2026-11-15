// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A backup file in the folder scheduled backups go to. */
data class BackupFile(val id: String, val name: String, val lastModified: Long)

/**
 * Which backups a folder keeps (FR-SND-013): the newest [KEEP] whose names are `OpenScanner-*.osbackup`. Anything else in the
 * folder is the person's and is never touched, whatever its name.
 */
object BackupRetention {
    const val KEEP = 5
    const val PREFIX = "OpenScanner-"
    const val EXTENSION = ".osbackup"

    fun isBackupName(name: String): Boolean = name.startsWith(PREFIX) && name.endsWith(EXTENSION)

    /** What a backup is called while it is written (R12b-012): not a backup's name, so a killed write is never taken for one. */
    const val PARTIAL = ".partial"

    fun partialName(finalName: String): String = finalName + PARTIAL

    /** True for a name this app gives a backup it is still writing: `OpenScanner-*.osbackup.partial`, possibly with a counter. */
    fun isPartialName(name: String): Boolean = name.startsWith(PREFIX) && name.endsWith(EXTENSION + PARTIAL)

    /** The final name of a partial one: [partialName] undone. */
    fun finalName(partial: String): String = partial.removeSuffix(PARTIAL)

    /** The backups to delete from [files]: every backup but the newest [keep], newest by modified time and then by name. */
    fun toDelete(files: List<BackupFile>, keep: Int = KEEP): List<BackupFile> =
        files.filter { isBackupName(it.name) }
            .sortedWith(compareByDescending<BackupFile> { it.lastModified }.thenByDescending { it.name })
            .drop(keep)

    /** `OpenScanner-2026-10-19.osbackup`, in the phone's own time zone. */
    fun fileName(at: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        PREFIX + DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(at).atZone(zone)) + EXTENSION
}

/**
 * A scheduled backup built for a cloud destination and kept in the cache while its upload is resumed (FR-SND-013).
 *
 * A resumed upload sends the same file again, so the newest cloud copy is the file as it was built. One built long ago would be
 * named as the newest backup while it is days old, so an older file is built again instead (A11b-020).
 */
object PendingBackup {
    const val MAX_AGE_MILLIS = 24L * 60 * 60 * 1000

    /** True when a file built at [builtAt] may still be sent at [now]. A file dated after [now] (the clock was set back) is not. */
    fun isFresh(builtAt: Long, now: Long): Boolean = builtAt <= now && now - builtAt <= MAX_AGE_MILLIS
}

/** How hard a passphrase is to guess, for the hint under the field. A hint, not a rule: only [TOO_SHORT] is refused. */
enum class PassphraseStrength {
    TOO_SHORT,
    WEAK,
    FAIR,
    STRONG,
    ;

    companion object {
        /** Twelve characters: long enough that a guessed passphrase is not a dictionary word (A11-012). Older backups still open. */
        const val MIN_LENGTH = 12

        /**
         * Length counts most (a long sentence beats a short jumble); each kind of character used (lower, upper, digit, other) adds
         * a little; a passphrase that is one character repeated is weak whatever its length.
         */
        fun of(passphrase: CharSequence): PassphraseStrength {
            if (passphrase.length < MIN_LENGTH) return TOO_SHORT
            if (passphrase.toString().toSet().size <= 2) return WEAK
            val kinds = listOf(
                passphrase.any { it.isLowerCase() },
                passphrase.any { it.isUpperCase() },
                passphrase.any { it.isDigit() },
                passphrase.any { !it.isLetterOrDigit() },
            ).count { it }
            val score = passphrase.length + kinds * 3
            return when {
                score >= 26 -> STRONG
                score >= 17 -> FAIR
                else -> WEAK
            }
        }
    }
}
