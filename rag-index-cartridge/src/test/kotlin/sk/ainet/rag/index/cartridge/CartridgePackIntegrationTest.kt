package sk.ainet.rag.index.cartridge

import kotlinx.coroutines.test.runTest
import sk.ainet.cartridge.pack.PackException
import sk.ainet.cartridge.pack.PackVerifier
import sk.ainet.rag.LocalRag
import sk.ainet.rag.core.agent.LocalRagState
import sk.ainet.rag.core.bundle.BundleCodec
import sk.ainet.rag.core.bundle.ExternalVectorIndex
import sk.ainet.rag.core.index.ExhaustiveVectorIndex
import java.io.File
import java.security.KeyPairGenerator
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * LocalRag over a real pack: the bundle names its vectors, the pack was built from them, and
 * retrieval goes through the Cartridge Runtime ABI.
 *
 * Needs a bundle written with `--vector-index external` and a pack materialized from its
 * exported vectors (README, "Serving the vectors from a cartridge pack"). Give them with
 *
 *   -Plocalrag.cartridge.bundle=<docs.lrb> -Plocalrag.cartridge.pack=<pack_dir> -Plocalrag.cartridge.key=<keyid>=<public key .pem>
 *
 * Without them the tests are skipped and say so.
 */
class CartridgePackIntegrationTest {

    private class Given(val bundle: ByteArray, val pack: File, val keyId: String, val key: java.security.PublicKey)

    private fun given(): Given? {
        val bundle = System.getProperty("localrag.cartridge.bundle")
        val pack = System.getProperty("localrag.cartridge.pack")
        val key = System.getProperty("localrag.cartridge.key")
        if (bundle == null || pack == null || key == null) {
            println("SKIPPED ${this::class.simpleName}: no pack given (-Plocalrag.cartridge.bundle, .pack, .key)")
            return null
        }
        val (keyId, keyFile) = key.split('=', limit = 2)
        return Given(File(bundle).readBytes(), File(pack), keyId, PackVerifier.parsePublicKey(File(keyFile).readText()))
    }

    private val questions = listOf(
        "How do I read a file line by line?",
        "What is a record class?",
        "How does garbage collection work?",
        "virtual threads",
        "How do I handle a checked exception?",
    )

    @Test
    fun `LocalRag retrieves through the pack what the float vectors retrieve`() = runTest {
        val given = given() ?: return@runTest
        val bundle = BundleCodec.decode(given.bundle)
        assertEquals(ExternalVectorIndex.FORMAT, bundle.manifest.vectorIndex?.format)
        val topK = 4
        val provider = CartridgeVectorIndex.Provider(
            given.pack.toPath(), mapOf(given.keyId to given.key), minimumTopK = topK * 5,   // the retriever fetches five times topK
        )
        try {
            val throughPack = LocalRag(LocalRag.Config(loadBundle = { given.bundle }, topK = topK, vectorIndexes = listOf(provider)))
            throughPack.initialize()
            assertEquals(true, (throughPack.state.value as? LocalRagState.Ready)?.usingVectors, "state: ${throughPack.state.value}")
            // Without a provider the runtime falls back to the bundle's float vectors: the exact answer.
            val exact = LocalRag(LocalRag.Config(loadBundle = { given.bundle }, topK = topK))
            exact.initialize()

            var same = 0
            var total = 0
            for (question in questions) {
                val got = throughPack.retrieveOnly(question).map { it.chunkId }
                val want = exact.retrieveOnly(question).map { it.chunkId }
                println("$question\n  pack : $got\n  exact: $want")
                assertTrue(got.isNotEmpty(), "no passage for `$question`")
                total += want.size
                same += want.count { it in got }
            }
            // A 4-bit index ranks nearly as the float vectors do; BM25 and fusion are the same on both sides.
            assertTrue(same >= total * 3 / 4, "only $same of $total passages agree with the exact retrieval")
            throughPack.release()
            exact.release()
        } finally {
            provider.close()
        }
    }

    @Test
    fun `the pack's neighbours are the true neighbours, mostly`() {
        val given = given() ?: return
        val bundle = BundleCodec.decode(given.bundle)
        val vectors = bundle.vectors ?: run {
            println("SKIPPED: the bundle has no float vectors to compare with")
            return
        }
        val dimensions = bundle.manifest.embedding!!.dimensions
        val exact = ExhaustiveVectorIndex(vectors, dimensions)
        CartridgeVectorIndex.open(
            given.pack.toPath(), mapOf(given.keyId to given.key), bundle.manifest.chunkCount, ExternalVectorIndex.decode(bundle.vectorIndex!!),
        ).use { index ->
            val k = minOf(10, index.packTopK)
            var overlap = 0
            var top1 = 0
            val queries = minOf(50, bundle.manifest.chunkCount)
            for (q in 0 until queries) {
                val row = q * bundle.manifest.chunkCount / queries
                val query = vectors.copyOfRange(row * dimensions, (row + 1) * dimensions)
                val want = exact.search(query, k).map { it.chunkIndex }
                val got = index.search(query, k).map { it.chunkIndex }
                if (got.firstOrNull() == want.first()) top1++
                overlap += want.count { it in got }
            }
            println("pack vs exact over $queries queries: top-1 $top1/$queries, recall@$k ${overlap.toFloat() / (queries * k)}")
            assertTrue(top1 >= queries * 9 / 10, "top-1 agrees for $top1 of $queries queries")
            assertTrue(overlap >= queries * k * 7 / 10, "recall@$k is ${overlap.toFloat() / (queries * k)}")
        }
    }

    @Test
    fun `a pack is refused for another bundle's vectors, and under a key that did not sign it`() {
        val given = given() ?: return
        val bundle = BundleCodec.decode(given.bundle)
        val other = "sha256:" + "0".repeat(64)
        val wrongVectors = assertFailsWith<PackException> {
            CartridgeVectorIndex.open(given.pack.toPath(), mapOf(given.keyId to given.key), bundle.manifest.chunkCount, other)
        }
        assertContains(wrongVectors.message!!, "not built from this bundle's vectors")

        val stranger = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().public
        assertFailsWith<PackException> {
            CartridgeVectorIndex.open(given.pack.toPath(), mapOf(given.keyId to stranger), bundle.manifest.chunkCount)
        }
    }
}
