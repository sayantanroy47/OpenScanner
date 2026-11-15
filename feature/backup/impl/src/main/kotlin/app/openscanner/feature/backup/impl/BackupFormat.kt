// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Why a backup could not be read. Each is its own sentence on the restore screen, so the person knows what to do next. */
enum class BackupError {
    /** The file does not start with `OSBK`: it is not an OpenScanner backup at all. */
    NOT_A_BACKUP,

    /** A format version, key derivation or cipher this build does not know: made by a newer app. */
    UNSUPPORTED_FORMAT,

    /** The passphrase does not open the backup (or its header was altered, which reads the same). */
    WRONG_PASSPHRASE,

    /** A segment does not authenticate: a byte was changed, or segments were moved or swapped. */
    CORRUPT,

    /**
     * The file ends early: its last segment is missing or cut short, as an interrupted copy leaves it. A short last segment that
     * does not open is reported here too, because a cut and a changed byte cannot be told apart in it.
     */
    TRUNCATED,

    /** The library in the backup has a newer database schema than this app can open. */
    NEWER_SCHEMA,

    /** The contents do not match the manifest: a file is missing, extra, or has the wrong size or SHA-256. */
    VERIFY_FAILED,

    /** There is not enough free space to stage the restore (it needs twice the backup's size). */
    NO_SPACE,

    /**
     * The library has more files than a backup's manifest can list in the size a restore reads. Refused when the backup is
     * made, so the
     * person learns it then, not when they need the backup.
     */
    TOO_MANY_FILES,

    /**
     * A library file the database copy names was removed while the backup was being written (a page deleted, Trash emptied), so the
     * backup's database and its files would disagree (R12b-011). Nothing was kept; trying again makes a whole backup.
     */
    LIBRARY_CHANGED,
}

/** A backup that cannot be read, and why. An [IOException], so it passes unchanged through the ZIP streams it is read under. */
class BackupException(val error: BackupError, message: String = error.name) : IOException(message)

/**
 * The `.osbackup` header (FR-SND-013, M7 D7). It is plain, fixed-size and big-endian, and it is the AAD of every segment, so a
 * change to any of its bytes makes every segment fail to open.
 *
 * ```
 * offset size field
 *      0    4 magic "OSBK"
 *      4    2 format version (1)
 *      6    1 KDF id (1 = PBKDF2-HMAC-SHA256)
 *      7    1 cipher id (1 = AES-256-GCM STREAM)
 *      8    4 KDF iterations (600 000)
 *     12    4 segment size, plaintext bytes (1 048 576)
 *     16   16 salt (random)
 *     32    7 nonce prefix (random)
 *     39   32 key check: HMAC-SHA256(check key, bytes 0..38)
 *     71      first segment
 * ```
 */
class BackupHeader(
    val formatVersion: Int,
    val kdfId: Int,
    val cipherId: Int,
    val iterations: Int,
    val segmentSize: Int,
    val salt: ByteArray,
    val noncePrefix: ByteArray,
    val keyCheck: ByteArray,
) {
    /** The first 39 bytes: everything the key check covers. */
    fun unsignedBytes(): ByteArray = ByteBuffer.allocate(UNSIGNED_SIZE)
        .put(MAGIC)
        .putShort(formatVersion.toShort())
        .put(kdfId.toByte())
        .put(cipherId.toByte())
        .putInt(iterations)
        .putInt(segmentSize)
        .put(salt)
        .put(noncePrefix)
        .array()

    /** All 71 bytes, as written to the file and used as the segments' AAD. */
    fun bytes(): ByteArray = unsignedBytes() + keyCheck

    companion object {
        val MAGIC: ByteArray = byteArrayOf('O'.code.toByte(), 'S'.code.toByte(), 'B'.code.toByte(), 'K'.code.toByte())
        const val FORMAT_VERSION = 1
        const val KDF_PBKDF2_SHA256 = 1
        const val CIPHER_AES_GCM_STREAM = 1

        /** OWASP's 2023 figure for PBKDF2-HMAC-SHA256. A backup outlives the phone, so the cost is paid once per backup, not per read. */
        const val ITERATIONS = 600_000

        /** A header asking for more is refused rather than run: a crafted file must not hang the restore for hours. */
        const val MAX_ITERATIONS = 10_000_000

        const val SEGMENT_SIZE = 1 shl 20
        const val SALT_SIZE = 16
        const val NONCE_PREFIX_SIZE = 7
        const val KEY_CHECK_SIZE = 32
        const val UNSIGNED_SIZE = 4 + 2 + 1 + 1 + 4 + 4 + SALT_SIZE + NONCE_PREFIX_SIZE
        const val SIZE = UNSIGNED_SIZE + KEY_CHECK_SIZE

        /**
         * Reads and checks a header's shape. The key check is not verified here (it needs the passphrase): see [BackupKeys.open].
         *
         * @throws BackupException [BackupError.NOT_A_BACKUP] for a wrong magic or a file shorter than a header,
         *   [BackupError.UNSUPPORTED_FORMAT] for a version, KDF, cipher, iteration count or segment size this build does not take.
         */
        fun read(input: InputStream): BackupHeader {
            val bytes = ByteArray(SIZE)
            var read = 0
            while (read < SIZE) {
                val n = input.read(bytes, read, SIZE - read)
                if (n < 0) break
                read += n
            }
            if (read < MAGIC.size || !bytes.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) {
                throw BackupException(BackupError.NOT_A_BACKUP)
            }
            if (read < SIZE) throw BackupException(BackupError.TRUNCATED)
            val buffer = ByteBuffer.wrap(bytes, MAGIC.size, SIZE - MAGIC.size)
            val version = buffer.short.toInt() and 0xFFFF
            val kdf = buffer.get().toInt() and 0xFF
            val cipher = buffer.get().toInt() and 0xFF
            val iterations = buffer.int
            val segment = buffer.int
            val salt = ByteArray(SALT_SIZE).also { buffer.get(it) }
            val prefix = ByteArray(NONCE_PREFIX_SIZE).also { buffer.get(it) }
            val check = ByteArray(KEY_CHECK_SIZE).also { buffer.get(it) }
            val supported = version == FORMAT_VERSION &&
                kdf == KDF_PBKDF2_SHA256 &&
                cipher == CIPHER_AES_GCM_STREAM &&
                iterations in 1..MAX_ITERATIONS &&
                segment == SEGMENT_SIZE
            if (!supported) throw BackupException(BackupError.UNSUPPORTED_FORMAT)
            return BackupHeader(version, kdf, cipher, iterations, segment, salt, prefix, check)
        }
    }
}

/** The two keys a passphrase gives: one seals the segments, one proves the passphrase before any segment is tried. */
class BackupKeys private constructor(val encryption: SecretKeySpec, private val check: ByteArray) {
    /** The key check over [unsignedHeader], a header's first 39 bytes. */
    fun keyCheckFor(unsignedHeader: ByteArray): ByteArray = hmac(check, unsignedHeader)

    companion object {
        /**
         * Derives the keys: PBKDF2-HMAC-SHA256 gives a 32-byte master key, and HMAC-SHA256 of that key over two fixed labels gives
         * the encryption and the check keys. One PBKDF2 block, so a 64-byte output does not double the cost.
         */
        fun derive(passphrase: CharArray, salt: ByteArray, iterations: Int): BackupKeys {
            val spec = PBEKeySpec(passphrase, salt, iterations, MASTER_BITS)
            val master = try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
            val encryption = hmac(master, "osbackup v1 encryption".toByteArray(Charsets.US_ASCII))
            val check = hmac(master, "osbackup v1 key check".toByteArray(Charsets.US_ASCII))
            master.fill(0)
            return BackupKeys(SecretKeySpec(encryption, "AES"), check)
        }

        /** A fresh header and its keys for a new backup. [iterations] is lowered only by tests. */
        fun create(
            passphrase: CharArray,
            iterations: Int = BackupHeader.ITERATIONS,
            random: SecureRandom = SecureRandom(),
        ): Pair<BackupHeader, BackupKeys> {
            val salt = ByteArray(BackupHeader.SALT_SIZE).also(random::nextBytes)
            val prefix = ByteArray(BackupHeader.NONCE_PREFIX_SIZE).also(random::nextBytes)
            val keys = derive(passphrase, salt, iterations)
            val unsigned = BackupHeader(
                BackupHeader.FORMAT_VERSION, BackupHeader.KDF_PBKDF2_SHA256, BackupHeader.CIPHER_AES_GCM_STREAM,
                iterations, BackupHeader.SEGMENT_SIZE, salt, prefix, ByteArray(BackupHeader.KEY_CHECK_SIZE),
            )
            val check = keys.keyCheckFor(unsigned.unsignedBytes())
            return BackupHeader(
                unsigned.formatVersion, unsigned.kdfId, unsigned.cipherId, iterations, unsigned.segmentSize, salt, prefix, check,
            ) to keys
        }

        /**
         * The keys for an existing [header], or [BackupError.WRONG_PASSPHRASE] when the passphrase's key check does not match. The
         * comparison is constant-time.
         */
        fun open(passphrase: CharArray, header: BackupHeader): BackupKeys {
            val keys = derive(passphrase, header.salt, header.iterations)
            val expected = keys.keyCheckFor(header.unsignedBytes())
            if (!MessageDigest.isEqual(expected, header.keyCheck)) throw BackupException(BackupError.WRONG_PASSPHRASE)
            return keys
        }

        private const val MASTER_BITS = 256

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(data)
            }
    }
}
