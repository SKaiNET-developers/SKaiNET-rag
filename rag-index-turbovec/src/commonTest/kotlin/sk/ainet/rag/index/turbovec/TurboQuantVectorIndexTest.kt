package sk.ainet.rag.index.turbovec

import sk.ainet.rag.core.bundle.BundleCodec
import sk.ainet.rag.core.bundle.EmbeddingInfo
import sk.ainet.rag.core.bundle.VectorIndexInfo
import sk.ainet.rag.core.document.Chunk
import sk.ainet.rag.core.index.ExhaustiveVectorIndex
import sk.ainet.rag.core.index.VectorIndex
import kotlin.math.abs
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class TurboQuantVectorIndexTest {

    /**
     * [count] unit vectors in [clusters] loose groups: each is a group centre plus noise, as
     * chunk embeddings of related passages are. Purely random vectors would be near-orthogonal
     * and have no neighbours to find.
     */
    private fun corpus(count: Int, dimensions: Int, clusters: Int = 12, seed: Int = 7): FloatArray {
        val random = Random(seed)
        val centres = Array(clusters) { FloatArray(dimensions) { random.nextFloat() * 2f - 1f } }
        val all = FloatArray(count * dimensions)
        for (i in 0 until count) {
            val centre = centres[i % clusters]
            val v = FloatArray(dimensions) { centre[it] + 0.9f * (random.nextFloat() * 2f - 1f) }
            VectorIndex.normalize(v).copyInto(all, i * dimensions)
        }
        return all
    }

    private fun query(vectors: FloatArray, dimensions: Int, row: Int, seed: Int): FloatArray {
        val random = Random(seed)
        val v = FloatArray(dimensions) { vectors[row * dimensions + it] + 0.05f * (random.nextFloat() * 2f - 1f) }
        return VectorIndex.normalize(v)
    }

    @Test
    fun `finds what the exhaustive search finds`() {
        val dimensions = 256
        val count = 600
        val vectors = corpus(count, dimensions)
        val exact = ExhaustiveVectorIndex(vectors, dimensions)
        for (bits in intArrayOf(2, 3, 4)) {
            for (calibrate in booleanArrayOf(false, true)) {
                val quantized = TurboQuantVectorIndex.build(vectors, dimensions, bits, calibrate)
                assertEquals(count, quantized.chunkCount)
                assertEquals(dimensions, quantized.dimensions)
                var top1 = 0
                var overlap = 0
                var worstScoreError = 0f
                val queries = 60
                for (q in 0 until queries) {
                    val vector = query(vectors, dimensions, (q * 37) % count, q)
                    val want = exact.search(vector, 10)
                    val got = quantized.search(vector, 10)
                    if (want.first().chunkIndex == got.first().chunkIndex) top1++
                    val wanted = want.map { it.chunkIndex }.toSet()
                    overlap += got.count { it.chunkIndex in wanted }
                    val exactScores = exact.search(vector, count, minimumScore = -2f).associate { it.chunkIndex to it.score }
                    for (hit in got) worstScoreError = maxOf(worstScoreError, abs(hit.score - exactScores.getValue(hit.chunkIndex)))
                }
                val recall = overlap / (queries * 10f)
                println(
                    "TurboQuantVectorIndexTest: bits=$bits calibrate=$calibrate top1=$top1/$queries " +
                        "recall@10=$recall worst score error=$worstScoreError",
                )
                // The query is a stored vector with a little noise: its own chunk must come first.
                assertEquals(queries, top1, "bits=$bits calibrate=$calibrate")
                assertTrue(recall >= RECALL_FLOOR.getValue(bits), "bits=$bits calibrate=$calibrate recall@10=$recall")
                assertTrue(worstScoreError < 0.15f, "bits=$bits calibrate=$calibrate score error $worstScoreError")
            }
        }
    }

    @Test
    fun `honours topK the score floor and the tie order`() {
        val dimensions = 16
        // Chunks 0 and 2 are the same vector; chunk 1 is orthogonal to it; chunk 3 is opposite.
        val a = VectorIndex.normalize(FloatArray(dimensions) { if (it < 8) 1f else 0f })
        val b = VectorIndex.normalize(FloatArray(dimensions) { if (it < 8) 0f else 1f })
        val c = FloatArray(dimensions) { -a[it] }
        val index = TurboQuantVectorIndex.build(a + b + a + c, dimensions)

        val hits = index.search(a, topK = 4)
        assertEquals(listOf(0, 2), hits.take(2).map { it.chunkIndex }, "equal scores: lower chunk index first")
        assertEquals(hits[0].score, hits[1].score)
        assertTrue(hits.none { it.chunkIndex == 3 }, "an opposite vector is below the floor")
        assertTrue(hits.all { it.score > VectorIndex.DEFAULT_MINIMUM_SCORE })

        assertEquals(listOf(0), index.search(a, topK = 1).map { it.chunkIndex })
        assertEquals(4, index.search(a, topK = 10, minimumScore = -2f).size)
        assertTrue(index.search(a, topK = 10, minimumScore = 2f).isEmpty())
        assertTrue(index.search(a, topK = 0).isEmpty())
        assertFailsWith<IllegalArgumentException> { index.search(FloatArray(8), topK = 1) }
        assertTrue(TurboQuantVectorIndex.build(FloatArray(0), dimensions).search(a, topK = 3).isEmpty())
    }

    @Test
    fun `the encoded index is deterministic and opens to the same index`() {
        // Not a small number of dimensions: below about 160 the index takes half a second to
        // construct on Wasm (its codebook is solved numerically), and this test constructs six.
        val dimensions = 256
        val vectors = corpus(90, dimensions)
        val built = TurboQuantVectorIndex.build(vectors, dimensions, bitsPerDimension = 3, calibrate = true)
        val encoded = built.encode()
        assertEquals(TurboQuantVectorIndex.FORMAT, encoded.format)
        assertTrue(encoded.payload.contentEquals(TurboQuantVectorIndex.build(vectors, dimensions, 3, true).encode().payload))

        val info = VectorIndexInfo(TurboQuantVectorIndex.FORMAT)
        val opened = TurboQuantVectorIndex.Provider.open(encoded.payload, info, dimensions, 90)
        val q = query(vectors, dimensions, 5, 1)
        assertEquals(built.search(q, 10), opened.search(q, 10))
        assertEquals(3, (opened as TurboQuantVectorIndex).bitsPerDimension)

        // The provider checks the index against what the bundle declares, and the payload itself.
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.Provider.open(encoded.payload, info, dimensions, 91) }
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.Provider.open(encoded.payload, info, 384, 90) }
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.Provider.open(encoded.payload, VectorIndexInfo("other"), dimensions, 90) }
        val damaged = encoded.payload.copyOf().also { it[30] = (it[30] + 1).toByte() }
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.Provider.open(damaged, info, dimensions, 90) }
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.Provider.open(ByteArray(10), info, dimensions, 90) }
    }

    @Test
    fun `refuses dimensions and bit widths the index cannot hold`() {
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.build(FloatArray(20), dimensions = 10) }
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.build(FloatArray(16), dimensions = 16, bitsPerDimension = 5) }
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.build(FloatArray(17), dimensions = 16) }
        assertFailsWith<IllegalArgumentException> { TurboQuantVectorIndex.build(FloatArray(16) { Float.NaN }, dimensions = 16) }
    }

    @Test
    fun `travels in a bundle without the float vectors`() {
        val dimensions = 32
        val chunks = List(40) { i ->
            Chunk(
                chunkId = "doc-$i#0", docId = "doc-$i", title = "Title $i", heading = null, category = "general",
                aliases = emptyList(), screen = null, appVersionMin = null, appVersionMax = null,
                displayText = "text of chunk $i", embeddedText = "text of chunk $i", tokenCount = 4,
            )
        }
        val vectors = corpus(chunks.size, dimensions, clusters = 5)
        val embedding = EmbeddingInfo("test-model", dimensions, normalized = true, queryPrefix = "", documentPrefix = "")
        val bytes = BundleCodec.encode(
            chunks = chunks, vectors = null, clusters = emptyList(), contentVersion = 1, builtAt = "now",
            embedding = embedding, vectorIndex = TurboQuantVectorIndex.build(vectors, dimensions).encode(),
        )
        val bundle = BundleCodec.decode(bytes)
        assertEquals(3, bundle.manifest.bundleFormatVersion)
        assertEquals(TurboQuantVectorIndex.FORMAT, bundle.manifest.vectorIndex!!.format)

        val index = TurboQuantVectorIndex.Provider.open(bundle.vectorIndex!!, bundle.manifest.vectorIndex!!, dimensions, chunks.size)
        val hit = index.search(query(vectors, dimensions, 17, 3), topK = 1).single()
        assertEquals(17, hit.chunkIndex)
    }

    private companion object {
        /** Lowest recall@10 against the exhaustive search that the test accepts, per bit width. */
        val RECALL_FLOOR = mapOf(2 to 0.6f, 3 to 0.75f, 4 to 0.85f)
    }
}
