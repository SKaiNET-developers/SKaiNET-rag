package sk.ainet.rag.index.cartridge

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import sk.ainet.cartridge.host.Cartridge
import sk.ainet.cartridge.host.Session
import sk.ainet.cartridge.pack.PackException
import sk.ainet.rag.core.bundle.ExternalVectorIndex
import sk.ainet.rag.core.bundle.VectorIndexInfo
import sk.ainet.rag.core.index.ScoredChunk
import sk.ainet.rag.core.index.VectorIndex
import sk.ainet.rag.core.index.VectorIndexProvider
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Path
import java.security.PublicKey

/**
 * A [VectorIndex] that a retrieval cartridge pack serves.
 *
 * The index and the code that searches it are in the pack: a signed directory with a frozen
 * index and a native runtime library. This class sends the query through the Cartridge Runtime
 * ABI and reads the answer; it does not know how the pack searches, or in which language its
 * runtime is written. Packs for it come from the blueprints `retrieval-turbovec-rust` and
 * `retrieval-turbovec-skainet`.
 *
 * Two things differ from an index inside the process:
 *
 * - A pack answers with a fixed number of neighbours per query, [packTopK], chosen when the pack
 *   was built. [search] refuses a larger `topK`, unless the pack already returns every chunk.
 * - The scores are those of the pack's runtime. For a quantized index they approximate the
 *   cosine, as the scores of `TurboQuantVectorIndex` do.
 *
 * [search] may be called from several threads; the calls run one at a time. [close] ends the
 * session and closes the pack.
 */
class CartridgeVectorIndex internal constructor(
    private val infer: (ByteArray) -> ByteArray,
    override val dimensions: Int,
    override val chunkCount: Int,
    /** The number of neighbours the pack returns per query. */
    val packTopK: Int,
    private val onClose: () -> Unit = {},
) : VectorIndex, AutoCloseable {

    init {
        require(dimensions > 0 && packTopK > 0 && chunkCount >= 0)
    }

    override fun search(query: FloatArray, topK: Int, minimumScore: Float): List<ScoredChunk> {
        if (topK <= 0 || chunkCount == 0) return emptyList()
        require(query.size == dimensions) {
            "query has ${query.size} dimensions, index has $dimensions"
        }
        require(topK <= packTopK || packTopK >= chunkCount) {
            "the pack returns $packTopK neighbours per query and $topK were asked for; " +
                "build the pack with attributes.top_k of at least $topK"
        }

        val input = ByteBuffer.allocate(4 * dimensions).order(ByteOrder.LITTLE_ENDIAN)
        input.asFloatBuffer().put(query)
        val records = ByteBuffer.wrap(infer(input.array())).order(ByteOrder.LITTLE_ENDIAN)
        check(records.capacity() == packTopK * RECORD_BYTES) {
            "the pack answered with ${records.capacity()} bytes, expected $packTopK records of $RECORD_BYTES"
        }

        // Records are best first; ties are in the order the seam asks for, lower id first.
        val hits = ArrayList<ScoredChunk>(minOf(topK, packTopK))
        for (rank in 0 until minOf(topK, packTopK)) {
            val id = records.getLong(rank * RECORD_BYTES)
            val score = records.getFloat(rank * RECORD_BYTES + 8)
            if (id == NO_ID) break   // padding: the index holds fewer vectors than the pack returns
            check(id in 0 until chunkCount) {
                "the pack returned id ${java.lang.Long.toUnsignedString(id)}, the bundle has $chunkCount chunks: " +
                    "the pack was not built from this bundle's vectors"
            }
            if (!(score > minimumScore)) break
            hits += ScoredChunk(id.toInt(), score)
        }
        return hits
    }

    override fun close() = onClose()

    /**
     * Opens the index of a bundle whose `vectors.index` section is an [ExternalVectorIndex]
     * reference, from the pack in [packDir].
     *
     * Every [open] verifies the pack against [trustedKeys] (key id to public key; see
     * `PackVerifier.parsePublicKey`) before loading anything from it, and then requires that
     * the pack's signed manifest lists an input with the digest the bundle names. A pack built
     * from other vectors is refused.
     *
     * @param minimumTopK the largest `topK` the host will search with (the retriever asks for
     *   five times `LocalRag.Config.topK`); a pack that returns fewer neighbours is refused at
     *   [open] instead of at the first query. 0 leaves the check to [search].
     */
    class Provider(
        private val packDir: Path,
        private val trustedKeys: Map<String, PublicKey>,
        private val minimumTopK: Int = 0,
    ) : VectorIndexProvider, AutoCloseable {

        private val opened = ArrayList<CartridgeVectorIndex>()

        override val format: String get() = ExternalVectorIndex.FORMAT

        override fun open(payload: ByteArray, info: VectorIndexInfo, dimensions: Int, chunkCount: Int): VectorIndex {
            require(info.format == format) { "expected an `$format` reference, got `${info.format}`" }
            val index = open(packDir, trustedKeys, chunkCount, ExternalVectorIndex.decode(payload))
            try {
                require(index.dimensions == dimensions) {
                    "the pack takes vectors of ${index.dimensions} dimensions, the bundle's have $dimensions"
                }
                require(minimumTopK <= index.packTopK || index.packTopK >= chunkCount) {
                    "the pack returns ${index.packTopK} neighbours per query, the host needs $minimumTopK; " +
                        "build the pack with attributes.top_k of at least $minimumTopK"
                }
            } catch (e: IllegalArgumentException) {
                index.close()
                throw e
            }
            synchronized(opened) { opened += index }
            return index
        }

        /** Closes the indexes this provider opened. */
        override fun close() {
            val all = synchronized(opened) { opened.toList().also { opened.clear() } }
            all.forEach { it.close() }
        }
    }

    companion object {
        /** One record of the `topk-record-le` encoding: uint64 id, float32 score, little-endian. */
        private const val RECORD_BYTES = 12

        /** The id of an unfilled slot, 2^64 - 1. */
        private const val NO_ID = -1L

        /**
         * Verifies the pack in [packDir], loads it and returns its index.
         *
         * @param chunkCount the number of chunks of the bundle the pack belongs to; the pack
         *   does not state how many vectors it holds
         * @param vectorsDigest if given, the pack's manifest must list an input with this
         *   digest: the vectors it was built from (see [ExternalVectorIndex])
         * @throws PackException if the pack does not verify, or was built from other vectors
         * @throws IllegalArgumentException if the pack is not a retrieval pack this class can call
         */
        fun open(
            packDir: Path,
            trustedKeys: Map<String, PublicKey>,
            chunkCount: Int,
            vectorsDigest: String? = null,
        ): CartridgeVectorIndex {
            val cartridge = Cartridge.open(packDir, trustedKeys)
            var session: Session? = null
            try {
                if (vectorsDigest != null && vectorsDigest !in inputDigests(cartridge.manifest)) {
                    throw PackException(
                        "The pack ${cartridge.id} was not built from this bundle's vectors: its manifest lists no " +
                            "input with the digest $vectorsDigest",
                    )
                }
                val io = cartridge.descriptor.getValue("io").jsonObject
                val input = io.getValue("input").jsonObject
                val output = io.getValue("output").jsonObject
                require(
                    io.string("mode") == "batch" && input.string("dtype") == "float32" &&
                        output.string("dtype") == "topk-record-le",
                ) {
                    "${cartridge.id} is not a retrieval pack this index can call: it takes ${input.string("dtype")} and " +
                        "returns ${output.string("dtype")} (${io.string("mode")}); needed are float32 and topk-record-le (batch)"
                }
                // The two numbers a retrieval pack fixes when it is built; its runtime reads them from the same place.
                val attributes = cartridge.descriptor["attributes"] as? JsonObject
                val dimensions = attributes?.positiveInt("embedding_dimensions")
                val topK = attributes?.positiveInt("top_k")
                require(dimensions != null && topK != null) {
                    "the descriptor of ${cartridge.id} does not state attributes.embedding_dimensions and attributes.top_k"
                }
                val opened = cartridge.session()
                session = opened
                return CartridgeVectorIndex(opened::infer, dimensions, chunkCount, topK) { cartridge.close() }
            } catch (e: RuntimeException) {
                session?.close()
                cartridge.close()
                throw e
            }
        }

        /**
         * The digests of the inputs a pack was built from: the `provenance.inputs` entries of its manifest that
         * the materializer names `input:<name>`. The other entries are the recipe's own sources.
         */
        internal fun inputDigests(manifest: JsonObject): Set<String> {
            val inputs = (manifest["provenance"] as? JsonObject)?.get("inputs") as? JsonArray ?: return emptySet()
            return inputs.mapNotNull { it as? JsonObject }
                .filter { it.string("name")?.startsWith("input:") == true }
                .mapNotNull { it.string("digest") }
                .toSet()
        }

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun JsonObject.positiveInt(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
    }
}
