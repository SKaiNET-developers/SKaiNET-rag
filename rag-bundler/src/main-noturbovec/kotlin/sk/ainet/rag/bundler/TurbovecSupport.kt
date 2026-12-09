package sk.ainet.rag.bundler

import sk.ainet.rag.core.bundle.EncodedVectorIndex

/**
 * The stub compiled by default: rag-index-turbovec needs a newer SKaiNET than the rest of this
 * build uses, so it is part of the build only with `-Plocalrag.turbovec=true`. Selecting
 * `--vector-index turbovec` refuses at runtime with the remedy.
 */
@Suppress("UNUSED_PARAMETER")
internal fun buildTurbovecIndex(vectors: FloatArray, dimensions: Int, bits: Int): EncodedVectorIndex =
    fail(
        "turbovec support is not compiled into this build; rebuild with -Plocalrag.turbovec=true",
    )
