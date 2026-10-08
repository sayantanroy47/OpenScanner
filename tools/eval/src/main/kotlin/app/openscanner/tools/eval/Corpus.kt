// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.tools.eval

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * One corpus, as its committed manifest describes it (D8).
 *
 * @property name the corpus's own name, e.g. `capture-detection`.
 * @property licence the corpus's overall licence, in SPDX form where it has one.
 * @property source where a reader downloads it from.
 * @property items the files, each with its hash.
 */
@Serializable
data class Corpus(
    val name: String,
    val licence: String,
    val source: String,
    val items: List<CorpusItem>,
) {
    companion object {
        /**
         * JSON is configured to **reject unknown keys**, and that is a correctness choice.
         *
         * A manifest is the record of what a number was measured against. If a later version of this tool
         * stops reading a field — a per-item licence, say — a lenient parser would load the corpus and
         * quietly ignore the field, and the eval would report a number whose provenance nobody can
         * reconstruct. Failing on an unknown key makes "the manifest changed shape" a message rather than a
         * silence.
         */
        private val json = Json {
            ignoreUnknownKeys = false
            prettyPrint = true
        }

        /** Reads a manifest, with the path in every failure message: "Unexpected JSON token" alone is not a lead. */
        fun load(manifest: File): Corpus =
            runCatching { json.decodeFromString<Corpus>(manifest.readText()) }.getOrElse { failure ->
                throw IllegalArgumentException(
                    "Could not read the corpus manifest at ${manifest.path}: ${failure.message}",
                    failure,
                )
            }
    }
}

/**
 * One file in a corpus.
 *
 * @property path relative to the corpus root, with `/` separators so a manifest is portable between Windows
 *   and Linux.
 * @property sha256 the file's hash, lowercase hex.
 * @property licence this item's licence, which may differ from the corpus's — several public datasets mix
 *   sources, and recording one licence for the whole corpus would be a claim the corpus does not support.
 * @property expectations what a runner should find in this file. Free-form so a detector's corpus can record
 *   a quad and an OCR corpus can record text, without this class knowing about either.
 */
@Serializable
data class CorpusItem(
    val path: String,
    val sha256: String,
    val licence: String,
    val expectations: Map<String, String> = emptyMap(),
)

/** A file's SHA-256, lowercase hex. */
fun File.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { stream ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
    }
    return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
}

/** Why a corpus could not be checked. An empty list means it is complete and unmodified. */
data class CorpusProblem(val path: String, val reason: String)

/**
 * Checks a corpus against its manifest, and returns **every** problem rather than the first.
 *
 * All of them, because a developer who has just fetched a corpus wants to know whether one file failed or
 * twenty, and stopping at the first turns one round of fixing into twenty.
 *
 * The hash check is what makes an eval reproducible. Without it, a corpus that changed under us would make
 * every previously reported number meaningless while looking exactly like a regression in the engine — the
 * most expensive kind of wrong answer an eval can give.
 */
fun Corpus.verify(root: File): List<CorpusProblem> = items.flatMap { item ->
    val file = File(root, item.path.replace('/', File.separatorChar))
    when {
        !file.isFile -> {
            listOf(CorpusProblem(item.path, "missing under ${root.path}"))
        }

        file.sha256() != item.sha256.lowercase() -> {
            listOf(CorpusProblem(item.path, "sha256 differs: expected ${item.sha256}, found ${file.sha256()}"))
        }

        else -> {
            emptyList()
        }
    }
}
