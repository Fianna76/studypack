package io.github.fianna76.studypack.game

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * An online room on the StudyPack relay (relay/ in the repository), as in the desktop app (desktop/src/game/relay.ts):
 * the host keeps a WebSocket to `<relay>/room/<CODE>/host?secret=<S>`, sends the game's state and receives player
 * events; players open `<relay>/r/<CODE>` in any browser, on any network. This is what makes games work on eduroam
 * and other networks that stop devices reaching each other. Reconnects by itself with backoff and re-sends the state.
 */
class RelayConnection(
    relay: String,
    private val onEvent: (PlayerEvent) -> Unit,
    private val onStatus: (Status) -> Unit,
    val code: String = newRoomCode(),
    private val secret: String = newSecret(),
    private val http: OkHttpClient = defaultClient,
) {
    enum class Status { CONNECTING, ONLINE, OFFLINE }

    /** What players open (also in the QR code). */
    val url = "$relay/r/$code"
    private val socketUrl = "${relay.replaceFirst("http", "ws")}/room/$code/host?secret=$secret"
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "game-relay").apply { isDaemon = true } }
    private val stopped = AtomicBoolean(false)

    @Volatile
    private var socket: WebSocket? = null

    @Volatile
    private var last: String? = null

    @Volatile
    private var opened = false
    private var attempt = 0

    fun start() {
        onStatus(Status.CONNECTING)
        connect()
        scheduler.scheduleWithFixedDelay({ socket?.send("""{"type":"ping"}""") }, 20, 20, TimeUnit.SECONDS)
    }

    private fun connect() {
        if (stopped.get()) return
        socket = http.newWebSocket(
            Request.Builder().url(socketUrl).build(),
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened = true
                    attempt = 0
                    onStatus(Status.ONLINE)
                    last?.let(webSocket::send)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    when (text) {
                        """{"type":"pong"}""" -> Unit
                        """{"type":"resend"}""" -> last?.let(webSocket::send)
                        else -> parse(text)?.let(onEvent)
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry(webSocket)

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = retry(webSocket)
            },
        )
    }

    private fun retry(from: WebSocket) {
        if (stopped.get() || from !== socket) return
        onStatus(if (opened) Status.CONNECTING else Status.OFFLINE)
        val delay = minOf(30_000L, 1000L shl minOf(attempt++, 5))
        runCatching { scheduler.schedule({ connect() }, delay, TimeUnit.MILLISECONDS) }
    }

    /** Sends the game's state to the relay (and keeps it to send again after a reconnect). */
    fun broadcast(state: String) {
        val message = """{"type":"state","state":$state}"""
        last = message
        socket?.send(message)
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        socket?.close(1000, "game over")
        scheduler.shutdownNow()
    }

    companion object {
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        private val random = SecureRandom()

        private val defaultClient by lazy { OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build() }

        /** A room code people can read out and type: 5 letters and digits, no 0/O or 1/I. */
        fun newRoomCode(): String = (1..5).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")

        fun newSecret(): String = (1..16).joinToString("") { "%02x".format(random.nextInt(256)) }

        /** "studypack-relay.x.workers.dev/" → "https://studypack-relay.x.workers.dev"; `null` if not a web address. */
        fun normalize(raw: String): String? {
            val t = raw.trim().trimEnd('/')
            if (t.isEmpty()) return null
            val withScheme = if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(t)) t else "https://$t"
            return runCatching {
                val uri = java.net.URI(withScheme)
                val host = uri.host ?: return null
                "${uri.scheme.lowercase()}://$host${if (uri.port > 0) ":${uri.port}" else ""}"
            }.getOrNull()
        }

        /** The relay passes on the same events as the local server. */
        fun parse(text: String): PlayerEvent? {
            val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
            val id = o["id"]?.jsonPrimitive?.contentOrNull?.takeIf(GameServer::validId) ?: return null
            return when (o["type"]?.jsonPrimitive?.contentOrNull) {
                "join" -> o["name"]?.jsonPrimitive?.contentOrNull?.let { PlayerEvent.Join(id, it) }
                "answer" -> {
                    val q = o["q"]?.jsonPrimitive?.intOrNull
                    val choice = o["choice"]?.jsonPrimitive?.intOrNull
                    if (q != null && choice != null) PlayerEvent.Answer(id, q, choice) else null
                }
                "control" -> o["action"]?.jsonPrimitive?.contentOrNull?.let { action ->
                    PlayerEvent.Control(id, action, (o["to"] ?: o["durationMs"])?.jsonPrimitive?.contentOrNull)
                }
                else -> null
            }
        }
    }
}
