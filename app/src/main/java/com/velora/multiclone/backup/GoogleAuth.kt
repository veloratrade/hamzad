package com.velora.multiclone.backup

import android.accounts.Account
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import java.util.concurrent.TimeUnit

/**
 * Google sign-in for the host app only (never inside a copy):
 * 1. «ورود با گوگل»: Credential Manager + Sign in with Google (account picker, no registration).
 * 2. Drive authorization with ONLY drive.appdata (the app's hidden folder in the user's own
 *    Drive; no access to the user's files), via Google Identity AuthorizationClient.
 */
object GoogleAuth {
    const val DRIVE_APPDATA = "https://www.googleapis.com/auth/drive.appdata"

    data class SignedIn(val email: String, val displayName: String?)

    sealed class SignInResult {
        data class Ok(val account: SignedIn) : SignInResult()
        object Cancelled : SignInResult()
        data class Failed(val error: Throwable) : SignInResult()
    }

    fun signIn(activity: Activity, done: (SignInResult) -> Unit) {
        val option = GetSignInWithGoogleOption.Builder(BackupPrefs.webClientId).build()
        val request = GetCredentialRequest.Builder().addCredentialOption(option).build()
        CredentialManager.create(activity).getCredentialAsync(
            activity, request, CancellationSignal(), ContextCompat.getMainExecutor(activity),
            object : CredentialManagerCallback<GetCredentialResponse, GetCredentialException> {
                override fun onResult(result: GetCredentialResponse) {
                    val c = result.credential
                    if (c is CustomCredential && (c.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL ||
                            c.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_SIWG_CREDENTIAL)) {
                        val g = runCatching { GoogleIdTokenCredential.createFrom(c.data) }
                            .getOrElse { done(SignInResult.Failed(it)); return }
                        done(SignInResult.Ok(SignedIn(g.id, g.displayName)))
                    } else {
                        done(SignInResult.Failed(IllegalStateException("unexpected credential ${c.type}")))
                    }
                }

                override fun onError(e: GetCredentialException) {
                    done(if (e is GetCredentialCancellationException) SignInResult.Cancelled else SignInResult.Failed(e))
                }
            },
        )
    }

    fun signOut(context: Context) {
        runCatching {
            CredentialManager.create(context).clearCredentialStateAsync(
                ClearCredentialStateRequest(), CancellationSignal(), ContextCompat.getMainExecutor(context),
                object : CredentialManagerCallback<Void?, ClearCredentialException> {
                    override fun onResult(result: Void?) = Unit
                    override fun onError(e: ClearCredentialException) = Unit
                },
            )
        }
    }

    private fun request(email: String) = AuthorizationRequest.Builder()
        .setRequestedScopes(listOf(Scope(DRIVE_APPDATA)))
        .setAccount(Account(email, "com.google"))
        .build()

    sealed class Authz {
        data class Token(val accessToken: String) : Authz()
        /** The user must approve on Google's consent screen first (UI only). */
        data class NeedsConsent(val pendingIntent: PendingIntent) : Authz()
    }

    /** Asynchronous, for the UI. */
    fun authorize(activity: Activity, email: String, done: (Result<Authz>) -> Unit) {
        Identity.getAuthorizationClient(activity).authorize(request(email))
            .addOnSuccessListener { done(Result.success(toAuthz(it))) }
            .addOnFailureListener { done(Result.failure(it)) }
    }

    fun resultFromIntent(context: Context, data: Intent?): Result<String> = runCatching {
        val r = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
        r.accessToken ?: throw IllegalStateException("no access token")
    }

    private fun toAuthz(r: AuthorizationResult): Authz {
        if (r.hasResolution()) return Authz.NeedsConsent(r.pendingIntent!!)
        return Authz.Token(r.accessToken ?: throw IllegalStateException("no access token"))
    }

    // ---- 0.2.22 «اتصال Google Drive» for «پشتیبان رمزدار» (works without the Google sign-in) ----

    /** drive.appdata (+ email to learn which account was picked when none is given). */
    private fun driveRequest(email: String?) = AuthorizationRequest.Builder().apply {
        if (email != null) {
            setRequestedScopes(listOf(Scope(DRIVE_APPDATA)))
            setAccount(Account(email, "com.google"))
        } else {
            setRequestedScopes(listOf(Scope(DRIVE_APPDATA), Scope("email")))
        }
    }.build()

    sealed class DriveAuthz {
        data class Token(val accessToken: String, val email: String?) : DriveAuthz()
        data class NeedsConsent(val pendingIntent: PendingIntent) : DriveAuthz()
    }

    private fun emailOf(r: AuthorizationResult): String? = runCatching { r.toGoogleSignInAccount()?.email }.getOrNull()

    /** Asynchronous, for the UI: Google shows its account picker / consent when needed. */
    fun authorizeDrive(activity: Activity, email: String?, done: (Result<DriveAuthz>) -> Unit) {
        Identity.getAuthorizationClient(activity).authorize(driveRequest(email))
            .addOnSuccessListener { r ->
                done(runCatching {
                    if (r.hasResolution()) DriveAuthz.NeedsConsent(r.pendingIntent!!)
                    else DriveAuthz.Token(r.accessToken ?: throw IllegalStateException("no access token"), emailOf(r) ?: email)
                })
            }
            .addOnFailureListener { done(Result.failure(it)) }
    }

    fun driveResultFromIntent(context: Context, data: Intent?): Result<DriveAuthz.Token> = runCatching {
        val r = Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
        DriveAuthz.Token(r.accessToken ?: throw IllegalStateException("no access token"), emailOf(r))
    }

    /** Blocking, no screen: a token for the single already-approved account, or null (first-run probe). */
    fun silentDriveTokenBlocking(context: Context, email: String?): Pair<String, String?>? = runCatching {
        val r = Tasks.await(Identity.getAuthorizationClient(context).authorize(driveRequest(email)), 30, TimeUnit.SECONDS)
        if (r.hasResolution()) null else r.accessToken?.let { it to (emailOf(r) ?: email) }
    }.getOrNull()

    /** Blocking, for background work. Null when the user has to approve again (open the app). */
    fun tokenBlocking(context: Context, email: String): String? {
        val r = Tasks.await(Identity.getAuthorizationClient(context).authorize(request(email)), 60, TimeUnit.SECONDS)
        return if (r.hasResolution()) null else r.accessToken
    }

    /** Drops a token Drive refused (expired / revoked) so the next authorize gets a fresh one. */
    fun clearTokenBlocking(context: Context, token: String) {
        runCatching {
            Tasks.await(
                Identity.getAuthorizationClient(context).clearToken(ClearTokenRequest.builder().setToken(token).build()),
                30, TimeUnit.SECONDS,
            )
        }
    }
}
