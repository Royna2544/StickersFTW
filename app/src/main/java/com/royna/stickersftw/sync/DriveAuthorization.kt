package com.royna.stickersftw.sync

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.tasks.await

/** Gets permission, and then tokens, for the app's hidden Drive folder.
 *
 * Google recognises the app by its package name and signing certificate, so
 * there is no key or secret to ship. The scope covers nothing but files this
 * app made in that folder. */
class DriveAuthorization(private val context: Context) {
    sealed interface Result {
        data class Allowed(val token: String) : Result

        /** Only the user can continue, in the screen this opens. */
        data class AskUser(val screen: PendingIntent) : Result
        /** @param detail Google's own code and words, for a bug report. */
        data class Failed(val reason: Reason, val detail: String = "") : Result
    }

    enum class Reason {
        Cancelled,

        /** The consent screen lets the user untick the Drive permission. */
        NotAllowed,
        Offline,

        /** Google does not know this package and certificate. */
        NotRegistered,

        /** No usable Google Play services on this device. */
        Unsupported,
        Unexpected,
    }

    /** @param email the account already in use, or null to have the user
     * choose one. */
    suspend fun request(email: String?): Result = try {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(SCOPE)))
            .apply {
                if (email.isNullOrBlank()) {
                    setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
                } else {
                    setAccount(Account(email, "com.google"))
                }
            }
            .build()
        read(Identity.getAuthorizationClient(context).authorize(request).await())
    } catch (error: ApiException) {
        failure(error)
    } catch (_: UnsupportedOperationException) {
        // Play services is there, but too old to know this request.
        Result.Failed(Reason.Unsupported)
    }

    /** Reads what the screen from [Result.AskUser] returned. */
    fun readAnswer(data: Intent?): Result {
        // Closed with Back, which is an answer too.
        if (data == null) return Result.Failed(Reason.Cancelled)
        return try {
            read(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data))
        } catch (error: ApiException) {
            failure(error)
        }
    }

    private fun read(result: AuthorizationResult): Result {
        val screen = result.pendingIntent
        if (result.hasResolution() && screen != null) return Result.AskUser(screen)
        val token = result.accessToken
        return if (token != null && SCOPE in result.grantedScopes) {
            Result.Allowed(token)
        } else {
            Result.Failed(Reason.NotAllowed)
        }
    }

    private fun failure(error: ApiException): Result.Failed {
        val message = error.status.statusMessage.orEmpty()
        val reason = when (error.statusCode) {
            CommonStatusCodes.CANCELED -> if (message.isBlank()) Reason.Cancelled else Reason.Unexpected
            CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> Reason.Offline
            CommonStatusCodes.DEVELOPER_ERROR -> Reason.NotRegistered
            CommonStatusCodes.API_NOT_CONNECTED,
            ConnectionResult.SERVICE_MISSING,
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED,
            ConnectionResult.SERVICE_DISABLED,
            ConnectionResult.SERVICE_INVALID,
            -> Reason.Unsupported
            else -> Reason.Unexpected
        }
        return Result.Failed(reason, "${error.statusCode} $message".trim())
    }

    /** Tokens for work with nobody watching, which can use permission that was
     * given but never ask for it. */
    fun tokensFor(email: String): AccessTokens = object : AccessTokens {
        override suspend fun get(): String = when (val result = request(email)) {
            is Result.Allowed -> result.token
            is Result.AskUser -> throw CloudException.SignInNeeded()
            is Result.Failed -> throw when (result.reason) {
                Reason.Offline -> CloudException.Unavailable("Could not reach Google")
                Reason.NotRegistered -> CloudException.NotConfigured("Not registered with Google: ${result.detail}")
                Reason.Unexpected -> CloudException.Unavailable("Google answered ${result.detail}")
                else -> CloudException.SignInNeeded(result.reason.name)
            }
        }

        override suspend fun invalidate(token: String) {
            try {
                val request = ClearTokenRequest.builder().setToken(token).build()
                Identity.getAuthorizationClient(context).clearToken(request).await()
            } catch (_: ApiException) {
                // The next request shows whether it mattered.
            }
        }
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
    }
}
