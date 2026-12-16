package dev.kolib.app.ai

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Downloads over the network: asking again when the server has a short problem, and what's said when it still has. */
class FetchTest {
    private lateinit var server: ServerSocket
    private val asked = AtomicInteger()
    private var waits = longArrayOf()

    /** Answers with [codes] in turn (the last one from then on), then the file "hello". */
    private fun serve(vararg codes: Int) {
        server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                s.use {
                    val reader = it.getInputStream().bufferedReader()
                    while (reader.readLine().orEmpty().isNotEmpty()) Unit
                    val n = asked.getAndIncrement()
                    val code = codes[minOf(n, codes.size - 1)]
                    val body = if (code == 200) "hello" else ""
                    val head = if (code == 302) "Location: /moved\r\n" else ""
                    it.getOutputStream().write("HTTP/1.1 $code X\r\n${head}Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    it.getOutputStream().flush()
                }
            }
        }
    }

    private val url get() = "http://127.0.0.1:${server.localPort}/file"

    @Before
    fun noWaiting() {
        waits = ModelStore.waits
        ModelStore.waits = longArrayOf(0, 0, 0)
    }

    @After
    fun stop() {
        ModelStore.waits = waits
        runCatching { server.close() }
    }

    @Test
    fun aShortProblemOnTheServerIsAskedAgain() {
        serve(502, 503, 200)
        val answer = ModelStore.fetch(url, 0)
        assertEquals(200, answer.code)
        assertEquals("hello", answer.body.readBytes().decodeToString())
        answer.close()
        assertEquals(3, asked.get())
    }

    @Test
    fun aServerThatKeepsFailingIsAskedOnlyAFewTimes() {
        serve(502)
        assertEquals(502, ModelStore.fetch(url, 0).code)
        assertEquals(4, asked.get())
    }

    @Test
    fun aFileThatIsntThereIsntAskedForAgain() {
        serve(404)
        assertEquals(404, ModelStore.fetch(url, 0).code)
        assertEquals(1, asked.get())
    }

    @Test
    fun aMovedFileIsFollowedAndAskedAgainFromTheStart() {
        serve(302, 502, 302, 200)
        val answer = ModelStore.fetch(url, 0)
        assertEquals(200, answer.code)
        answer.close()
        assertEquals(4, asked.get())
    }

    @Test
    fun whatsSaidWhenItStillFails() {
        assertTrue(ModelStore.busy(502) && ModelStore.busy(503) && ModelStore.busy(429))
        assertFalse(ModelStore.busy(404) || ModelStore.busy(501))
        assertEquals("Hugging Face isn't answering right now. Try again in a minute.", ModelStore.failed(502, "https://huggingface.co/x/y").message)
        assertEquals("Hugging Face isn't answering right now. Try again in a minute.", ModelStore.failed(503, "https://cas-bridge.xethub.hf.co/x").message)
        assertEquals("The server isn't answering right now. Try again in a minute.", ModelStore.failed(502, "https://github.com/x").message)
        assertEquals("The download failed (error 404).", ModelStore.failed(404, "https://huggingface.co/x/y").message)
    }
}
