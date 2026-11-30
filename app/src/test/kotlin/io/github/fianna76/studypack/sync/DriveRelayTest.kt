package io.github.fianna76.studypack.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.util.Base64

/** The relay client against a local server that answers like Apps Script (captured response shapes). */
class DriveRelayTest {

    private val server = MockWebServer()

    @Before
    fun setUp() = server.start()

    @After
    fun tearDown() = server.close()

    private fun relay() = DriveRelay(server.url("/exec").toString(), "test-token")

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()

    /** Google's answer to every POST: a 302 to script.googleusercontent.com, here a second path. */
    private fun redirect() = MockResponse.Builder().code(302).addHeader("Location", server.url("/echo?user_content_key=abc").toString()).build()

    @Test
    fun followsTheRedirectAsAGetAndReadsTheJson() {
        server.enqueue(redirect())
        server.enqueue(json("""{"ok":true,"root":"StudyPack Sync","now":1764500000000}"""))

        assertEquals("StudyPack Sync", relay().ping())

        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("/exec", post.url.encodedPath)
        assertTrue(post.headers["Content-Type"]!!.startsWith("application/json"))
        val body = Json.parseToJsonElement(post.body!!.utf8()).jsonObject
        assertEquals("test-token", body["token"]!!.jsonPrimitive.content)
        assertEquals("ping", body["action"]!!.jsonPrimitive.content)
        // The token travels in the body only.
        assertTrue("test-token" !in post.url.toString())

        val follow = server.takeRequest()
        assertEquals("GET", follow.method)
        assertEquals("/echo", follow.url.encodedPath)
    }

    @Test
    fun parsesAFileList() {
        server.enqueue(
            json(
                """{"ok":true,"files":[
                  {"id":"1AbC","name":"EE4104-test4.studypack.json","mimeType":"application/json","size":284113,"modified":1764490000000},
                  {"id":"2DeF","name":"EE4104-overview.pdf","mimeType":"application/pdf","size":1048576,"modified":1764490000001}]}""",
            ),
        )
        val files = relay().list("packs")
        assertEquals(
            listOf(
                RemoteFile("1AbC", "EE4104-test4.studypack.json", "application/json", 284113, 1764490000000),
                RemoteFile("2DeF", "EE4104-overview.pdf", "application/pdf", 1048576, 1764490000001),
            ),
            files,
        )
        val body = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertEquals("list", body["action"]!!.jsonPrimitive.content)
        assertEquals("packs", body["path"]!!.jsonPrimitive.content)
    }

    @Test
    fun anEmptyOrMissingFolderListsNothing() {
        server.enqueue(json("""{"ok":true,"files":[]}"""))
        assertEquals(emptyList<RemoteFile>(), relay().list("packs"))
    }

    @Test
    fun decodesADownloadedFile() {
        val bytes = ByteArray(3000) { (it * 7).toByte() }
        // Apps Script's base64Encode, standard alphabet with padding.
        val b64 = Base64.getEncoder().encodeToString(bytes)
        server.enqueue(json("""{"ok":true,"id":"1AbC","name":"x.pdf","mimeType":"application/pdf","modified":1,"dataB64":"$b64"}"""))
        assertArrayEquals(bytes, relay().get("1AbC"))
    }

    @Test
    fun uploadsWithPathNameAndBase64() {
        server.enqueue(json("""{"ok":true,"id":"1XyZ","modified":1764500000000}"""))
        relay().put("devices/pixel-8", "progress.json", "application/json", "{\"a\":1}".toByteArray())
        val body = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject
        assertEquals("put", body["action"]!!.jsonPrimitive.content)
        assertEquals("devices/pixel-8", body["path"]!!.jsonPrimitive.content)
        assertEquals("progress.json", body["name"]!!.jsonPrimitive.content)
        assertEquals("application/json", body["mimeType"]!!.jsonPrimitive.content)
        assertEquals("{\"a\":1}", String(Base64.getDecoder().decode(body["dataB64"]!!.jsonPrimitive.content)))
    }

    @Test
    fun relayErrorsBecomeTypedExceptions() {
        server.enqueue(json("""{"ok":false,"error":"unauthorised"}"""))
        server.enqueue(json("""{"ok":false,"error":"too_large"}"""))
        server.enqueue(json("""{"ok":false,"error":"bad_path"}"""))
        server.enqueue(json("""{"ok":false,"error":"Service invoked too many times for one day: driveapp."}"""))

        val unauthorised = expect<RelayException> { relay().ping() }
        assertTrue(unauthorised.isUnauthorised)
        assertTrue(expect<RelayException> { relay().get("big") }.isFileProblem)
        assertTrue(expect<RelayException> { relay().list("../x") }.isClientBug)
        val quota = expect<RelayException> { relay().list("packs") }
        assertTrue(!quota.isUnauthorised && !quota.isFileProblem && !quota.isClientBug)
    }

    @Test
    fun anHtmlPageIsAConfigurationError() {
        // What a /dev URL or a deployment not shared with "Anyone" returns.
        server.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/html").body("<!DOCTYPE html><html>Sign in</html>").build())
        expect<RelayConfigException> { relay().ping() }
    }

    @Test
    fun anHttpErrorIsAnIoException() {
        server.enqueue(MockResponse.Builder().code(500).body("oops").build())
        val e = expect<IOException> { relay().ping() }
        assertTrue(e !is RelayException && e !is RelayConfigException)
    }

    private inline fun <reified T : Throwable> expect(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            if (e is T) return e
            throw e
        }
        fail("Expected ${T::class.simpleName}")
        throw AssertionError()
    }
}
