package sk.ainet.rag.core.bundle

import sk.ainet.rag.core.document.Chunk
import sk.ainet.rag.core.index.Bm25Index
import kotlinx.serialization.Serializable

/**
 * The embedding half of the manifest: a record of how the vectors in this bundle were produced.
 *
 * Every field is load-bearing for parity. A device whose embedder disagrees on any of them is
 * searching a different vector space, and that failure mode produces no exception — only quietly
 * wrong rankings. The runtime therefore compares all of it against its own [EmbedderDescriptor]
 * before trusting `vectors.bin`.
 */
@Serializable
data class EmbeddingInfo(
    val modelId: String,
    val dimensions: Int,
    val normalized: Boolean,
    val queryPrefix: String,
    val documentPrefix: String,
)

/**
 * Describes the prebuilt vector index in the bundle's `vectors.index` section.
 *
 * `rag-core` does not read the section. [format] names what can: a
 * `sk.ainet.rag.core.index.VectorIndexProvider` with the same format id. The index is built
 * from the same vectors the [EmbeddingInfo] describes, one per chunk, in chunk order.
 */
@Serializable
data class VectorIndexInfo(
    val format: String,
)

/** A prebuilt vector index on its way into a bundle: its format id and its bytes. */
class EncodedVectorIndex(val format: String, val payload: ByteArray)

@Serializable
data class Bm25Params(val k1: Float, val b: Float, val avgDocLength: Float)

@Serializable
data class BundleManifest(
    val bundleFormatVersion: Int = CURRENT_FORMAT_VERSION,
    val contentVersion: Int,
    val builtAt: String,
    val chunkCount: Int,
    val chunkerVersion: Int,
    val bm25: Bm25Params,
    val embedding: EmbeddingInfo? = null,
    // Absent from the JSON when null (explicitNulls = false), as the embedding block is.
    val vectorIndex: VectorIndexInfo? = null,
) {
    companion object {
        /**
         * The newest version this build reads and writes.
         *
         * - 1 was the upstream ZIP.
         * - 2 is the LRB2 section container with the binary BM25 index.
         * - 3 is version 2 plus an optional `vectors.index` section, described by
         *   [BundleManifest.vectorIndex].
         *
         * A bundle is written as the lowest version that can express it: one without a
         * `vectors.index` section is written as version 2, byte for byte as before, and
         * readers of version 2 keep reading it. A bundle with the section is version 3, which
         * a version-2 reader refuses instead of skipping the section silently.
         */
        const val CURRENT_FORMAT_VERSION: Int = 3

        /** The version of a bundle without a `vectors.index` section. */
        const val SECTIONS_FORMAT_VERSION: Int = 2
    }
}

/**
 * The persisted shape of a chunk: what retrieval needs at runtime, nothing the build can
 * recompute. In particular [text] is the display text — the embedded view already did its job
 * producing the index and the vectors.
 */
@Serializable
data class StoredChunk(
    val chunkId: String,
    val docId: String,
    val title: String,
    val heading: String? = null,
    val category: String,
    val aliases: List<String> = emptyList(),
    val screen: String? = null,
    val appVersionMin: String? = null,
    val appVersionMax: String? = null,
    val text: String,
    // Both null-defaulted and suppressed from JSON when absent (explicitNulls = false), so
    // bundles without site metadata keep their exact bytes and older runtimes read newer bundles.
    val urlPath: String? = null,
    val anchor: String? = null,
    val component: String? = null,
    val componentVersion: String? = null,
    // Nullable rather than emptyList(): encodeDefaults = true would write an empty list on
    // every chunk, breaking byte-identity for bundles that never set it.
    val headingPath: List<String>? = null,
) {
    companion object {
        fun from(chunk: Chunk) = StoredChunk(
            chunkId = chunk.chunkId,
            docId = chunk.docId,
            title = chunk.title,
            heading = chunk.heading,
            category = chunk.category,
            aliases = chunk.aliases,
            screen = chunk.screen,
            appVersionMin = chunk.appVersionMin,
            appVersionMax = chunk.appVersionMax,
            text = chunk.displayText,
            urlPath = chunk.urlPath,
            anchor = chunk.anchor,
            component = chunk.component,
            componentVersion = chunk.componentVersion,
            headingPath = chunk.headingPath,
        )
    }
}

/** A precomputed answer to known phrasings of a question. BM25-matched, so no model is required. */
@Serializable
data class Cluster(
    val id: String,
    val questions: List<String>,
    val answer: String,
    val chunkIds: List<String>,
)

/**
 * An opened bundle. A build that produced no embeddings yields a null [vectors] — valid output.
 *
 * [vectorIndex] holds the bytes of the `vectors.index` section, unparsed, when the bundle has
 * one; the manifest's [BundleManifest.vectorIndex] names their format. A bundle may carry the
 * float [vectors], a prebuilt index, or both.
 */
class Bundle(
    val manifest: BundleManifest,
    val chunks: List<StoredChunk>,
    val bm25: Bm25Index,
    val vectors: FloatArray?,
    val clusters: List<Cluster>,
    val vectorIndex: ByteArray? = null,
)

object BundleEntries {
    const val MANIFEST = "manifest.json"
    const val CHUNKS = "chunks.json"
    const val BM25 = "bm25.bin"
    const val VECTORS = "vectors.bin"
    const val VECTOR_INDEX = "vectors.index"
    const val CLUSTERS = "clusters.json"
}
