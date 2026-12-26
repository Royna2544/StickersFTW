package com.royna.stickersftw.sync

import android.graphics.Color
import com.royna.stickersftw.network.TelegramBackendConfig
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okio.Buffer

/** The companion server with one sticker set, whose size can change. */
class FakeTelegram(val setName: String = "FakeCats", var count: Int = 4) : AutoCloseable {
    private val server = MockWebServer()
    var downloads = 0
        private set
    var isDown = false

    /** How long each sticker takes, to catch a download in the middle. */
    @Volatile
    var delayMillis = 0L

    val backend: TelegramBackendConfig get() = TelegramBackendConfig.ServerUrl(server.url("/").toString())

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
    }

    override fun close() = server.close()

    private fun answer(request: RecordedRequest): MockResponse {
        val path = request.url.pathSegments.filter { it.isNotEmpty() }
        if (isDown) return MockResponse.Builder().code(400).body("""{"error_code":400,"description":"down"}""").build()
        return when {
            path == listOf("v1", "bot") -> json("""{"username":"fake_bot"}""")
            path == listOf("v1", "set", setName) -> json(
                (0 until count).joinToString(",", """{"name":"$setName","title":"Fake Cats","stickers":[""", "]}") {
                    """{"id":"file-$it","stableId":"stable-$it","width":512,"height":512,"size":100,"emoji":"🐈"}"""
                },
            )
            path.take(3) == listOf("v1", "set", setName) && path.size == 4 -> {
                downloads++
                Thread.sleep(delayMillis)
                val index = path[3].removePrefix("file-").toInt()
                MockResponse.Builder()
                    .addHeader("Content-Type", "image/webp")
                    .body(Buffer().write(TestDevice.webp(Color.rgb(60 * index, 90, 40), 512)))
                    .build()
            }
            else -> MockResponse.Builder().code(404).body("""{"error_code":404,"description":"not found"}""").build()
        }
    }

    private fun json(text: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(text).build()
}
