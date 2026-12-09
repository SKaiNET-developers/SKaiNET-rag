package sk.ainet.rag.index.turbovec

import sk.ainet.index.turbovec.TurboQuantIndex
import sk.ainet.rag.core.bundle.EncodedVectorIndex
import sk.ainet.rag.core.bundle.VectorIndexInfo
import sk.ainet.rag.core.index.ScoredChunk
import sk.ainet.rag.core.index.VectorIndex
import sk.ainet.rag.core.index.VectorIndexProvider

/**
 * A [VectorIndex] over quantized vectors: SKaiNET's `TurboQuantIndex`, a port of the Rust
 * library turbovec.
 *
 * Each vector is stored in 2, 3 or 4 bits per dimension instead of 32, so the index is 8 to 16
 * times smaller than the float vectors. The search still compares the query with every chunk;
 * what changes is the size, and that the scores are approximations of the cosine. The ranking
 * can therefore differ from the exhaustive float search, more so at fewer bits.
 *
 * The index is built once, at bundle time, with [build], and travels in the bundle's
 * `vectors.index` section in the file format of turbovec (version 8). [Provider] opens it at
 * run time.
 *
 * Limits: the number of dimensions must be a multiple of 8, at most 16384. The serialized index
 * has a fixed part of about `256 * dimensions * bitsPerDimension` bytes whatever the number of
 * chunks (nearly all zeros), so for a small corpus it can be larger than the float vectors.
 */
class TurboQuantVectorIndex private constructor(private val index: TurboQuantIndex) : VectorIndex {

    override val dimensions: Int get() = index.dim
    override val chunkCount: Int get() = index.size

    /** Bits stored per dimension: 2, 3 or 4. */
    val bitsPerDimension: Int get() = index.bitWidth

    override fun search(query: FloatArray, topK: Int, minimumScore: Float): List<ScoredChunk> {
        if (topK <= 0 || chunkCount == 0) return emptyList()
        require(query.size == dimensions) {
            "query has ${query.size} dimensions, index has $dimensions"
        }
        // Best first, ties by lower chunk index: the order the seam asks for.
        val found = index.search(query, topK)
        val hits = ArrayList<ScoredChunk>(found.k)
        for (rank in 0 until found.k) {
            val score = found.score(0, rank)
            if (!(score > minimumScore)) break
            hits += ScoredChunk(found.index(0, rank), score)
        }
        return hits
    }

    /** The index in the form [Provider] opens. Deterministic: equal vectors give equal bytes. */
    fun encode(): EncodedVectorIndex = EncodedVectorIndex(FORMAT, index.toBytes())

    /** Opens the `vectors.index` section of a bundle whose manifest names [FORMAT]. */
    object Provider : VectorIndexProvider {
        override val format: String get() = FORMAT

        override fun open(payload: ByteArray, info: VectorIndexInfo, dimensions: Int, chunkCount: Int): VectorIndex {
            require(info.format == FORMAT) { "expected a `$FORMAT` index, got `${info.format}`" }
            // Checks the payload as the format requires: sizes, checksums, value ranges.
            val opened = TurboQuantVectorIndex(TurboQuantIndex.fromBytes(payload))
            require(opened.dimensions == dimensions && opened.chunkCount == chunkCount) {
                "the index holds ${opened.chunkCount} vectors of ${opened.dimensions} dimensions, " +
                    "the bundle $chunkCount chunks of $dimensions"
            }
            return opened
        }
    }

    companion object {
        /** The format id in the bundle manifest: a turbovec index image, container version 8. */
        const val FORMAT: String = "turbovec-tv8"

        const val DEFAULT_BITS_PER_DIMENSION: Int = 4

        /**
         * Builds the index over [vectors] (row-major, one vector of [dimensions] floats per
         * chunk, in chunk order). The vectors must be normalized, as the vectors of a bundle
         * are, for the scores to approximate cosines.
         *
         * With [calibrate], a per-dimension correction is fitted from the vectors first. It can
         * improve the ranking when the embedding's coordinates are unevenly distributed; it
         * needs at least two vectors, and a few hundred to be a good fit.
         *
         * @throws IllegalArgumentException if [dimensions] is not a multiple of 8 between 8 and
         *   16384, if [bitsPerDimension] is not 2, 3 or 4, or if a value is not finite
         */
        fun build(
            vectors: FloatArray,
            dimensions: Int,
            bitsPerDimension: Int = DEFAULT_BITS_PER_DIMENSION,
            calibrate: Boolean = false,
        ): TurboQuantVectorIndex {
            require(dimensions > 0 && dimensions % 8 == 0) {
                "a turbovec index needs a number of dimensions that is a multiple of 8, got $dimensions"
            }
            require(vectors.size % dimensions == 0) {
                "vector data of ${vectors.size} floats does not divide into $dimensions dimensions"
            }
            val index = TurboQuantIndex(dimensions, bitsPerDimension)
            if (calibrate) index.calibrate(vectors)
            index.add(vectors)
            return TurboQuantVectorIndex(index)
        }
    }
}
