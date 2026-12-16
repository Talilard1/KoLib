package dev.kolib.app.ai

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Reading what a model's file says of itself, and making the small file of its guessing layer from it. The files in
 * test/resources/gguf were made with llama.cpp's gguf-py; what tools/llama/guesser-part.py makes of the first is the
 * small file these check against (its size and sha256).
 */
@RunWith(RobolectricTestRunner::class)
class GgufTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun bytes(name: String): ByteArray = javaClass.getResourceAsStream("/gguf/$name")!!.use { it.readBytes() }
    private fun header(name: String) = GgufHeader.read(ByteArrayInputStream(bytes(name)))
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    private val source = bytes("guessing-layer.gguf")
    private val layer = AiModel(
        id = "test-guesser", name = "Test", maker = "Nobody", url = "https://example.invalid/test.gguf",
        bytes = PART_BYTES, sha256 = PART_SHA, licence = "Apache 2.0", guessingLayer = true,
    ) { "" }

    /** A server with the whole file, which gives the rest of it from where it's asked. */
    private fun serve(asked: MutableList<Long> = ArrayList()): (String, Long) -> ModelStore.Answer = { _, from ->
        asked += from
        ModelStore.Answer(if (from > 0) 206 else 200, ByteArrayInputStream(source, from.toInt(), source.size - from.toInt()))
    }

    @Test
    fun aFileSaysWhatKindOfModelItIs() {
        val h = header("guessing-layer.gguf")
        assertEquals("qwen35", h.arch)
        assertEquals(3L, h.layers)
        assertEquals(1L, h.guessLayers)
        assertEquals(2L, h.ownLayers)
        assertEquals(8L, h.width)
        assertTrue(h.hasGuesser)
        assertEquals(6, h.tensors.size)
        val proj = h.tensors.single { it.name == "blk.2.nextn.eh_proj.weight" }
        assertArrayEquals(longArrayOf(32, 4), proj.dims)
        assertEquals(4L * 34, proj.bytes)
        assertEquals(0L, h.dataStart % 32)
        // One that says it has a guessing layer, but was made without it.
        val says = header("qwen35-4b-says-guesser.gguf")
        assertEquals(1L, says.guessLayers)
        assertFalse(says.hasGuesser)
        assertEquals(32L, says.ownLayers)
        // Not a model's file at all.
        assertThrows(IOException::class.java) { GgufHeader.read(ByteArrayInputStream("not a model".toByteArray())) }
    }

    @Test
    fun theGuessingLayerIsMadeIntoASmallFileOfItsOwn() {
        val part = GuesserPart(header("guessing-layer.gguf"))
        assertEquals(PART_BYTES, part.size)
        assertEquals(listOf("blk.2.nextn.eh_proj.weight", "blk.2.attn_norm.weight", "blk.2.nextn.shared_head_norm.weight").sorted(),
            part.pieces.map { it.tensor.name }.sorted())
        assertEquals(PART_TENSORS_SHA, sha(part.pieces.sortedBy { it.to }.fold(ByteArray(0)) { a, p ->
            a + source.copyOfRange(p.from.toInt(), (p.from + p.bytes).toInt())
        }))
        // Nothing to make of one without it.
        assertThrows(IOException::class.java) { GuesserPart(header("qwen35-4b-like.gguf")) }
    }

    @Test
    fun aModelsGuessingLayerIsDownloadedByItself() {
        val store = ModelStore(File(folder.root, "models"))
        val seen = ArrayList<Long>()
        val asked = ArrayList<Long>()
        store.download(layer, serve(asked)) { seen += it }
        assertTrue(store.installed(layer))
        assertEquals(PART_SHA, sha(store.file(layer).readBytes()))
        assertEquals(PART_BYTES, seen.last())
        // The start of the file, then each of the layer's pieces: nothing else.
        assertEquals(4, asked.size)
        assertEquals(0L, asked.first())
    }

    @Test
    fun aGuessingLayerThatStoppedCarriesOnFromWhereItWas() {
        val store = ModelStore(File(folder.root, "models"))
        // The connection drops in the middle of the second piece.
        var pieces = 0
        val broken: (String, Long) -> ModelStore.Answer = { _, from ->
            if (from > 0) pieces++
            val end = if (pieces == 2) from.toInt() + 10 else source.size
            ModelStore.Answer(if (from > 0) 206 else 200, ByteArrayInputStream(source, from.toInt(), end - from.toInt()))
        }
        assertThrows(IOException::class.java) { store.download(layer, broken) }
        assertFalse(store.installed(layer))
        val had = store.partBytes(layer)
        assertTrue(had > 0)
        val asked = ArrayList<Long>()
        store.download(layer, serve(asked))
        assertEquals(PART_SHA, sha(store.file(layer).readBytes()))
        // The start again, then only what was left: from the middle of the second piece on.
        assertEquals(3, asked.size)
        // A server that won't give part of a file can't make it.
        val other = ModelStore(File(folder.root, "other"))
        val whole: (String, Long) -> ModelStore.Answer = { _, _ -> ModelStore.Answer(200, ByteArrayInputStream(source)) }
        assertThrows(IOException::class.java) { other.download(layer, whole) }
        assertFalse(other.installed(layer))
    }

    @Test
    fun aModelFoundOnlineGetsTheGuesserForItsKindAndSize() {
        assertEquals("qwen3.5-4b-guesser", AiModels.guesserFor(header("qwen35-4b-like.gguf"))?.id)
        // It says it has its own, but hasn't: the one for its size.
        assertEquals("qwen3.5-4b-guesser", AiModels.guesserFor(header("qwen35-4b-says-guesser.gguf"))?.id)
        // It has its own.
        assertNull(AiModels.guesserFor(header("guessing-layer.gguf")))
        assertEquals("gemma-4-e2b-guesser", AiModels.guesserFor(header("gemma4-e2b-like.gguf"))?.id)
        assertNull(AiModels.guesserFor(header("llama-like.gguf")))
    }

    companion object {
        private const val PART_BYTES = 704L
        private const val PART_SHA = "e6cbdebed98688f4798302c7e67ece1a20c23d8b26d34100eca94be265e2fa18"
        private const val PART_TENSORS_SHA = "8dd75daefd29e840dee63bde19910c35da84d24213544cb0410384d78402c86d"
    }
}
