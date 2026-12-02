package io.github.fianna76.studypack.game

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** The app's side of an online room, against a stand-in for the relay (relay/src/index.ts). */
class RelayConnectionTest {

    private val server = MockWebServer()
    private val fromHost = LinkedBlockingQueue<String>()
    private val events = LinkedBlockingQueue<PlayerEvent>()
    private val statuses = LinkedBlockingQueue<RelayConnection.Status>()
    private val relaySide = LinkedBlockingQueue<WebSocket>()
    private val http = OkHttpClient()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() {
        relaySide.forEach { runCatching { it.close(1000, null) } }
        server.close()
        http.dispatcher.executorService.shutdown()
    }

    private fun relayAccepts() = server.enqueue(
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                relaySide.add(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                fromHost.add(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
        }).build(),
    )

    private fun connection() = RelayConnection(
        server.url("/").toString().trimEnd('/'),
        onEvent = { events.add(it) },
        onStatus = { statuses.add(it) },
        code = "K7P2Q",
        secret = "0123456789abcdef0123456789abcdef",
        http = http,
    )

    @Test
    fun hostsTheRoomAndPassesEventsBothWays() {
        relayAccepts()
        val relay = connection()
        assertTrue(relay.url.endsWith("/r/K7P2Q"))
        relay.broadcast("""{"phase":"lobby"}""")
        relay.start()
        assertEquals(RelayConnection.Status.CONNECTING, statuses.poll(5, TimeUnit.SECONDS))
        assertEquals(RelayConnection.Status.ONLINE, statuses.poll(5, TimeUnit.SECONDS))

        val request = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("/room/K7P2Q/host", request.url.encodedPath)
        assertEquals("0123456789abcdef0123456789abcdef", request.url.queryParameter("secret"))
        // The state set before connecting is sent as soon as the room opens.
        assertEquals("""{"type":"state","state":{"phase":"lobby"}}""", fromHost.poll(5, TimeUnit.SECONDS))

        val ws = relaySide.poll(5, TimeUnit.SECONDS)!!
        ws.send("""{"type":"join","id":"0123456789abcdef","name":"Aoife"}""")
        assertEquals(PlayerEvent.Join("0123456789abcdef", "Aoife"), events.poll(5, TimeUnit.SECONDS))
        // After the relay lost the state, it asks for it again.
        ws.send("""{"type":"resend"}""")
        assertEquals("""{"type":"state","state":{"phase":"lobby"}}""", fromHost.poll(5, TimeUnit.SECONDS))
        relay.broadcast("""{"phase":"question"}""")
        assertEquals("""{"type":"state","state":{"phase":"question"}}""", fromHost.poll(5, TimeUnit.SECONDS))
        relaySide.add(ws)
        relay.stop()
    }

    @Test
    fun reconnectsAfterTheConnectionDrops() {
        relayAccepts()
        relayAccepts()
        val relay = connection()
        relay.broadcast("""{"phase":"lobby"}""")
        relay.start()
        val first = relaySide.poll(5, TimeUnit.SECONDS)!!
        fromHost.poll(5, TimeUnit.SECONDS)
        first.close(1001, "going away")
        // Comes back by itself and sends the state again.
        relaySide.add(relaySide.poll(10, TimeUnit.SECONDS)!!)
        assertEquals("""{"type":"state","state":{"phase":"lobby"}}""", fromHost.poll(5, TimeUnit.SECONDS))
        relay.stop()
    }

    @Test
    fun parsesPlayerEvents() {
        assertEquals(PlayerEvent.Answer("0123456789abcdef", 2, 1), RelayConnection.parse("""{"type":"answer","id":"0123456789abcdef","q":2,"choice":1}"""))
        assertEquals(
            PlayerEvent.Control("0123456789abcdef", "host", "fedcba9876543210"),
            RelayConnection.parse("""{"type":"control","id":"0123456789abcdef","action":"host","to":"fedcba9876543210"}"""),
        )
        assertEquals(PlayerEvent.Control("0123456789abcdef", "duration", "20000"), RelayConnection.parse("""{"type":"control","id":"0123456789abcdef","action":"duration","durationMs":20000}"""))
        assertNull(RelayConnection.parse("""{"type":"join","id":"not an id","name":"x"}"""))
        assertNull(RelayConnection.parse("not json"))
    }

    @Test
    fun roomCodesAndAddresses() {
        repeat(50) { assertTrue(Regex("^[A-HJ-NP-Z2-9]{5}$").matches(RelayConnection.newRoomCode())) }
        assertTrue(Regex("^[0-9a-f]{32}$").matches(RelayConnection.newSecret()))
        assertEquals("https://studypack-relay.x.workers.dev", RelayConnection.normalize(" studypack-relay.x.workers.dev/ "))
        assertEquals("http://127.0.0.1:8787", RelayConnection.normalize("http://127.0.0.1:8787/"))
        assertNull(RelayConnection.normalize("  "))
    }
}
