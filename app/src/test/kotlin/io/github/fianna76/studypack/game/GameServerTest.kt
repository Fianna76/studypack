package io.github.fianna76.studypack.game

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The Android game server over real sockets: the same routes and behaviour as the desktop's (game.rs). */
class GameServerTest {

    private val events = LinkedBlockingQueue<PlayerEvent>()
    private val server = GameServer("<html>player</html>".toByteArray(), "katex()".toByteArray()) { events.put(it) }
    private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
    private val base get() = "http://127.0.0.1:${server.port}"

    @After
    fun tearDown() = server.stop()

    private fun get(path: String) = http.newCall(Request.Builder().url(base + path).build()).execute()

    private fun post(path: String, body: String) =
        http.newCall(Request.Builder().url(base + path).post(body.toRequestBody("text/plain".toMediaType())).build()).execute()

    @Test
    fun servesThePagePassesEventsAndStreamsTheState() {
        assertTrue(server.port in GameServer.PORTS || server.port > 0)
        get("/").use { assertEquals("<html>player</html>", it.body.string()) }
        get("/katex.js").use { assertTrue(it.header("Content-Type")!!.startsWith("text/javascript")) }
        get("/nope").use { assertEquals(404, it.code) }

        val id = post("/api/join", """{"id":null,"name":"Aoife"}""").use { Regex("[0-9a-f]{16}").find(it.body.string())!!.value }
        assertEquals(PlayerEvent.Join(id, "Aoife"), events.poll(5, TimeUnit.SECONDS))
        post("/api/join", """{"id":"$id","name":"Aoife B"}""").close()
        assertEquals(PlayerEvent.Join(id, "Aoife B"), events.poll(5, TimeUnit.SECONDS))

        server.broadcast("""{"phase":"lobby"}""")
        val stream = get("/api/events?id=$id")
        assertEquals("text/event-stream", stream.header("Content-Type"))
        val source = stream.body.source()
        assertEquals("""data: {"phase":"lobby"}""", generateSequence { source.readUtf8Line() }.first { it.startsWith("data:") })
        server.broadcast("{\"phase\":\n\"question\"}")
        assertEquals("""data: {"phase": "question"}""", generateSequence { source.readUtf8Line() }.first { it.startsWith("data:") })
        stream.close()

        post("/api/answer", """{"id":"$id","q":0,"choice":2}""").use { assertEquals(204, it.code) }
        assertEquals(PlayerEvent.Answer(id, 0, 2), events.poll(5, TimeUnit.SECONDS))
        post("/api/control", """{"id":"$id","action":"transfer","to":"0123456789abcdef"}""").use { assertEquals(204, it.code) }
        assertEquals(PlayerEvent.Control(id, "transfer", "0123456789abcdef"), events.poll(5, TimeUnit.SECONDS))
        post("/api/control", """{"id":"$id","action":"duration","durationMs":20000}""").close()
        assertEquals(PlayerEvent.Control(id, "duration", "20000"), events.poll(5, TimeUnit.SECONDS))
        post("/api/control", """{"id":"$id","action":"start"}""").close()
        assertEquals(PlayerEvent.Control(id, "start", null), events.poll(5, TimeUnit.SECONDS))
        post("/api/answer", """{"id":"not-an-id","q":0,"choice":2}""").close()
        post("/api/join", "{}").use { assertEquals(400, it.code) }
        assertNull(events.poll(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun aSecondServerTakesAnotherPort() {
        val other = GameServer(ByteArray(0), ByteArray(0)) {}
        try {
            assertTrue(other.port != server.port)
        } finally {
            other.stop()
        }
    }
}
