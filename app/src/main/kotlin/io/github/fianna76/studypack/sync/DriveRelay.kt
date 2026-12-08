package io.github.fianna76.studypack.sync

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/** A file directly inside a folder of the sync folder. */
data class RemoteFile(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    /** Last modified, epoch milliseconds. */
    val modified: Long,
)

/** The relay answered `ok: false`; [code] is its `error` string (see the codes below). */
class RelayException(val code: String) : IOException("Relay error: $code") {
    /** The token is missing or was revoked: retrying cannot help. */
    val isUnauthorised get() = code == UNAUTHORISED

    /** This one file cannot be fetched; skip it and carry on. */
    val isFileProblem get() = code == TOO_LARGE || code == OUTSIDE_SYNC_FOLDER

    /** The request itself was wrong: a bug in the app, not worth retrying. */
    val isClientBug get() = code in CLIENT_BUGS

    companion object {
        const val UNAUTHORISED = "unauthorised"
        const val TOO_LARGE = "too_large"
        const val OUTSIDE_SYNC_FOLDER = "outside_sync_folder"
        val CLIENT_BUGS = setOf("bad_json", "unknown_action", "missing_id", "bad_name", "bad_path", "writes_only_allowed_under_devices", "use_post")
    }
}

/** The URL answered, but not with the relay's JSON: wrong URL, a `/dev` URL, or the wrong access setting. */
class RelayConfigException(message: String) : IOException(message)

/** What sync needs from the Drive folder. [DriveRelay] is the real one; tests use a fake. */
interface SyncRemote {
    /** Returns the sync folder's name. */
    fun ping(): String

    /** Files directly inside [path] (relative to the sync folder); empty if it does not exist. */
    fun list(path: String): List<RemoteFile>

    fun get(id: String): ByteArray

    /** Writes [name] into [path], which must be under `devices/`. */
    fun put(path: String, name: String, mimeType: String, bytes: ByteArray)
}

/**
 * Talks to the Apps Script relay that reads and writes the Drive folder for the app (see
 * docs/DRIVE_SYNC.md). Every call is a POST of JSON with the token in the body; Google answers
 * with a 302 to script.googleusercontent.com, which OkHttp follows as a GET.
 *
 * Never logs the URL, the token or file contents.
 */
class DriveRelay(
    private val url: String,
    private val token: String,
    private val http: OkHttpClient = defaultClient,
) : SyncRemote {

    private fun call(body: Map<String, JsonElement>): JsonObject {
        // The app allows plain HTTP for group games on the local network; the token only ever goes over HTTPS (or to
        // this device itself, as in the tests).
        val parsed = url.toHttpUrlOrNull() ?: throw RelayConfigException("The relay URL isn't a web address")
        if (!parsed.isHttps && parsed.host != "localhost" && parsed.host != "127.0.0.1") {
            throw RelayConfigException("The relay URL must start with https://")
        }
        val payload = JsonObject(body + ("token" to JsonPrimitive(token))).toString()
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON))
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val json = try {
                Json.parseToJsonElement(text) as? JsonObject
            } catch (e: SerializationException) {
                null
            } ?: throw RelayConfigException("The relay did not answer with JSON")
            if (json.bool("ok") != true) throw RelayException(json.string("error") ?: "unknown")
            return json
        }
    }

    override fun ping(): String = call(mapOf("action" to JsonPrimitive("ping"))).string("root") ?: ""

    override fun list(path: String): List<RemoteFile> {
        val files = call(mapOf("action" to JsonPrimitive("list"), "path" to JsonPrimitive(path)))["files"] as? JsonArray
            ?: throw IOException("The relay's file list was missing")
        return files.mapNotNull { element ->
            val file = element as? JsonObject ?: return@mapNotNull null
            RemoteFile(
                id = file.string("id") ?: return@mapNotNull null,
                name = file.string("name") ?: return@mapNotNull null,
                mimeType = file.string("mimeType").orEmpty(),
                size = file.long("size") ?: 0L,
                modified = file.long("modified") ?: 0L,
            )
        }
    }

    override fun get(id: String): ByteArray {
        val data = call(mapOf("action" to JsonPrimitive("get"), "id" to JsonPrimitive(id))).string("dataB64")
            ?: throw IOException("The relay sent no file data")
        return try {
            Base64.getMimeDecoder().decode(data)
        } catch (e: IllegalArgumentException) {
            throw IOException("The relay sent damaged file data")
        }
    }

    override fun put(path: String, name: String, mimeType: String, bytes: ByteArray) {
        call(
            mapOf(
                "action" to JsonPrimitive("put"),
                "path" to JsonPrimitive(path),
                "name" to JsonPrimitive(name),
                "mimeType" to JsonPrimitive(mimeType),
                "dataB64" to JsonPrimitive(Base64.getEncoder().encodeToString(bytes)),
            ),
        )
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() }

    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

    companion object {
        private val JSON = "application/json".toMediaType()

        /** Redirects are followed by default (the relay always answers with one). */
        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .callTimeout(120, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .build()
        }
    }
}
