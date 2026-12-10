package sk.ainet.rag.core.bundle

/**
 * A `vectors.index` section that holds no index: it says which vectors an index kept outside
 * the bundle must have been built from.
 *
 * The bundle stays the record of what is searched. Whatever serves the index (a
 * `sk.ainet.rag.core.index.VectorIndexProvider` with the format [FORMAT]) must show that its
 * index was built from exactly these vectors before it answers; an index built from another
 * corpus of the same size would otherwise return wrong passages without any error.
 *
 * The digest is `sha256:` and 64 hex digits over the chunk vectors as bytes: one vector per
 * chunk in chunk order, each value a little-endian IEEE 754 float32. These are the bytes of
 * the file `rag-bundler --export-vectors` writes.
 */
object ExternalVectorIndex {
    /** The format id in the bundle manifest. */
    const val FORMAT: String = "external-v1"

    private const val PREFIX = "{\"vectorsDigest\":\""
    private const val SUFFIX = "\"}"
    private val DIGEST = Regex("sha256:[0-9a-f]{64}")

    /** The section for [vectorsDigest]. Deterministic: an equal digest gives equal bytes. */
    fun encode(vectorsDigest: String): EncodedVectorIndex {
        require(DIGEST.matches(vectorsDigest)) { "not a sha256 digest: `$vectorsDigest`" }
        return EncodedVectorIndex(FORMAT, (PREFIX + vectorsDigest + SUFFIX).encodeToByteArray())
    }

    /**
     * The digest a section written by [encode] names.
     *
     * @throws IllegalArgumentException if [payload] is not such a section
     */
    fun decode(payload: ByteArray): String {
        val text = payload.decodeToString()
        require(text.startsWith(PREFIX) && text.endsWith(SUFFIX)) { "not an `$FORMAT` vector index section" }
        val digest = text.substring(PREFIX.length, text.length - SUFFIX.length)
        require(DIGEST.matches(digest)) { "the `$FORMAT` section names no sha256 digest" }
        return digest
    }
}
