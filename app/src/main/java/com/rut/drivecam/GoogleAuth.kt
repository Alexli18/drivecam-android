package com.rut.drivecam

import android.accounts.Account
import android.content.Context
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope

/**
 * Google login. Each user signs in with their own account and grants the
 * "drive.file" scope: the app can only see/create files it made itself,
 * not the rest of the user's Drive.
 */
@Suppress("DEPRECATION")
object GoogleAuth {
    const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"

    fun client(ctx: Context): GoogleSignInClient {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(DRIVE_SCOPE))
            .build()
        return GoogleSignIn.getClient(ctx, gso)
    }

    /** Signed-in account that has granted Drive access, or null. */
    fun account(ctx: Context): GoogleSignInAccount? {
        val acc = GoogleSignIn.getLastSignedInAccount(ctx) ?: return null
        return if (GoogleSignIn.hasPermissions(acc, Scope(DRIVE_SCOPE))) acc else null
    }

    /** Fresh access token for the given account. Call from a background thread. */
    fun token(ctx: Context, email: String): String =
        GoogleAuthUtil.getToken(ctx, Account(email, "com.google"), "oauth2:$DRIVE_SCOPE")

    fun invalidate(ctx: Context, token: String) {
        try { GoogleAuthUtil.clearToken(ctx, token) } catch (_: Exception) { }
    }
}
