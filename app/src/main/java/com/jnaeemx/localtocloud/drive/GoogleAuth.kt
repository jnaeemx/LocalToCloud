package com.jnaeemx.localtocloud.drive

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The app asks only for drive.file: it can see and change the files it creates itself,
 * and nothing else in the user's Drive.
 */
const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"

/** Google needs the user to see a screen (pick an account or allow access). */
class NeedsUserConsent : Exception("Google Drive access must be allowed again")

object GoogleAuth {

    private fun request(email: String?): AuthorizationRequest {
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE)))
        if (email != null) builder.setAccount(Account(email, "com.google"))
        return builder.build()
    }

    /** Starts authorization. If the result has a resolution, the UI must show it. */
    suspend fun authorize(context: Context, email: String?): AuthorizationResult =
        Identity.getAuthorizationClient(context).authorize(request(email)).await()

    /** For background work: returns an access token, or throws [NeedsUserConsent]. */
    suspend fun token(context: Context, email: String): String {
        val result = authorize(context, email)
        if (result.hasResolution()) throw NeedsUserConsent()
        return result.accessToken ?: throw NeedsUserConsent()
    }

    /** Drops a token Google rejected, so the next [token] call gets a fresh one. */
    suspend fun forget(context: Context, token: String) = withContext(Dispatchers.IO) {
        runCatching { GoogleAuthUtil.clearToken(context, token) }
    }
}

suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
