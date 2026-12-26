package com.royna.stickersftw.sync

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.io.IOException
import java.util.Date
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Supplies Drive access tokens. */
interface AccessTokens {
    /** @throws CloudException.SignInNeeded when only the user can get one. */
    suspend fun get(): String

    /** Drops a token Drive has refused, so [get] fetches a new one. */
    suspend fun invalidate(token: String)
}

/** [CloudStore] over the Drive REST API.
 *
 * Every request names `appDataFolder`, a folder only this app can open. The
 * scope behind the token allows nothing else, so the user's own files are out
 * of reach whatever this class does. */
class DriveCloudStore(
    private val tokens: AccessTokens,
    private val client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://www.googleapis.com/".toHttpUrl(),
    private val retryDelayMillis: Long = 1_000,
) : CloudStore {
    override suspend fun account(): CloudAccount {
        val url = url("drive/v3/about").addQueryParameter("fields", "user(emailAddress,permissionId)").build()
        val user = json(send(Request.Builder().url(url)) { it.body.string() }).getAsJsonObject("user")
            ?: throw CloudException.Unavailable("Drive sent no account")
        val email = user.text("emailAddress").orEmpty()
        return CloudAccount(id = user.text("permissionId") ?: email, email = email)
    }

    override suspend fun list(): CloudListing {
        val files = mutableListOf<CloudFile>()
        var serverTime = 0L
        var pageToken: String? = null
        do {
            val url = url("drive/v3/files")
                .addQueryParameter("spaces", APP_FOLDER)
                .addQueryParameter("pageSize", "1000")
                .addQueryParameter("fields", "nextPageToken,files($FILE_FIELDS)")
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                .build()
            val page = json(
                send(Request.Builder().url(url)) { response ->
                    serverTime = response.headers.getDate("Date")?.time ?: Date().time
                    response.body.string()
                },
            )
            page.getAsJsonArray("files")?.forEach { files += it.asJsonObject.toCloudFile() }
            pageToken = page.text("nextPageToken")
        } while (pageToken != null)
        return CloudListing(files, serverTime)
    }

    override suspend fun readText(file: CloudFile): String =
        send(contentRequest(file), file.name) { it.body.string() }

    override suspend fun download(file: CloudFile, destination: File) {
        destination.parentFile?.mkdirs()
        send(contentRequest(file), file.name) { response ->
            destination.outputStream().use { response.body.byteStream().copyTo(it) }
        }
    }

    override suspend fun upload(name: String, content: ByteArray, mimeType: String): CloudFile {
        val metadata = JsonObject().apply {
            addProperty("name", name)
            add("parents", JsonArray().apply { add(APP_FOLDER) })
        }
        val url = url("upload/drive/v3/files")
            .addQueryParameter("uploadType", "multipart")
            .addQueryParameter("fields", FILE_FIELDS)
            .build()
        val body = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .addPart(content.toRequestBody(mimeType.toMediaType()))
            .build()
        return json(send(Request.Builder().url(url).post(body)) { it.body.string() }).toCloudFile()
    }

    override suspend fun delete(file: CloudFile) {
        try {
            send(Request.Builder().url(url("drive/v3/files/${file.id}").build()).delete(), file.name) { }
        } catch (_: CloudException.Missing) {
            // Another device got there first.
        }
    }

    private fun url(path: String): HttpUrl.Builder = baseUrl.newBuilder().addPathSegments(path)

    private fun contentRequest(file: CloudFile): Request.Builder =
        Request.Builder().url(url("drive/v3/files/${file.id}").addQueryParameter("alt", "media").build())

    /** Sends with a token, retrying what a retry can fix: one refused token,
     * and rate limits, server errors and dropped connections with growing
     * pauses. Anything else is the caller's to report. */
    private suspend fun <T> send(
        request: Request.Builder,
        fileName: String = "",
        read: (Response) -> T,
    ): T = withContext(Dispatchers.IO) {
        var tokenRefused = false
        var attempt = 0
        while (true) {
            val token = tokens.get()
            val authorized = request.header("Authorization", "Bearer $token").build()
            val problem: CloudException = try {
                val call = client.newCall(authorized)
                val outcome = runInterruptible {
                    call.execute().use { response ->
                        if (response.isSuccessful) {
                            Outcome.Done(read(response))
                        } else {
                            Outcome.Refused(response.code, response.body.string())
                        }
                    }
                }
                when (outcome) {
                    is Outcome.Done -> return@withContext outcome.value
                    is Outcome.Refused -> {
                        if (outcome.code == 401 && !tokenRefused) {
                            tokenRefused = true
                            tokens.invalidate(token)
                            continue
                        }
                        describe(outcome.code, outcome.body, fileName)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: CloudException) {
                throw error
            } catch (error: IOException) {
                CloudException.Unavailable(error.message ?: "Could not reach Drive", error)
            }
            if (problem !is CloudException.Unavailable || attempt >= MAX_RETRIES) throw problem
            delay((retryDelayMillis shl attempt) + Random.nextLong(retryDelayMillis / 2 + 1))
            attempt++
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private sealed class Outcome<out T> {
        data class Done<T>(val value: T) : Outcome<T>()
        data class Refused(val code: Int, val body: String) : Outcome<Nothing>()
    }

    private fun describe(code: Int, body: String, fileName: String): CloudException {
        val reason = errorReason(body)
        return when {
            code == 401 -> CloudException.SignInNeeded()
            code == 404 -> CloudException.Missing(fileName)
            code == 403 && reason == "storageQuotaExceeded" -> CloudException.StorageFull()
            code == 403 && reason in CONFIGURATION_REASONS -> CloudException.NotConfigured(reason.orEmpty())
            code == 403 && reason in ACCESS_REASONS -> CloudException.SignInNeeded(reason.orEmpty())
            code == 403 || code == 408 || code == 429 || code >= 500 ->
                CloudException.Unavailable("Drive answered $code ${reason.orEmpty()}".trim())
            else -> CloudException.NotConfigured("Drive answered $code ${reason.orEmpty()}".trim())
        }
    }

    private fun errorReason(body: String): String? = runCatching {
        JsonParser.parseString(body).asJsonObject.getAsJsonObject("error")
            .getAsJsonArray("errors").firstOrNull()?.asJsonObject?.text("reason")
    }.getOrNull()

    private fun json(text: String): JsonObject = try {
        JsonParser.parseString(text).asJsonObject
    } catch (error: RuntimeException) {
        throw CloudException.Unavailable("Drive sent something unreadable", error)
    }

    private fun JsonObject.text(name: String): String? =
        get(name)?.takeUnless { it.isJsonNull }?.asString

    private fun JsonObject.toCloudFile() = CloudFile(
        id = text("id") ?: throw CloudException.Unavailable("Drive sent a file without an id"),
        name = text("name").orEmpty(),
        createdAtMillis = text("createdTime")?.let(::parseTime) ?: 0L,
        size = text("size")?.toLongOrNull() ?: 0L,
    )

    companion object {
        const val APP_FOLDER = "appDataFolder"
        private const val FILE_FIELDS = "id,name,createdTime,size"
        private const val MAX_RETRIES = 4
        private val CONFIGURATION_REASONS = setOf("accessNotConfigured", "SERVICE_DISABLED")
        private val ACCESS_REASONS = setOf(
            "insufficientPermissions",
            "insufficientFilePermissions",
            "appNotAuthorizedToFile",
            "ACCESS_TOKEN_SCOPE_INSUFFICIENT",
        )

        /** Drive writes RFC 3339 in UTC with milliseconds. java.time is not
         * available before API 26 without desugaring. */
        internal fun parseTime(text: String): Long? {
            val match = TIME.matchEntire(text) ?: return null
            val (year, month, day, hour, minute, second, fraction) = match.destructured
            return java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC")).run {
                clear()
                set(year.toInt(), month.toInt() - 1, day.toInt(), hour.toInt(), minute.toInt(), second.toInt())
                timeInMillis + fraction.padEnd(3, '0').take(3).toInt()
            }
        }

        private val TIME = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?Z""")
    }
}
