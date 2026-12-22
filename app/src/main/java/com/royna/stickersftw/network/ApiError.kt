package com.royna.stickersftw.network

import android.content.Context
import com.google.gson.Gson
import com.royna.stickersftw.R
import com.royna.stickersftw.network.dto.ErrorBodyDto
import retrofit2.Response

sealed class ApiError(private val description: String? = null) {
    data class BadRequest(val detail: String?) : ApiError(detail)
    data class NotFound(val detail: String?) : ApiError(detail)
    data class RateLimited(val detail: String?) : ApiError(detail)
    data class ServerError(val detail: String?) : ApiError(detail)
    data class Unknown(val code: Int, val detail: String?) : ApiError(detail)
    data class Network(val cause: Throwable) : ApiError()
    data object EmptyResponse : ApiError()
    data object MissingBotUsername : ApiError()
    data object UnresolvedBotUsername : ApiError()

    /** Preserve specific server diagnostics. Resolve app-provided fallbacks
     * in the current locale only when the caller needs to display them. */
    fun userMessage(context: Context): String = description?.takeIf { it.isNotBlank() } ?: when (this) {
        is BadRequest -> context.getString(R.string.err_api_bad_request)
        is NotFound -> context.getString(R.string.err_api_not_found)
        is RateLimited -> context.getString(R.string.err_api_rate_limited)
        is ServerError -> context.getString(R.string.err_api_server)
        is Unknown -> context.getString(R.string.err_api_unknown, code.toString())
        is Network -> context.getString(R.string.err_api_network)
        EmptyResponse -> context.getString(R.string.err_empty_response)
        MissingBotUsername -> context.getString(R.string.err_api_bot_username_missing)
        UnresolvedBotUsername -> context.getString(R.string.err_api_bot_username_unresolved)
    }
}

private val errorBodyGson = Gson()

/** Maps a non-2xx [Response] to a typed [ApiError], parsing the server's
 * uniform JSON error body when present and falling back gracefully (a
 * generic message for that status code) if the body is empty or malformed --
 * e.g. a transport-level failure that never reached the server's handlers. */
fun <T> Response<T>.toApiErrorOrNull(): ApiError? {
    if (isSuccessful) return null

    val bodyText = try {
        errorBody()?.string()
    } catch (_: Exception) {
        null
    }
    val detail = bodyText?.let {
        try {
            errorBodyGson.fromJson(it, ErrorBodyDto::class.java)?.description
        } catch (_: Exception) {
            null
        }
    }

    return when (code()) {
        400 -> ApiError.BadRequest(detail)
        404 -> ApiError.NotFound(detail)
        429 -> ApiError.RateLimited(detail)
        500 -> ApiError.ServerError(detail)
        else -> ApiError.Unknown(code(), detail)
    }
}
