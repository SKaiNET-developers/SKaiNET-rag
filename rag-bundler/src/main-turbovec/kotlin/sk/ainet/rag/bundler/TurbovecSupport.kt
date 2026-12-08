package sk.ainet.rag.bundler

import sk.ainet.rag.core.bundle.EncodedVectorIndex
import sk.ainet.rag.index.turbovec.TurboQuantVectorIndex

/** The quantized index of rag-index-turbovec, compiled in with `-Plocalrag.turbovec=true`. */
internal fun buildTurbovecIndex(vectors: FloatArray, dimensions: Int, bits: Int): EncodedVectorIndex {
    if (dimensions % 8 != 0) {
        fail("--vector-index turbovec needs a number of dimensions that is a multiple of 8, got $dimensions")
    }
    return TurboQuantVectorIndex.build(vectors, dimensions, bits).encode()
}
