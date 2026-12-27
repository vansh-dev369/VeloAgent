package com.phoneuse.velo

import android.net.Uri
import com.phoneuse.auth.LoopbackLogin
import com.phoneuse.auth.OAuthTokenEndpoint
import com.phoneuse.auth.OAuthTokenSet
import okhttp3.OkHttpClient

/**
 * Official Hugging Face OAuth 2.0 + PKCE helper for public installed apps (no client secret).
 * Uses `inference-api` scope so requests go through Hugging Face Inference Providers
 * (https://router.huggingface.co/v1/) with automatic provider failover.
 *
 * Developers register a free public OAuth App at https://huggingface.co/settings/connected-applications
 * and pass its public Client ID here.
 */
object HuggingFaceOAuth {
    const val BASE_URL = "https://router.huggingface.co/v1/"
    private const val AUTHORIZE_URL = "https://huggingface.co/oauth/authorize"
    private const val TOKEN_URL = "https://huggingface.co/oauth/token"
    private const val SCOPE = "openid inference-api"

    suspend fun signIn(
        http: OkHttpClient,
        publicClientId: String,
        openBrowser: (String) -> Unit,
    ): OAuthTokenSet = LoopbackLogin.run(
        openBrowser = openBrowser,
        path = "/hf-callback",
        authorizeUrl = { redirectUri, challenge, state ->
            Uri.parse(AUTHORIZE_URL).buildUpon()
                .appendQueryParameter("client_id", publicClientId.trim())
                .appendQueryParameter("redirect_uri", redirectUri)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("scope", SCOPE)
                .appendQueryParameter("state", state)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .build()
                .toString()
        },
        exchange = { code, verifier, redirectUri ->
            OAuthTokenEndpoint.post(
                http = http,
                url = TOKEN_URL,
                fields = mapOf(
                    "grant_type" to "authorization_code",
                    "client_id" to publicClientId.trim(),
                    "code" to code,
                    "redirect_uri" to redirectUri,
                    "code_verifier" to verifier,
                ),
            )
        },
    )
}
