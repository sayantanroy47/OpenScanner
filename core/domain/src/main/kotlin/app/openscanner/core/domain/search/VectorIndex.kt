// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue
import kotlin.math.sqrt

/** The byte form of an embedding and the arithmetic on it (M6 6.4). */
object VectorMath {
    /** Little-endian float32, four bytes per value: the layout `text_chunk.embedding` stores. */
    fun encode(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        buffer.asFloatBuffer().put(vector)
        return buffer.array()
    }

    /** The values stored by [encode], or null when the bytes are not a whole number of floats. */
    fun decode(bytes: ByteArray): FloatArray? {
        if (bytes.size % Float.SIZE_BYTES != 0) return null
        val values = FloatArray(bytes.size / Float.SIZE_BYTES)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(values)
        return values
    }

    /**
     * The vector scaled to length one, so a dot product is a cosine. A zero vector stays zero: it has no direction, and
     * scaling it would divide by nothing.
     */
    fun normalized(vector: FloatArray): FloatArray {
        var squares = 0.0
        for (value in vector) squares += value.toDouble() * value
        val norm = sqrt(squares).toFloat()
        if (norm == 0f) return vector.copyOf()
        return FloatArray(vector.size) { vector[it] / norm }
    }
}

/** One chunk the vector search found, with its cosine similarity to the question. */
data class VectorHit(
    val chunkId: Long,
    val pageId: String,
    val score: Float,
)

/**
 * The embeddings of every chunk, held in one matrix and searched by brute force (M6 6.4, ARD 7.6 "vectors").
 *
 * **Why brute force, and not `sqlite-vec`.** The extension is the ARD's first choice, but it has to be compiled for
 * Android and loaded through the SQLite driver, and that cannot be built or verified without a device. A scan over
 * normalised float vectors is the ARD's stated fallback, is exact rather than approximate, and fits the budget: a dot
 * product over 100 000 chunks of 384 values is about 38 million multiply-adds, which a single core does in tens of
 * milliseconds. The timing test in `VectorIndexTest` measures that claim on this code.
 *
 * **Memory.** The matrix is `count * dimension * 4` bytes, so 100 000 chunks at 384 dimensions take about 150 MB. That is
 * the honest cost of this choice, and the reason the ARD's float16 mapping is the next step if a library needs it.
 *
 * Not thread-safe. The owner ([SemanticIndex]) serialises building and searching.
 *
 * @param dimension the length every vector must have. A vector of another length is refused, not padded.
 * @param expectedCount how many vectors are about to be added. Sizing the matrix once for it avoids copying a large matrix
 *   while it grows, which is the part of building the index that costs the most memory at peak.
 */
class VectorIndex(val dimension: Int, expectedCount: Int = INITIAL_CAPACITY) {
    init {
        require(dimension > 0) { "dimension must be positive" }
    }

    private val initial = expectedCount.coerceAtLeast(1)
    private var size = 0
    private var chunkIds = LongArray(initial)
    private var pageIds = arrayOfNulls<String>(initial)
    private var documentIds = arrayOfNulls<String>(initial)
    private var matrix = FloatArray(initial * dimension)

    /** How many vectors are held. */
    val count: Int get() = size

    /**
     * Adds one chunk's vector, normalised on the way in.
     *
     * @return false, and adds nothing, when [vector] does not have [dimension] values or has a value that is not a number. A NaN
     *   would make every score it touches NaN, and the ranking of the whole index with it.
     */
    fun add(chunkId: Long, pageId: String, vector: FloatArray, documentId: String = ""): Boolean {
        if (vector.size != dimension || !vector.all { it.isFinite() }) return false
        ensureCapacity(size + 1)
        VectorMath.normalized(vector).copyInto(matrix, size * dimension)
        chunkIds[size] = chunkId
        pageIds[size] = pageId
        documentIds[size] = documentId
        size++
        return true
    }

    /**
     * The [k] chunks most similar to [query], best first. Fewer when the index holds fewer than [k]; none when it is empty.
     *
     * A bounded min-heap keeps the best [k] as the scan goes, so the cost is one pass over the matrix and no sort of all of
     * it.
     *
     * @throws IllegalArgumentException when [query] does not have [dimension] values.
     */
    fun topK(query: FloatArray, k: Int, accept: (documentId: String) -> Boolean = { true }): List<VectorHit> {
        require(query.size == dimension) { "query has ${query.size} values, the index holds $dimension" }
        if (k <= 0 || size == 0) return emptyList()
        val unit = VectorMath.normalized(query)
        val heap = PriorityQueue<Scored>(k, compareBy<Scored> { it.score })
        val data = matrix
        for (row in 0 until size) {
            // A chunk whose document is no longer accepted (a trashed or missing document) takes no place in the best k, so a
            // live document is not crowded out of the answer by one nobody can open (A9c-D03).
            if (!accept(documentIds[row].orEmpty())) continue
            val base = row * dimension
            var score = 0f
            for (d in 0 until dimension) score += data[base + d] * unit[d]
            if (heap.size < k) {
                heap.add(Scored(row, score))
            } else if (score > heap.peek().score) {
                heap.poll()
                heap.add(Scored(row, score))
            }
        }
        return heap.sortedByDescending { it.score }.map { hit ->
            VectorHit(chunkId = chunkIds[hit.row], pageId = pageIds[hit.row].orEmpty(), score = hit.score)
        }
    }

    /** Forgets every vector. The index is rebuilt from storage after a change, so this is the start of that. */
    fun clear() {
        size = 0
        pageIds.fill(null)
        documentIds.fill(null)
    }

    private fun ensureCapacity(needed: Int) {
        val capacity = chunkIds.size
        if (needed <= capacity) return
        // Growing by half rather than doubling keeps the transient peak at one and a half times the final size.
        val grown = maxOf(needed, capacity + capacity / 2)
        chunkIds = chunkIds.copyOf(grown)
        pageIds = pageIds.copyOf(grown)
        documentIds = documentIds.copyOf(grown)
        matrix = matrix.copyOf(grown * dimension)
    }

    private class Scored(val row: Int, val score: Float)

    private companion object {
        const val INITIAL_CAPACITY = 256
    }
}

/**
 * Merges ranked lists into one, by reciprocal rank (M6 6.4): an item scores the sum of `1 / (k + rank)` over the lists it is
 * in. Word search and vector search rank on different scales, so their scores cannot be added; their ranks can.
 */
object RankFusion {
    /** The constant from the original reciprocal-rank-fusion paper. It keeps one list's first place from drowning another's. */
    const val DEFAULT_K: Int = 60

    /**
     * The items of [rankings], each once, best first. Ties keep the order they were first seen, so the list an earlier
     * argument names wins a tie.
     */
    fun <T> fuse(rankings: List<List<T>>, k: Int = DEFAULT_K): List<T> {
        require(k > 0) { "k must be positive" }
        val scores = LinkedHashMap<T, Double>()
        for (ranking in rankings) {
            ranking.distinct().forEachIndexed { rank, item ->
                scores[item] = (scores[item] ?: 0.0) + 1.0 / (k + rank + 1)
            }
        }
        return scores.entries.sortedByDescending { it.value }.map { it.key }
    }
}
