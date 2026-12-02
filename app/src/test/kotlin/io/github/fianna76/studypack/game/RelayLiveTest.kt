package io.github.fianna76.studypack.game

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Against a real relay: `cd relay && npm run dev`, then RELAY_URL=http://127.0.0.1:8787 ./gradlew :app:testDebugUnitTest.
 * Skipped when RELAY_URL is not set.
 */
class RelayLiveTest {

    @Test
    fun aPlayerJoinsThroughTheRelay() {
        val relayUrl = System.getenv("RELAY_URL")
        assumeTrue("RELAY_URL not set", !relayUrl.isNullOrBlank())
        val events = LinkedBlockingQueue<PlayerEvent>()
        val online = LinkedBlockingQueue<RelayConnection.Status>()
        val relay = RelayConnection(RelayConnection.normalize(relayUrl!!)!!, onEvent = { events.add(it) }, onStatus = { online.add(it) })
        relay.broadcast("""{"v":2,"phase":"lobby","title":"Live test"}""")
        relay.start()
        while (online.poll(10, TimeUnit.SECONDS).also { requireNotNull(it) } != RelayConnection.Status.ONLINE) Unit

        val http = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()
        val page = http.newCall(Request.Builder().url(relay.url).build()).execute().use { it.body.string() }
        assertTrue(page.contains("<html", ignoreCase = true))
        val join = http.newCall(
            Request.Builder().url("${relay.url}/api/join").post("""{"name":"Aoife"}""".toRequestBody("application/json".toMediaType())).build(),
        ).execute().use { it.body.string() }
        val id = Regex("\"id\":\"([0-9a-f]{16})\"").find(join)!!.groupValues[1]
        assertEquals(PlayerEvent.Join(id, "Aoife"), events.poll(10, TimeUnit.SECONDS))
        http.newCall(Request.Builder().url("${relay.url}/api/events?id=$id").build()).execute().use { response ->
            val line = generateSequence { response.body.source().readUtf8Line() }.first { it.startsWith("data:") }
            assertTrue(line, line.contains("\"title\":\"Live test\""))
        }
        relay.stop()
    }
}
