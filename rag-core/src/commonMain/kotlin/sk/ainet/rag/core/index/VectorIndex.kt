package sk.ainet.rag.core.index

import sk.ainet.rag.core.bundle.VectorIndexInfo
import kotlin.math.sqrt

/**
 * Semantic search over the chunk vectors of a bundle: the seam between the retriever and
 * whatever holds the vectors.
 *
 * A hit's index is the chunk's position in the bundle. Scores are cosine similarities, or an
 * approximation of them: an implementation that stores compressed vectors returns approximate
 * scores, and the [search] floor then applies to the approximation.
 *
 * [ExhaustiveVectorIndex] is the implementation `rag-core` ships; it needs nothing but the
 * float vectors. Others arrive through a [VectorIndexProvider].
 */
interface VectorIndex {
    val dimensions: Int
    val chunkCount: Int

    /**
     * The [topK] best chunks for [query], best first, ties by lower chunk index.
     *
     * Scores at or below [minimumScore] are discarded before ranking. The floor matters to
     * fusion: without it every chunk occupies a vector rank, and rank fusion will happily
     * promote a passage whose only merit is existing.
     */
    fun search(query: FloatArray, topK: Int, minimumScore: Float = DEFAULT_MINIMUM_SCORE): List<ScoredChunk>

    companion object {
        /** Near-orthogonal is noise: below this cosine there is no weak match to salvage. */
        const val DEFAULT_MINIMUM_SCORE = 0.03f

        /** Normalization happens once, at build time; queries then stay a pure dot product. */
        fun normalize(vector: FloatArray): FloatArray {
            var squares = 0.0
            for (value in vector) squares += value.toDouble() * value
            val norm = sqrt(squares).toFloat()
            if (norm == 0f) return vector.copyOf()
            return FloatArray(vector.size) { vector[it] / norm }
        }
    }
}

/** The index over plain float vectors: [ExhaustiveVectorIndex]. Kept so that `VectorIndex(vectors, n)` still reads as before. */
fun VectorIndex(vectors: FloatArray, dimensions: Int): VectorIndex = ExhaustiveVectorIndex(vectors, dimensions)

/**
 * Exhaustive cosine search over pre-normalized vectors: every score is a single dot product.
 *
 * Exhaustive is a feature at this scale. A few thousand chunks times a few hundred dimensions
 * scans in low single-digit milliseconds on a phone, and an ANN structure would trade that
 * simplicity for recall loss and another artifact to version. A profile that disagrees installs
 * another [VectorIndex] through a [VectorIndexProvider].
 */
class ExhaustiveVectorIndex(private val vectors: FloatArray, override val dimensions: Int) : VectorIndex {

    override val chunkCount: Int = if (dimensions == 0) 0 else vectors.size / dimensions

    init {
        require(dimensions >= 0) { "dimensions must not be negative" }
        require(dimensions == 0 || vectors.size % dimensions == 0) {
            "vector data of ${vectors.size} floats does not divide into $dimensions dimensions"
        }
    }

    override fun search(query: FloatArray, topK: Int, minimumScore: Float): List<ScoredChunk> {
        if (topK <= 0 || chunkCount == 0) return emptyList()
        require(query.size == dimensions) {
            "query has ${query.size} dimensions, index has $dimensions"
        }

        val hits = ArrayList<ScoredChunk>(chunkCount)
        for (chunkIndex in 0 until chunkCount) {
            val base = chunkIndex * dimensions
            var similarity = 0f
            for (d in 0 until dimensions) {
                similarity += vectors[base + d] * query[d]
            }
            if (similarity > minimumScore) hits += ScoredChunk(chunkIndex, similarity)
        }
        hits.sortWith(compareByDescending<ScoredChunk> { it.score }.thenBy { it.chunkIndex })
        return if (hits.size <= topK) hits else ArrayList(hits.subList(0, topK))
    }
}

/**
 * One installable [VectorIndex] implementation that a bundle can carry prebuilt.
 *
 * A bundle with a `vectors.index` section names the section's format in its manifest
 * ([VectorIndexInfo.format]). The facade matches that against [format] and asks the winning
 * provider to open the section. This keeps `rag-core` free of the code that reads the format:
 * a provider lives in an edge module, as embedders and generators do.
 */
interface VectorIndexProvider {
    /** The index format this provider opens; the manifest selects by equality on it. */
    val format: String

    /**
     * Opens [payload], the bytes of the bundle's `vectors.index` section.
     *
     * The result must report [dimensions] and [chunkCount]; the caller checks both.
     *
     * @throws IllegalArgumentException or IllegalStateException if the payload is not a valid index
     */
    fun open(payload: ByteArray, info: VectorIndexInfo, dimensions: Int, chunkCount: Int): VectorIndex
}
