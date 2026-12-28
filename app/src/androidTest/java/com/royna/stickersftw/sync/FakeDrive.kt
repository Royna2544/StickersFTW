package com.royna.stickersftw.sync

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okio.Buffer
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8

/** Enough of the Drive API, over real HTTP, for several devices to share. */
class FakeDrive : AutoCloseable {
    class Stored(val id: String, val name: String, val content: ByteString, val createdAtMillis: Long)

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val stored = linkedMapOf<String, Stored>()
    private var nextId = 1

    var now = 1_800_000_000_000L
    var requests = 0
        private set

    /** Every request from this one on fails, as when a connection is lost. */
    var failFrom = Int.MAX_VALUE

    /** This upload is stored, but the answer never arrives. */
    var loseAnswerTo = -1
    var isFull = false

    /** Files of this name cannot be deleted for now. */
    var refuseToDelete: String? = null

    /** Runs before a request whose kind matches is handled. */
    var before: ((kind: String) -> Unit)? = null

    val files: List<Stored> get() = synchronized(stored) { stored.values.toList() }
    val blobs: List<Stored> get() = files.filter { it.name.startsWith("blob-") }
    fun records(key: String): List<PackManifest> =
        files.filter { it.name.startsWith("pack.$key.") }.mapNotNull { PackManifest.decode(it.content.utf8()) }

    fun clear() = synchronized(stored) { stored.clear() }
    fun remove(file: Stored) = synchronized(stored) { stored.remove(file.id) }
    fun countRequests(from: Int = 0) { requests = from }

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = answer(request)
        }
        server.start()
    }

    override fun close() = server.close()

    fun store(): CloudStore = DriveCloudStore(
        tokens = object : AccessTokens {
            override suspend fun get() = "token"
            override suspend fun invalidate(token: String) = Unit
        },
        client = client,
        baseUrl = server.url("/"),
        retryDelayMillis = 1,
    )

    private fun answer(request: RecordedRequest): MockResponse {
        val number = requests++
        if (number >= failFrom) return respond(500)
        val path = request.url.encodedPath
        val kind = "${request.method} ${path.substringBefore("/v3")}"
        before?.let { hook ->
            before = null
            hook(kind)
            if (before == null) before = hook
        }
        val id = request.url.pathSegments.last()
        return when {
            path == "/drive/v3/about" ->
                respond(200, """{"user":{"emailAddress":"me@example.com","permissionId":"7"}}""")
            request.method == "GET" && path == "/drive/v3/files" -> list(request)
            request.method == "GET" -> synchronized(stored) { stored[id] }
                ?.let { MockResponse.Builder().body(Buffer().write(it.content)).build() } ?: respond(404)
            request.method == "DELETE" && refuseToDelete != null &&
                files.any { it.id == id && it.name == refuseToDelete } -> respond(500)
            request.method == "DELETE" -> respond(if (synchronized(stored) { stored.remove(id) } != null) 204 else 404)
            request.method == "POST" -> {
                if (isFull) {
                    respond(403, """{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}""")
                } else {
                    val answer = upload(request)
                    if (number == loseAnswerTo) respond(500) else answer
                }
            }
            else -> respond(400)
        }
    }

    private fun list(request: RecordedRequest): MockResponse {
        check(request.url.queryParameter("spaces") == "appDataFolder")
        // Two to a page, so that paging is always exercised.
        val start = request.url.queryParameter("pageToken")?.toInt() ?: 0
        val all = files
        val page = JsonObject().apply {
            add("files", JsonArray().apply { all.drop(start).take(PAGE).forEach { add(describe(it)) } })
            if (start + PAGE < all.size) addProperty("nextPageToken", "${start + PAGE}")
        }
        val date = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).utc().format(Date(now))
        return MockResponse.Builder().addHeader("Date", date).body(page.toString()).build()
    }

    private fun upload(request: RecordedRequest): MockResponse {
        val boundary = checkNotNull(request.headers["Content-Type"]).substringAfter("boundary=").trim('"')
        val body = checkNotNull(request.body)
        val delimiter = "\r\n--$boundary".encodeUtf8()
        val blankLine = "\r\n\r\n".encodeUtf8()
        val metadataStart = body.indexOf(blankLine) + blankLine.size
        val metadataEnd = body.indexOf(delimiter, metadataStart)
        val contentStart = body.indexOf(blankLine, metadataEnd) + blankLine.size
        val contentEnd = body.indexOf(delimiter, contentStart)
        val metadata = JsonParser.parseString(body.substring(metadataStart, metadataEnd).utf8()).asJsonObject
        check(metadata.getAsJsonArray("parents").single().asString == "appDataFolder")
        val file = Stored("f${nextId++}", metadata["name"].asString, body.substring(contentStart, contentEnd), ++now)
        synchronized(stored) { stored[file.id] = file }
        return respond(200, describe(file).toString())
    }

    private fun describe(file: Stored) = JsonObject().apply {
        addProperty("id", file.id)
        addProperty("name", file.name)
        addProperty("size", file.content.size.toString())
        addProperty(
            "createdTime",
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).utc().format(Date(file.createdAtMillis)),
        )
    }

    private fun respond(code: Int, body: String = "") = MockResponse.Builder().code(code).body(body).build()
    private fun SimpleDateFormat.utc() = apply { timeZone = TimeZone.getTimeZone("UTC") }

    private companion object {
        const val PAGE = 2
    }
}
