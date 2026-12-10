package sk.ainet.rag.index.cartridge

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import sk.ainet.rag.core.index.ExhaustiveVectorIndex
import sk.ainet.rag.core.index.ScoredChunk
import sk.ainet.rag.core.index.VectorIndex
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * What this class does with the bytes, without a pack: the pack is replaced by a function that
 * answers in the pack's encoding from an exact index over the same vectors.
 */
class CartridgeVectorIndexTest {

    private val dimensions = 16
    private val count = 40
    private val vectors = Random(3).let { r ->
        FloatArray(count * dimensions).also { all ->
            for (i in 0 until count) VectorIndex.normalize(FloatArray(dimensions) { r.nextFloat() * 2f - 1f }).copyInto(all, i * dimensions)
        }
    }
    private val exact = ExhaustiveVectorIndex(vectors, dimensions)
    private fun query(row: Int) = vectors.copyOfRange(row * dimensions, (row + 1) * dimensions)

    /** `topk-record-le`: [topK] records of uint64 id + float32 score; unfilled slots are id 2^64-1, score -inf. */
    private fun records(hits: List<ScoredChunk>, topK: Int): ByteArray {
        val out = ByteBuffer.allocate(12 * topK).order(ByteOrder.LITTLE_ENDIAN)
        for (rank in 0 until topK) {
            val hit = hits.getOrNull(rank)
            out.putLong(hit?.chunkIndex?.toLong() ?: -1L).putFloat(hit?.score ?: Float.NEGATIVE_INFINITY)
        }
        return out.array()
    }

    /** A stand-in for the pack: decodes the query as the pack would and answers from [exact]. */
    private fun pack(topK: Int, chunkCount: Int = count): CartridgeVectorIndex = CartridgeVectorIndex(
        infer = { input ->
            assertEquals(4 * dimensions, input.size)
            val floats = FloatArray(dimensions).also { ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }
            records(exact.search(floats, topK, Float.NEGATIVE_INFINITY), topK)
        },
        dimensions = dimensions,
        chunkCount = chunkCount,
        packTopK = topK,
    )

    @Test
    fun `returns what the pack returned, cut to topK and to the score floor`() {
        val index = pack(topK = 10)
        for (row in listOf(0, 7, 39)) {
            assertEquals(exact.search(query(row), 10), index.search(query(row), 10))
            assertEquals(exact.search(query(row), 3), index.search(query(row), 3))
            assertEquals(exact.search(query(row), 10, minimumScore = 0.3f), index.search(query(row), 10, minimumScore = 0.3f))
        }
        assertEquals(row0(), index.search(query(0), 1).single().chunkIndex)
    }

    private fun row0() = 0

    @Test
    fun `a topK beyond what the pack returns is refused, unless the pack returns every chunk`() {
        val e = assertFailsWith<IllegalArgumentException> { pack(topK = 10).search(query(1), 20) }
        assertContains(e.message!!, "attributes.top_k of at least 20")
        // 64 slots for 40 chunks: the rest is padding, and any topK is answerable.
        assertEquals(exact.search(query(1), 50), pack(topK = 64).search(query(1), 50))
    }

    @Test
    fun `an answer that cannot be this bundle's is an error`() {
        // The pack knows 40 vectors, the bundle says 30 chunks: an id of 30 or more shows the mismatch.
        val e = assertFailsWith<IllegalStateException> { pack(topK = 40, chunkCount = 30).search(query(35), 40) }
        assertContains(e.message!!, "not built from this bundle's vectors")

        val short = CartridgeVectorIndex({ ByteArray(12) }, dimensions, count, packTopK = 10)
        assertContains(assertFailsWith<IllegalStateException> { short.search(query(0), 5) }.message!!, "expected 10 records")
    }

    @Test
    fun `wrong query size and empty requests`() {
        val index = pack(topK = 10)
        assertFailsWith<IllegalArgumentException> { index.search(FloatArray(8), 5) }
        assertEquals(emptyList(), index.search(query(0), 0))
        assertEquals(emptyList(), pack(topK = 10, chunkCount = 0).search(query(0), 5))
    }

    @Test
    fun `only the inputs of a manifest count as what the pack was built from`() {
        val manifest = Json.parseToJsonElement(
            """{"provenance":{"inputs":[
                 {"name":"engine-source/a.tar.gz","digest":"sha256:aa"},
                 {"name":"input:corpus","digest":"sha256:bb"}]}}""",
        ).jsonObject
        assertEquals(setOf("sha256:bb"), CartridgeVectorIndex.inputDigests(manifest))
    }
}
