// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.testing.TimeBudget
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.system.measureNanoTime

class VectorMathTest {
    @Test
    fun `an embedding survives the trip to bytes and back exactly`() {
        val vector = floatArrayOf(0.25f, -1.5f, 3.0e-7f, 1234.5f)

        val back = VectorMath.decode(VectorMath.encode(vector))

        assertThat(back!!.toList()).containsExactlyElementsIn(vector.toList()).inOrder()
    }

    @Test
    fun `the bytes are little-endian float32, four per value`() {
        val bytes = VectorMath.encode(floatArrayOf(1.0f))

        assertThat(bytes.size).isEqualTo(4)
        assertThat(bytes.map { it.toInt() and 0xff }).containsExactly(0x00, 0x00, 0x80, 0x3f).inOrder()
    }

    @Test
    fun `bytes that are not a whole number of floats are not an embedding`() {
        assertThat(VectorMath.decode(ByteArray(5))).isNull()
        assertThat(VectorMath.decode(ByteArray(0))!!.size).isEqualTo(0)
    }

    @Test
    fun `a vector is scaled to length one`() {
        val unit = VectorMath.normalized(floatArrayOf(3f, 4f))

        assertThat(unit[0]).isWithin(1e-6f).of(0.6f)
        assertThat(unit[1]).isWithin(1e-6f).of(0.8f)
    }

    @Test
    fun `a zero vector stays zero rather than becoming NaN`() {
        val unit = VectorMath.normalized(floatArrayOf(0f, 0f, 0f))

        assertThat(unit.toList()).containsExactly(0f, 0f, 0f).inOrder()
    }
}

class VectorIndexTest {
    @Test
    fun `a vector with a value that is not a number is refused, so no score becomes NaN`() {
        val index = VectorIndex(2)

        assertThat(index.add(1L, "p1", floatArrayOf(1f, Float.NaN))).isFalse()
        assertThat(index.add(2L, "p2", floatArrayOf(Float.POSITIVE_INFINITY, 0f))).isFalse()
        assertThat(index.count).isEqualTo(0)
        assertThat(index.add(3L, "p3", floatArrayOf(1f, 0f))).isTrue()
        assertThat(index.topK(floatArrayOf(1f, 0f), 5).map { it.chunkId }).containsExactly(3L)
    }

    private fun unit(vararg values: Float) = values

    @Test
    fun `an empty index finds nothing`() {
        assertThat(VectorIndex(2).topK(floatArrayOf(1f, 0f), 5)).isEmpty()
    }

    @Test
    fun `a chunk of a document that is not accepted takes no place in the best k`() {
        val index = VectorIndex(2)
        index.add(1, "a", unit(1f, 0f), documentId = "trashed")
        index.add(2, "b", unit(0.9f, 0.1f), documentId = "live")
        index.add(3, "c", unit(0f, 1f), documentId = "live")

        val hits = index.topK(floatArrayOf(1f, 0f), 1) { it == "live" }

        assertThat(hits.map { it.chunkId }).containsExactly(2L)
    }

    @Test
    fun `the nearest vector comes first, then the next nearest`() {
        val index = VectorIndex(2)
        index.add(1, "a", unit(1f, 0f))
        index.add(2, "b", unit(0f, 1f))
        index.add(3, "c", unit(0.7f, 0.7f))

        val hits = index.topK(floatArrayOf(1f, 0f), 2)

        assertThat(hits.map { it.chunkId }).containsExactly(1L, 3L).inOrder()
        assertThat(hits[0].score).isWithin(1e-5f).of(1f)
        assertThat(hits[1].score).isWithin(1e-3f).of(0.7071f)
    }

    @Test
    fun `scores are cosines, so the length of a vector does not change its rank`() {
        val index = VectorIndex(2)
        index.add(1, "short", unit(0.1f, 0f))
        index.add(2, "long", unit(100f, 1f))

        val hits = index.topK(floatArrayOf(1f, 0f), 2)

        assertThat(hits.map { it.chunkId }).containsExactly(1L, 2L).inOrder()
        assertThat(hits[0].score).isWithin(1e-5f).of(1f)
    }

    @Test
    fun `k larger than the index returns every vector`() {
        val index = VectorIndex(3)
        repeat(4) { index.add(it.toLong(), "p$it", floatArrayOf(it + 1f, 1f, 0f)) }

        assertThat(index.topK(floatArrayOf(1f, 1f, 1f), 50)).hasSize(4)
    }

    @Test
    fun `k of zero or less returns nothing`() {
        val index = VectorIndex(2)
        index.add(1, "a", unit(1f, 0f))

        assertThat(index.topK(floatArrayOf(1f, 0f), 0)).isEmpty()
        assertThat(index.topK(floatArrayOf(1f, 0f), -3)).isEmpty()
    }

    @Test
    fun `a vector of the wrong length is refused and nothing is added`() {
        val index = VectorIndex(3)

        assertThat(index.add(1, "a", unit(1f, 0f))).isFalse()
        assertThat(index.count).isEqualTo(0)
    }

    @Test
    fun `a query of the wrong length is an error, not an empty answer`() {
        val index = VectorIndex(3)
        index.add(1, "a", unit(1f, 0f, 0f))

        val thrown = runCatching { index.topK(floatArrayOf(1f, 0f), 1) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `a dimension that is not positive is refused`() {
        assertThat(runCatching { VectorIndex(0) }.isFailure).isTrue()
    }

    @Test
    fun `the top k agree with a full sort of a random index`() {
        val random = Random(7)
        val dimension = 16
        val index = VectorIndex(dimension)
        val vectors = List(500) { FloatArray(dimension) { random.nextFloat() - 0.5f } }
        vectors.forEachIndexed { row, v -> index.add(row.toLong(), "p$row", v) }
        val query = FloatArray(dimension) { random.nextFloat() - 0.5f }

        val expected = vectors.withIndex()
            .map { (row, v) -> row.toLong() to cosine(query, v) }
            .sortedByDescending { it.second }
            .take(10)
            .map { it.first }

        assertThat(index.topK(query, 10).map { it.chunkId }).containsExactlyElementsIn(expected).inOrder()
    }

    @Test
    fun `growing past the first allocation keeps every vector`() {
        val index = VectorIndex(2)
        for (row in 0 until 1000) index.add(row.toLong(), "p$row", floatArrayOf(1f, row.toFloat()))

        assertThat(index.count).isEqualTo(1000)
        assertThat(index.topK(floatArrayOf(1f, 0f), 1).single().chunkId).isEqualTo(0L)
    }

    @Test
    fun `clear forgets every vector`() {
        val index = VectorIndex(2)
        index.add(1, "a", unit(1f, 0f))

        index.clear()

        assertThat(index.count).isEqualTo(0)
        assertThat(index.topK(floatArrayOf(1f, 0f), 1)).isEmpty()
    }

    @Test
    fun `the top ten of one hundred thousand chunks at 384 dimensions takes under 100 ms`() {
        // The exit criterion of phase 6.4, measured on the index code itself. The median of five searches is compared, so a
        // single slow run on a busy machine does not decide it. This test is run in the orchestrator's pass, not here.
        val random = Random(20261017)
        val dimension = 384
        val count = 100_000
        val index = VectorIndex(dimension, expectedCount = count)
        val vector = FloatArray(dimension)
        for (row in 0 until count) {
            for (d in 0 until dimension) vector[d] = random.nextFloat() - 0.5f
            index.add(row.toLong(), "p$row", vector)
        }
        val query = FloatArray(dimension) { random.nextFloat() - 0.5f }
        index.topK(query, 10)

        val millis = (1..5).map { measureNanoTime { index.topK(query, 10) } / 1_000_000 }.sorted()

        assertThat(index.count).isEqualTo(count)
        assertThat(millis[2]).isLessThan(TimeBudget.millis(100L))
    }

    private fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i].toDouble() * b[i]
            na += a[i].toDouble() * a[i]
            nb += b[i].toDouble() * b[i]
        }
        return dot / (sqrt(na) * sqrt(nb))
    }
}

class RankFusionTest {
    @Test
    fun `an item ranked well in two lists beats one ranked first in only one`() {
        val fused = RankFusion.fuse(listOf(listOf("a", "b", "c"), listOf("c", "a")))

        assertThat(fused).containsExactly("a", "c", "b").inOrder()
    }

    @Test
    fun `a single list keeps its own order`() {
        assertThat(RankFusion.fuse(listOf(listOf("x", "y", "z")))).containsExactly("x", "y", "z").inOrder()
    }

    @Test
    fun `no lists give nothing`() {
        assertThat(RankFusion.fuse<String>(emptyList())).isEmpty()
        assertThat(RankFusion.fuse(listOf(emptyList<String>()))).isEmpty()
    }

    @Test
    fun `an item repeated within one list counts once, at its first place`() {
        val fused = RankFusion.fuse(listOf(listOf("a", "a", "b")))

        assertThat(fused).containsExactly("a", "b").inOrder()
    }

    @Test
    fun `a tie keeps the order the items were first seen in`() {
        val fused = RankFusion.fuse(listOf(listOf("p"), listOf("q")))

        assertThat(fused).containsExactly("p", "q").inOrder()
    }

    @Test
    fun `k must be positive`() {
        assertThat(runCatching { RankFusion.fuse(listOf(listOf("a")), k = 0) }.isFailure).isTrue()
    }

    @Test
    fun `the default constant is the one the reciprocal rank fusion paper uses`() {
        assertThat(RankFusion.DEFAULT_K).isEqualTo(60)
        assertThat(abs(1.0 / (RankFusion.DEFAULT_K + 1) - 1.0 / 61)).isLessThan(1e-12)
    }
}
