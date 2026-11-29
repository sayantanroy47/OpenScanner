// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.annotation.SuppressLint
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.assertFailsWith

/**
 * The `.osbackup` payload (FR-SND-013): the ZIP of the database, the library files and the manifest, written and read through
 * the cipher, with every file checked against the manifest.
 */
class BackupArchiveTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val passphrase = "a long and quiet passphrase"
    private lateinit var filesRoot: File
    private lateinit var database: File
    private lateinit var staging: File

    @Before
    fun setUp() {
        filesRoot = temp.newFolder("files")
        database = File(temp.root, "snapshot.db")
        staging = File(temp.root, "staging")
        fakeDatabase(database, SCHEMA)
        write("docs/d1/original.pdf", Random(1).nextBytes(1_500_000))
        write("docs/d1/pages/p1/original.jpg", Random(2).nextBytes(300_000))
        write("docs/d2/notes/n.m4a", ByteArray(0))
        // Not the library: work in progress, a language pack, an import being staged.
        write("docs/d1/original.pdf.tmp", Random(3).nextBytes(10))
        write("models/pack/model.bin", Random(4).nextBytes(10))
        write("imports/batch/a.jpg", Random(5).nextBytes(10))
    }

    private fun write(path: String, bytes: ByteArray) {
        File(filesRoot, path).apply { parentFile?.mkdirs() }.writeBytes(bytes)
    }

    private fun meta(schema: Int = SCHEMA) = BackupMeta(
        schemaVersion = schema,
        appVersionName = "1.7.0",
        appVersionCode = 70,
        createdAt = 1_760_000_000_000,
        documents = 2,
        pages = 1,
    )

    private fun backup(schema: Int = SCHEMA): ByteArray {
        val out = ByteArrayOutputStream()
        BackupArchive.write(out, passphrase.toCharArray(), database, filesRoot, meta(schema), iterations = TEST_ITERATIONS)
        return out.toByteArray()
    }

    private fun restore(bytes: ByteArray, words: String = passphrase, max: Int = SCHEMA): BackupManifest =
        BackupArchive.read(ByteArrayInputStream(bytes), words.toCharArray(), staging, max)

    private fun failure(bytes: ByteArray, words: String = passphrase, max: Int = SCHEMA): BackupError =
        assertFailsWith<BackupException> { restore(bytes, words, max) }.error

    @Test
    fun `a backup restores the database and exactly the library files, each checked`() {
        val manifest = restore(backup())

        assertThat(manifest.entries.map { it.path }).containsExactly(
            BackupArchive.DATABASE_ENTRY,
            "files/docs/d1/original.pdf",
            "files/docs/d1/pages/p1/original.jpg",
            "files/docs/d2/notes/n.m4a",
        ).inOrder()
        assertThat(File(staging, BackupArchive.DATABASE_ENTRY).readBytes()).isEqualTo(database.readBytes())
        listOf("docs/d1/original.pdf", "docs/d1/pages/p1/original.jpg", "docs/d2/notes/n.m4a").forEach { path ->
            assertThat(File(staging, "files/$path").readBytes()).isEqualTo(File(filesRoot, path).readBytes())
        }
        assertThat(File(staging, "files/models").exists()).isFalse()
        assertThat(File(staging, "files/docs/d1/original.pdf.tmp").exists()).isFalse()
        assertThat(manifest.schemaVersion).isEqualTo(SCHEMA)
        assertThat(manifest.appVersionName).isEqualTo("1.7.0")
        assertThat(manifest.appVersionCode).isEqualTo(70)
        assertThat(manifest.createdAt).isEqualTo(1_760_000_000_000)
        assertThat(manifest.documents).isEqualTo(2)
        assertThat(manifest.pages).isEqualTo(1)
        assertThat(manifest.filesRoot).isEqualTo(filesRoot.absolutePath)
        assertThat(manifest.entries.first { it.path.endsWith("original.jpg") }.sha256)
            .isEqualTo(sha(File(filesRoot, "docs/d1/pages/p1/original.jpg").readBytes()))
        assertThat(manifest.totalBytes).isEqualTo(database.length() + 1_500_000 + 300_000)
    }

    @Test
    fun `a verify checks the same things as a read, and keeps nothing`() {
        val bytes = backup()
        val scratch = File(temp.root, "scratch")
        val verified = BackupArchive.verify(ByteArrayInputStream(bytes), passphrase.toCharArray(), scratch)

        assertThat(staging.exists()).isFalse()
        assertThat(scratch.listFiles().orEmpty().toList()).isEmpty()
        assertThat(verified.entries).isEqualTo(restore(bytes).entries)
        assertThat(verified.schemaVersion).isEqualTo(SCHEMA)
    }

    @Test
    fun `a verify refuses a damaged or cut backup with the error a read gives`() {
        val bytes = backup()
        val flipped = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        val cut = bytes.copyOf(bytes.size - 10)
        for (damaged in listOf(flipped, cut)) {
            val error = assertFailsWith<BackupException> {
                BackupArchive.verify(ByteArrayInputStream(damaged), passphrase.toCharArray(), File(temp.root, "scratch"))
            }.error
            assertThat(error).isEqualTo(failure(damaged))
        }
    }

    @Test
    fun `a verify with the wrong passphrase is a wrong passphrase`() {
        val error = assertFailsWith<BackupException> {
            BackupArchive.verify(ByteArrayInputStream(backup()), "not the passphrase".toCharArray(), File(temp.root, "scratch"))
        }.error
        assertThat(error).isEqualTo(BackupError.WRONG_PASSPHRASE)
    }

    @Test
    fun `progress reaches the total`() {
        var last = 0L to 0L
        BackupArchive.write(
            ByteArrayOutputStream(),
            passphrase.toCharArray(),
            database,
            filesRoot,
            meta(),
            TEST_ITERATIONS,
        ) { done, total ->
            last = done to total
        }
        assertThat(last.first).isEqualTo(last.second)
        assertThat(last.second).isEqualTo(BackupArchive.sizeOf(database, filesRoot))
    }

    @Test
    fun `a stop is noticed part way, in the write and in the read`() {
        class Stopped : RuntimeException()
        var checks = 0
        assertFailsWith<Stopped> {
            BackupArchive.write(
                ByteArrayOutputStream(),
                passphrase.toCharArray(),
                database,
                filesRoot,
                meta(),
                TEST_ITERATIONS,
                checkCancelled = { if (++checks > 3) throw Stopped() },
            )
        }
        assertThat(checks).isEqualTo(4)
        val bytes = backup()
        checks = 0
        assertFailsWith<Stopped> {
            BackupArchive.read(
                ByteArrayInputStream(bytes),
                passphrase.toCharArray(),
                staging,
                SCHEMA,
                checkCancelled = { if (++checks > 3) throw Stopped() },
            )
        }
    }

    @Test
    fun `an empty library is a backup of the database alone`() {
        File(filesRoot, "docs").deleteRecursively()
        assertThat(restore(backup()).entries.map { it.path }).containsExactly(BackupArchive.DATABASE_ENTRY)
    }

    @Test
    fun `a backup of a newer schema is refused, and an older one is accepted to migrate on open`() {
        fakeDatabase(database, SCHEMA + 1)
        assertThat(failure(backup(SCHEMA + 1))).isEqualTo(BackupError.NEWER_SCHEMA)

        fakeDatabase(database, SCHEMA - 4)
        assertThat(restore(backup(SCHEMA - 4)).schemaVersion).isEqualTo(SCHEMA - 4)
    }

    @Test
    fun `a manifest whose schema is not the database's is refused`() {
        assertThat(failure(backup(SCHEMA - 1))).isEqualTo(BackupError.VERIFY_FAILED)
    }

    @Test
    fun `the wrong passphrase is refused`() {
        assertThat(failure(backup(), words = "the wrong one")).isEqualTo(BackupError.WRONG_PASSPHRASE)
    }

    @Test
    fun `a backup missing its last segment is truncated, and one with a changed byte is damaged`() {
        val sealed = backup()
        val segment = BackupHeader.SEGMENT_SIZE + SegmentNonce.TAG_SIZE
        val segments = (sealed.size - BackupHeader.SIZE + segment - 1) / segment
        assertThat(segments).isAtLeast(2)
        assertThat(failure(sealed.copyOf(BackupHeader.SIZE + (segments - 1) * segment))).isEqualTo(BackupError.TRUNCATED)

        val flipped = sealed.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x40).toByte() }
        assertThat(failure(flipped)).isEqualTo(BackupError.CORRUPT)
    }

    @Test
    fun `a file whose bytes do not match the manifest is refused`() {
        val db = database.readBytes()
        val page = byteArrayOf(1, 2, 3)
        val manifest = manifestOf(BackupArchive.DATABASE_ENTRY to db, "files/docs/d/p.jpg" to byteArrayOf(9, 9, 9))
        val sealed = sealZip(listOf(BackupArchive.DATABASE_ENTRY to db, "files/docs/d/p.jpg" to page, BackupArchive.MANIFEST to manifest))
        assertThat(failure(sealed)).isEqualTo(BackupError.VERIFY_FAILED)
    }

    @Test
    fun `a file the manifest does not list, or one it lists that is missing, is refused`() {
        val db = database.readBytes()
        val extra = sealZip(
            listOf(
                BackupArchive.DATABASE_ENTRY to db,
                "files/docs/d/p.jpg" to byteArrayOf(1),
                BackupArchive.MANIFEST to manifestOf(BackupArchive.DATABASE_ENTRY to db),
            ),
        )
        assertThat(failure(extra)).isEqualTo(BackupError.VERIFY_FAILED)

        val missing = sealZip(
            listOf(
                BackupArchive.DATABASE_ENTRY to db,
                BackupArchive.MANIFEST to manifestOf(BackupArchive.DATABASE_ENTRY to db, "files/docs/d/p.jpg" to byteArrayOf(1)),
            ),
        )
        assertThat(failure(missing)).isEqualTo(BackupError.VERIFY_FAILED)
    }

    @Test
    fun `a backup without a manifest or without a database is refused`() {
        val db = database.readBytes()
        assertThat(failure(sealZip(listOf(BackupArchive.DATABASE_ENTRY to db)))).isEqualTo(BackupError.VERIFY_FAILED)
        val noDatabase = sealZip(
            listOf(
                "files/docs/a" to byteArrayOf(1),
                BackupArchive.MANIFEST to manifestOf("files/docs/a" to byteArrayOf(1)),
            ),
        )
        assertThat(failure(noDatabase)).isEqualTo(BackupError.VERIFY_FAILED)
    }

    @Test
    fun `an entry that climbs out of the staging directory is refused and nothing is written outside it`() {
        val db = database.readBytes()
        val evil = sealZip(listOf(BackupArchive.DATABASE_ENTRY to db, "files/../../evil.txt" to byteArrayOf(1)))
        assertThat(failure(evil)).isEqualTo(BackupError.VERIFY_FAILED)
        assertThat(File(temp.root, "evil.txt").exists()).isFalse()
    }

    @Test
    fun `a manifest of a newer payload format is refused`() {
        val db = database.readBytes()
        val manifest = BackupManifest.json.encodeToString(
            BackupManifest.serializer(),
            manifestValue(BackupArchive.DATABASE_ENTRY to db).copy(format = BackupArchive.MANIFEST_FORMAT + 1),
        ).toByteArray()
        val sealed = sealZip(listOf(BackupArchive.DATABASE_ENTRY to db, BackupArchive.MANIFEST to manifest))
        assertThat(failure(sealed)).isEqualTo(BackupError.UNSUPPORTED_FORMAT)
    }

    @Test
    fun `a format 2 backup carries the chosen settings and the signature pictures, and says so`() {
        write("datastore/settings/appearance.json", "{\"themeMode\":\"dark\"}".toByteArray())
        write("datastore/settings/security.json", "{\"lockEnabled\":true}".toByteArray())
        val picture = Random(9).nextBytes(2_000)
        val out = ByteArrayOutputStream()
        BackupArchive.write(
            out,
            passphrase.toCharArray(),
            database,
            filesRoot,
            meta(),
            TEST_ITERATIONS,
            settings = BackupArchive.settingsFiles(filesRoot),
            pictures = mapOf(BackupArchive.signatureEntry("sig-1") to picture),
            parts = listOf(BackupArchive.PART_SETTINGS, BackupArchive.PART_SIGNATURES, BackupArchive.PART_BARCODES),
        )

        val manifest = restore(out.toByteArray())

        assertThat(manifest.format).isEqualTo(2)
        assertThat(manifest.parts).containsExactly("settings", "signatures", "barcodes")
        val paths = manifest.entries.map { it.path }
        assertThat(paths).contains("files/datastore/settings/appearance.json")
        // The lock's settings are never carried (R12b-010).
        assertThat(paths).doesNotContain("files/datastore/settings/security.json")
        assertThat(File(staging, "files/.backup/signatures/sig-1.png").readBytes()).isEqualTo(picture)
    }

    @Test
    fun `a page the database names that is deleted while the backup streams fails it, and an unnamed one is left out`() {
        val page = File(filesRoot, "docs/d2/notes/n.m4a")
        val named = File(filesRoot, "docs/d1/pages/p1/original.jpg")
        fun backUpDeleting(victim: File, referenced: Set<String>) {
            var deleted = false
            BackupArchive.write(
                ByteArrayOutputStream(),
                passphrase.toCharArray(),
                database,
                filesRoot,
                meta(),
                TEST_ITERATIONS,
                referenced = referenced,
            ) { _, _ ->
                // Deleted once the database is in, before the library files are read: the person emptied Trash meanwhile.
                if (!deleted) {
                    deleted = true
                    victim.delete()
                }
            }
        }
        backUpDeleting(page, referenced = setOf(named.absolutePath))
        assertThat(page.exists()).isFalse()

        val error = assertFailsWith<BackupException> { backUpDeleting(named, referenced = setOf(named.absolutePath)) }.error
        assertThat(error).isEqualTo(BackupError.LIBRARY_CHANGED)
    }

    @Test
    fun `an entry of a newer format is refused as a newer format, and the same entry in this format as damaged`() {
        val db = database.readBytes()
        val future = "parts/new-thing.bin" to byteArrayOf(1, 2)
        fun sealed(format: Int) = sealZip(
            listOf(
                BackupArchive.DATABASE_ENTRY to db,
                future,
                BackupArchive.MANIFEST to BackupManifest.json.encodeToString(
                    BackupManifest.serializer(),
                    manifestValue(BackupArchive.DATABASE_ENTRY to db).copy(format = format),
                ).toByteArray(),
            ),
        )
        assertThat(failure(sealed(BackupArchive.MANIFEST_FORMAT + 1))).isEqualTo(BackupError.UNSUPPORTED_FORMAT)
        assertThat(failure(sealed(BackupArchive.MANIFEST_FORMAT))).isEqualTo(BackupError.VERIFY_FAILED)
        assertThat(File(staging, "parts").exists()).isFalse()
    }

    @Test
    fun `a format 1 backup is still read`() {
        val db = database.readBytes()
        val manifest = BackupManifest.json.encodeToString(
            BackupManifest.serializer(),
            manifestValue(BackupArchive.DATABASE_ENTRY to db).copy(format = 1),
        ).toByteArray()
        val read = restore(sealZip(listOf(BackupArchive.DATABASE_ENTRY to db, BackupArchive.MANIFEST to manifest)))
        assertThat(read.format).isEqualTo(1)
        assertThat(read.parts).isEmpty()
    }

    @Test
    fun `only relative paths under db and files are safe`() {
        assertThat(BackupArchive.isSafePath(BackupArchive.DATABASE_ENTRY)).isTrue()
        assertThat(BackupArchive.isSafePath("files/docs/a/b.jpg")).isTrue()
        listOf(
            "", "/files/docs/a", "files/../x", "files/./x", "files//x", "files\\x", "db/other.db", "other/x", "files/docs/..",
        ).forEach { assertThat(BackupArchive.isSafePath(it)).isFalse() }
    }

    @Test
    fun `the schema is read from the database file's own header`() {
        assertThat(BackupArchive.schemaOf(database)).isEqualTo(SCHEMA)
        val notSqlite = temp.newFile("plain.bin").apply { writeBytes(ByteArray(200)) }
        assertThat(BackupArchive.schemaOf(notSqlite)).isEqualTo(-1)
    }

    /** Writes an SQLite-shaped file: the 16-byte magic, and `user_version` at offset 60. */
    private fun fakeDatabase(file: File, version: Int) {
        val bytes = Random(version).nextBytes(8192)
        "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII).copyInto(bytes)
        bytes[60] = (version ushr 24).toByte()
        bytes[61] = (version ushr 16).toByte()
        bytes[62] = (version ushr 8).toByte()
        bytes[63] = version.toByte()
        file.writeBytes(bytes)
    }

    // The files root is a made-up path that is only written into the manifest, never opened, so the SD card check does not apply.
    @SuppressLint("SdCardPath")
    private fun manifestValue(vararg entries: Pair<String, ByteArray>) = BackupManifest(
        format = BackupArchive.MANIFEST_FORMAT,
        schemaVersion = SCHEMA,
        appVersionName = "1.7.0",
        appVersionCode = 70,
        createdAt = 0,
        documents = 0,
        pages = 0,
        filesRoot = "/data/user/0/app.openscanner/files",
        entries = entries.map { (path, bytes) -> ManifestEntry(path, bytes.size.toLong(), sha(bytes)) },
    )

    private fun manifestOf(vararg entries: Pair<String, ByteArray>): ByteArray =
        BackupManifest.json.encodeToString(BackupManifest.serializer(), manifestValue(*entries)).toByteArray()

    /** A sealed ZIP of exactly [entries], for the cases the archive writer would never make. */
    private fun sealZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val (header, keys) = BackupKeys.create(passphrase.toCharArray(), iterations = TEST_ITERATIONS)
        val out = ByteArrayOutputStream()
        ZipOutputStream(SegmentEncryptingOutputStream(out, header, keys.encryption)).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private companion object {
        const val SCHEMA = 24
        const val TEST_ITERATIONS = 1_000
    }
}
