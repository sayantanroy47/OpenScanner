// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset

/** Which backups a folder keeps, what a backup is called, and the passphrase hint (FR-SND-013). */
class BackupRulesTest {
    @Test
    fun `a backup being written has a name that is not a backup's, and only the app's partial names are swept`() {
        val partial = BackupRetention.partialName("OpenScanner-2026-11-14.osbackup")
        assertThat(BackupRetention.isBackupName(partial)).isFalse()
        assertThat(BackupRetention.isPartialName(partial)).isTrue()
        assertThat(BackupRetention.isPartialName("OpenScanner-2026-11-14 (1).osbackup.partial")).isTrue()
        assertThat(BackupRetention.isPartialName("holiday.osbackup.partial")).isFalse()
        assertThat(BackupRetention.finalName(partial)).isEqualTo("OpenScanner-2026-11-14.osbackup")
        assertThat(BackupRetention.toDelete(List(7) { BackupFile("$it", partial, it.toLong()) })).isEmpty()
    }

    @Test
    fun `a folder keeps the newest five backups and deletes the rest`() {
        val backups = (1..8).map { day -> BackupFile("id$day", "OpenScanner-2026-10-0$day.osbackup", lastModified = day * 1000L) }
        val deleted = BackupRetention.toDelete(backups.shuffled())
        assertThat(deleted.map { it.id }).containsExactly("id3", "id2", "id1").inOrder()
    }

    @Test
    fun `files that are not backups are never deleted, whatever their age`() {
        val files = listOf(
            BackupFile("a", "OpenScanner-2026-01-01.osbackup", 1),
            BackupFile("b", "tax-return.pdf", 0),
            BackupFile("c", "OpenScanner-notes.txt", 0),
            BackupFile("d", "backup.osbackup", 0),
        ) + (2..6).map { BackupFile("n$it", "OpenScanner-2026-02-0$it.osbackup", it * 10L) }
        assertThat(BackupRetention.toDelete(files).map { it.id }).containsExactly("a")
    }

    @Test
    fun `a renamed duplicate still counts, and five or fewer deletes nothing`() {
        assertThat(BackupRetention.isBackupName("OpenScanner-2026-10-19 (1).osbackup")).isTrue()
        val five = (1..5).map { BackupFile("$it", "OpenScanner-2026-10-1$it.osbackup", it.toLong()) }
        assertThat(BackupRetention.toDelete(five)).isEmpty()
    }

    @Test
    fun `backups with the same time are ordered by name, newest name kept`() {
        val same = (1..6).map { BackupFile("$it", "OpenScanner-2026-10-1$it.osbackup", 5L) }
        assertThat(BackupRetention.toDelete(same).map { it.id }).containsExactly("1")
    }

    @Test
    fun `a backup is named for the day in the phone's time zone`() {
        // 2026-10-19 23:30 UTC is already 20 October in Tokyo.
        val at = 1_792_452_600_000L
        assertThat(BackupRetention.fileName(at, ZoneOffset.UTC)).isEqualTo("OpenScanner-2026-10-19.osbackup")
        assertThat(BackupRetention.fileName(at, ZoneId.of("Asia/Tokyo"))).isEqualTo("OpenScanner-2026-10-20.osbackup")
    }

    @Test
    fun `fewer than twelve characters is too short, and length beats variety`() {
        assertThat(PassphraseStrength.of("")).isEqualTo(PassphraseStrength.TOO_SHORT)
        assertThat(PassphraseStrength.of("Ab1!xyz")).isEqualTo(PassphraseStrength.TOO_SHORT)
        assertThat(PassphraseStrength.of("password")).isEqualTo(PassphraseStrength.TOO_SHORT)
        assertThat(PassphraseStrength.of("Abcdefg1")).isEqualTo(PassphraseStrength.TOO_SHORT)
        assertThat(PassphraseStrength.of("Abcdefghijk")).isEqualTo(PassphraseStrength.TOO_SHORT)
        assertThat(PassphraseStrength.of("aaaaaaaaaaaaaaaaaaaaaaaa")).isEqualTo(PassphraseStrength.WEAK)
        assertThat(PassphraseStrength.of("Abcdefghijk1")).isEqualTo(PassphraseStrength.FAIR)
        assertThat(PassphraseStrength.of("correct horse battery staple")).isEqualTo(PassphraseStrength.STRONG)
    }

    @Test
    fun `a pending upload file is sent for a day, and built again after that`() {
        val built = 1_000_000L
        assertThat(PendingBackup.isFresh(built, built)).isTrue()
        assertThat(PendingBackup.isFresh(built, built + PendingBackup.MAX_AGE_MILLIS)).isTrue()
        assertThat(PendingBackup.isFresh(built, built + PendingBackup.MAX_AGE_MILLIS + 1)).isFalse()
        // A file dated after now means the clock was set back, so its age is not known and it is built again.
        assertThat(PendingBackup.isFresh(built + 5, built)).isFalse()
    }
}
