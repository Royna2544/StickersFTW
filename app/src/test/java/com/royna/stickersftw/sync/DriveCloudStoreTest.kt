package com.royna.stickersftw.sync

import com.google.gson.JsonParser
import java.io.File
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DriveCloudStoreTest {
    private val server = MockWebServer()
    private val refused = mutableListOf<String>()
    private var tokenNumber = 1
    private val tokens = object : AccessTokens {
        override suspend fun get() = "token-$tokenNumber"
        override suspend fun invalidate(token: String) {
            refused += token
            tokenNumber++
        }
    }
    private val file = CloudFile("id-1", "blob-x", 0, 3)
    private lateinit var drive: DriveCloudStore

    @Before
    fun start() {
        server.start()
        drive = DriveCloudStore(tokens, OkHttpClient(), server.url("/"), retryDelayMillis = 1)
    }

    @After
    fun stop() = server.close()

    private fun answer(code: Int, body: String = "") =
        server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private fun error(reason: String) = """{"error":{"errors":[{"reason":"$reason"}],"code":403}}"""

    @Test
    fun listsEveryPageOfTheHiddenFolderOnly() = runBlocking {
        server.enqueue(
            MockResponse.Builder().addHeader("Date", "Sat, 26 Dec 2026 10:00:00 GMT").body(
                """{"nextPageToken":"p2","files":[{"id":"1","name":"a","createdTime":"2026-12-26T09:59:58.123Z","size":"5"}]}""",
            ).build(),
        )
        answer(200, """{"files":[{"id":"2","name":"b","createdTime":"2026-12-26T09:59:59Z"}]}""")
        val listing = drive.list()
        assertEquals(listOf("a", "b"), listing.files.map { it.name })
        assertEquals(1_798_279_198_123, listing.files[0].createdAtMillis)
        assertEquals(1_798_279_199_000, listing.files[1].createdAtMillis)
        val first = server.takeRequest()
        assertEquals("appDataFolder", first.url.queryParameter("spaces"))
        assertEquals("Bearer token-1", first.headers["Authorization"])
        assertEquals("p2", server.takeRequest().url.queryParameter("pageToken"))
    }

    @Test
    fun uploadsIntoTheHiddenFolder() = runBlocking {
        answer(200, """{"id":"9","name":"blob-x","createdTime":"2026-12-26T09:59:58.000Z","size":"3"}""")
        assertEquals("9", drive.upload("blob-x", byteArrayOf(1, 2, 3), "application/octet-stream").id)
        val request = server.takeRequest()
        assertEquals("/upload/drive/v3/files", request.url.encodedPath)
        assertTrue(request.headers["Content-Type"]!!.startsWith("multipart/related"))
        val body = request.body!!.utf8()
        val metadata = JsonParser.parseString(body.substring(body.indexOf('{'), body.indexOf('}') + 1)).asJsonObject
        assertEquals("appDataFolder", metadata.getAsJsonArray("parents").single().asString)
    }

    @Test
    fun downloadsBytesAsTheyAre() = runBlocking {
        val bytes = ByteArray(70_000) { it.toByte() }
        server.enqueue(MockResponse.Builder().body(okio.Buffer().write(bytes)).build())
        val target = File.createTempFile("drive", null)
        drive.download(file, target)
        assertArrayEquals(bytes, target.readBytes())
        target.delete()
        assertEquals("media", server.takeRequest().url.queryParameter("alt"))
    }

    @Test
    fun replacesARefusedTokenOnce() = runBlocking {
        answer(401)
        answer(200, "hello")
        assertEquals("hello", drive.readText(file))
        assertEquals(listOf("token-1"), refused)
        server.takeRequest()
        assertEquals("Bearer token-2", server.takeRequest().headers["Authorization"])

        answer(401)
        answer(401)
        assertThrows(CloudException.SignInNeeded::class.java) { runBlocking { drive.readText(file) } }
        Unit
    }

    @Test
    fun triesAgainWhenDriveIsBusyOrTheConnectionDrops() = runBlocking {
        answer(429)
        answer(403, error("userRateLimitExceeded"))
        answer(503)
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.ShutdownConnection).build())
        answer(200, "at last")
        assertEquals("at last", drive.readText(file))
    }

    @Test
    fun saysWhyItCannotContinue() {
        fun <T : Throwable> expect(type: Class<T>, code: Int, body: String = "") {
            answer(code, body)
            assertThrows(type) { runBlocking { drive.readText(file) } }
        }
        expect(CloudException.StorageFull::class.java, 403, error("storageQuotaExceeded"))
        expect(CloudException.NotConfigured::class.java, 403, error("accessNotConfigured"))
        expect(CloudException.SignInNeeded::class.java, 403, error("insufficientPermissions"))
        expect(CloudException.Missing::class.java, 404)
        repeat(4) { answer(500) }
        expect(CloudException.Unavailable::class.java, 500)
        answer(200, "<html>sign in to this Wi-Fi</html>")
        assertThrows(CloudException.Unavailable::class.java) { runBlocking { drive.list() } }
    }

    @Test
    fun deletingSomethingAlreadyGoneIsFine() = runBlocking {
        answer(404)
        drive.delete(file)
        answer(204)
        drive.delete(file)
    }
}
