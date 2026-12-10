package sk.ainet.rag.core

import sk.ainet.rag.core.bundle.ExternalVectorIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ExternalVectorIndexTest {

    private val digest = "sha256:" + "0123456789abcdef".repeat(4)

    @Test
    fun `the section names the digest it was written for`() {
        val encoded = ExternalVectorIndex.encode(digest)
        assertEquals(ExternalVectorIndex.FORMAT, encoded.format)
        assertEquals("""{"vectorsDigest":"$digest"}""", encoded.payload.decodeToString())
        assertEquals(digest, ExternalVectorIndex.decode(encoded.payload))
    }

    @Test
    fun `anything but a sha256 digest is refused, both ways`() {
        assertFailsWith<IllegalArgumentException> { ExternalVectorIndex.encode("sha256:abc") }
        assertFailsWith<IllegalArgumentException> { ExternalVectorIndex.encode(digest.uppercase()) }
        assertFailsWith<IllegalArgumentException> { ExternalVectorIndex.decode("TV8".encodeToByteArray()) }
        assertFailsWith<IllegalArgumentException> { ExternalVectorIndex.decode("""{"vectorsDigest":"md5:00"}""".encodeToByteArray()) }
    }
}
