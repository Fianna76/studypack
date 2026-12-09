package io.github.fianna76.studypack.game

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A player's join or answer, passed to the host. */
sealed interface PlayerEvent {
    data class Join(val id: String, val name: String) : PlayerEvent

    data class Answer(val id: String, val question: Int, val choice: Int) : PlayerEvent

    /** From the host player's phone: start, reveal, next, end, transfer ([arg] = new host's ID), duration ([arg] = ms). */
    data class Control(val id: String, val action: String, val arg: String?) : PlayerEvent
}

/**
 * The group game's network side, as in the desktop app (desktop/src-tauri/src/game.rs): a small HTTP server on the
 * local network that serves the player page, passes joins and answers to the host, and pushes the game's public state
 * to every player as Server-Sent Events. Protocol: docs/GROUP_GAME.md. Plain sockets, one thread per connection.
 */
class GameServer(
    private val page: ByteArray,
    private val katex: ByteArray,
    private val onEvent: (PlayerEvent) -> Unit,
) {
    private val server: ServerSocket = PORTS.firstNotNullOfOrNull { port ->
        runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) } }.getOrNull()
    } ?: ServerSocket(0)
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "game-server").apply { isDaemon = true } }
    /** All writes to players go through this one thread: callers (the UI thread) never touch the network. */
    private val sender = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "game-sender").apply { isDaemon = true } }
    private val clients = CopyOnWriteArrayList<OutputStream>()
    private val stopped = AtomicBoolean(false)

    @Volatile
    private var last: String = ""

    val port: Int get() = server.localPort

    init {
        pool.execute {
            while (!stopped.get()) {
                val socket = try {
                    server.accept()
                } catch (e: IOException) {
                    break
                }
                pool.execute { runCatching { handle(socket) }.onFailure { runCatching { socket.close() } } }
            }
        }
        // Keeps idle event streams alive through routers, and drops players who left.
        sender.scheduleWithFixedDelay({ sendAll(": ping\n\n") }, 15, 15, TimeUnit.SECONDS)
    }

    /** Sends the game's public state to every player, and keeps it for players who connect later. */
    fun broadcast(state: String) {
        val line = state.replace('\n', ' ')
        // `last` and `clients` change only on the sender thread, so a player who connects mid-broadcast gets each state once.
        if (!stopped.get()) sender.execute {
            last = line
            sendAll("data: $line\n\n")
        }
    }

    fun stop() {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { server.close() }
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        sender.shutdownNow()
        pool.shutdownNow()
    }

    private fun sendAll(text: String) {
        val bytes = text.toByteArray()
        for (c in clients) {
            try {
                c.write(bytes)
                c.flush()
            } catch (e: IOException) {
                clients.remove(c)
                runCatching { c.close() }
            }
        }
    }

    private class Request(val method: String, val path: String, val body: String)

    private fun readLine(input: InputStream, limit: Int): String? {
        val out = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.isEmpty()) null else out.toString()
            if (b == '\n'.code) return out.toString().trimEnd('\r')
            out.append(b.toChar())
            if (out.length > limit) throw IOException("line too long")
        }
    }

    private fun read(socket: Socket): Request? {
        socket.soTimeout = 10_000
        val input = BufferedInputStream(socket.getInputStream())
        val requestLine = readLine(input, MAX_HEADER) ?: return null
        val parts = requestLine.split(' ')
        var length = 0
        var headerBytes = requestLine.length
        while (true) {
            val line = readLine(input, MAX_HEADER) ?: break
            headerBytes += line.length
            if (headerBytes > MAX_HEADER) throw IOException("headers too large")
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && line.substring(0, colon).trim().equals("content-length", ignoreCase = true)) {
                length = line.substring(colon + 1).trim().toIntOrNull() ?: 0
            }
        }
        if (length > MAX_BODY) throw IOException("body too large")
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) break
            read += n
        }
        return Request(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "/" }.substringBefore('?'), String(body, 0, read, Charsets.UTF_8))
    }

    private fun respond(socket: Socket, status: String, type: String, body: ByteArray) {
        socket.getOutputStream().use { out ->
            out.write("HTTP/1.1 $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n".toByteArray())
            out.write(body)
            out.flush()
        }
    }

    private fun handle(socket: Socket) {
        val req = read(socket) ?: return socket.close()
        when {
            req.method == "GET" && (req.path == "/" || req.path == "/index.html") -> respond(socket, "200 OK", "text/html; charset=utf-8", page)
            req.method == "GET" && req.path == "/katex.js" -> respond(socket, "200 OK", "text/javascript; charset=utf-8", katex)
            req.method == "GET" && req.path == "/api/events" -> {
                socket.soTimeout = 0
                val out = socket.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\nConnection: keep-alive\r\n\r\n".toByteArray())
                out.flush()
                sender.execute {
                    try {
                        last.takeIf { it.isNotEmpty() }?.let { out.write("data: $it\n\n".toByteArray()) }
                        out.flush()
                        clients += out
                    } catch (e: IOException) {
                        runCatching { out.close() }
                    }
                }
            }
            req.method == "POST" && req.path == "/api/join" -> {
                val body = parse(req.body)
                val name = body?.get("name")?.jsonPrimitive?.contentOrNull
                if (name == null) return respond(socket, "400 Bad Request", "text/plain", "name missing".toByteArray())
                val id = body["id"]?.jsonPrimitive?.contentOrNull?.takeIf(::validId) ?: newId()
                onEvent(PlayerEvent.Join(id, name))
                respond(socket, "200 OK", "application/json", """{"id":"$id"}""".toByteArray())
            }
            req.method == "POST" && req.path == "/api/answer" -> {
                val body = parse(req.body)
                val id = body?.get("id")?.jsonPrimitive?.contentOrNull
                val q = body?.get("q")?.jsonPrimitive?.intOrNull
                val choice = body?.get("choice")?.jsonPrimitive?.intOrNull
                if (id != null && validId(id) && q != null && choice != null) onEvent(PlayerEvent.Answer(id, q, choice))
                respond(socket, "204 No Content", "text/plain", ByteArray(0))
            }
            req.method == "POST" && req.path == "/api/control" -> {
                val body = parse(req.body)
                val id = body?.get("id")?.jsonPrimitive?.contentOrNull
                val action = body?.get("action")?.jsonPrimitive?.contentOrNull
                val arg = (body?.get("to") ?: body?.get("durationMs"))?.jsonPrimitive?.contentOrNull
                if (id != null && validId(id) && action != null && action.length <= 16) onEvent(PlayerEvent.Control(id, action, arg))
                respond(socket, "204 No Content", "text/plain", ByteArray(0))
            }
            else -> respond(socket, "404 Not Found", "text/plain", "not found".toByteArray())
        }
    }

    private fun parse(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    companion object {
        /** Ports tried in order (the same as the desktop app's), then any free one. */
        val PORTS = 8765..8775
        private const val MAX_HEADER = 8 * 1024
        private const val MAX_BODY = 4 * 1024
        private val random = SecureRandom()

        fun newId(): String = (1..8).joinToString("") { "%02x".format(random.nextInt(256)) }

        fun validId(id: String) = id.length == 16 && id.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

        /**
         * This device's IPv4 addresses on its local networks, Wi-Fi and hotspot first, mobile data and virtual
         * interfaces last (for the join address and QR code).
         */
        fun localAddresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { nic -> nic.inetAddresses.toList().filterIsInstance<Inet4Address>().map { nic.name to it } }
                .filter { (_, ip) -> !ip.isLoopbackAddress && !ip.isLinkLocalAddress }
                .sortedBy { (name, ip) ->
                    val n = name.lowercase()
                    when {
                        n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("swlan") || n.startsWith("eth") -> if (ip.isSiteLocalAddress) 0 else 1
                        n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("dummy") -> 3
                        else -> if (ip.isSiteLocalAddress) 1 else 2
                    }
                }
                .map { (_, ip) -> ip.hostAddress ?: "" }
                .filter { it.isNotEmpty() }
                .distinct()
        }.getOrDefault(emptyList())
    }
}
