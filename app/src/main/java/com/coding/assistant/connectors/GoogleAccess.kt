package com.coding.assistant.connectors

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
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class GoogleAccess(context: Context) {
    private val client = Identity.getAuthorizationClient(context.applicationContext)

    @Volatile
    private var pending: CompletableDeferred<Intent?>? = null

    fun answered(data: Intent?) {
        pending?.complete(data)
    }

    suspend fun signIn(scope: String, ask: suspend (PendingIntent) -> Unit): OAuthGrant = guarded {
        val result = request(scope)
        val consent = result.pendingIntent
        if (!result.hasResolution() || consent == null) return@guarded grant(result, scope)
        val answer = CompletableDeferred<Intent?>()
        pending = answer
        try {
            ask(consent)
            val data = answer.await() ?: throw SignInCancelled()
            grant(client.getAuthorizationResultFromIntent(data), scope)
        } finally {
            if (pending === answer) pending = null
        }
    }

    suspend fun renew(old: OAuthGrant): OAuthGrant = guarded {
        client.clearToken(ClearTokenRequest.builder().setToken(old.access).build()).result()
        val result = request(old.resource)
        if (result.hasResolution()) throw SignInNeeded()
        grant(result, old.resource)
    }

    private suspend fun request(scope: String): AuthorizationResult =
        client.authorize(AuthorizationRequest.builder().setRequestedScopes(scope.split(' ').map(::Scope)).build()).result()

    private fun grant(result: AuthorizationResult, scope: String) =
        googleGrant(result.accessToken ?: throw IOException("Google sent no access token"), result.grantedScopes, scope)

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: ApiException) {
        throw googleFailure(e.statusCode, e.message)
    }

    private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { waiting ->
        addOnCompleteListener { task ->
            when {
                task.isSuccessful -> waiting.resume(task.result)
                else -> waiting.resumeWithException(task.exception ?: IOException("Google sign-in stopped"))
            }
        }
    }
}

class SignInCancelled : IOException("sign-in was cancelled")

class OwnKeyNeeded : IOException("Google does not know this build of the app")

internal fun googleGrant(token: String, granted: List<String>, scope: String, now: Long = System.currentTimeMillis()): OAuthGrant {
    if (!granted.containsAll(scope.split(' '))) throw IOException("Google access was only partly allowed. Sign in again and tick every box.")
    return OAuthGrant(token, refresh = null, expiresAt = now + TOKEN_MS, tokenUrl = "", resource = scope, client = OAuthClient(ConnectorCatalog.GOOGLE))
}

internal fun googleFailure(status: Int, message: String?): IOException = when {
    status in NOT_REGISTERED || UNKNOWN_BUILD.any { it in message.orEmpty() } -> OwnKeyNeeded()
    status == CommonStatusCodes.CANCELED -> SignInCancelled()
    status == CommonStatusCodes.SIGN_IN_REQUIRED -> SignInNeeded()
    status == CommonStatusCodes.NETWORK_ERROR -> IOException("Google could not be reached")
    else -> IOException("Google sign-in failed: ${message ?: CommonStatusCodes.getStatusCodeString(status)}")
}

private const val TOKEN_MS = 50 * 60_000L
private val NOT_REGISTERED = setOf(
    CommonStatusCodes.DEVELOPER_ERROR, CommonStatusCodes.API_NOT_CONNECTED,
    ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_DISABLED, ConnectionResult.SERVICE_INVALID,
)
private val UNKNOWN_BUILD = listOf("UNREGISTERED_ON_API_CONSOLE", "[28444]")
