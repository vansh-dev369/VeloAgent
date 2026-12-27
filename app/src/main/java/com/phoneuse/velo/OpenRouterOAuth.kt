package com.phoneuse.velo

import android.net.Uri
import com.phoneuse.auth.AuthException
import com.phoneuse.auth.LoopbackLogin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/**
 * Official 1-tap "Sign in with OpenRouter" via OAuth PKCE (no client secret, no backend, no manual API key copy-paste).
 * Uses OpenRouter's documented PKCE endpoints:
 * - Authorize: https://openrouter.ai/auth?callback_url=...&code_challenge=...&code_challenge_method=S256
 * - Exchange:  POST https://openrouter.ai/api/v1/auth/keys
 *
 * Unlocks OpenRouter `:free` models (DeepSeek, GLM, Qwen, Gemma variants as available) right after login.
 */
object OpenRouterOAuth {
    const val BASE_URL = "https://openrouter.ai/api/v1/"
    const val DEFAULT_FREE_MODEL = "openrouter/auto"
    private const val AUTH_URL = "https://openrouter.ai/auth"
    private const val EXCHANGE_URL = "https://openrouter.ai/api/v1/auth/keys"
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /**
     * Runs the RFC 8252 loopback OAuth PKCE flow and returns the user-controlled OpenRouter key
     * (stored encrypted via Android Keystore by SettingsStore).
     */
    suspend fun signIn(
        http: OkHttpClient,
        openBrowser: (String) -> Unit,
    ): String = LoopbackLogin.run(
        openBrowser = openBrowser,
        path = "/callback",
        authorizeUrl = { redirectUri, challenge, _ ->
            Uri.parse(AUTH_URL).buildUpon()
                .appendQueryParameter("callback_url", redirectUri)
                .appendQueryParameter("code_challenge", challenge)
                .appendQueryParameter("code_challenge_method", "S256")
                .build()
                .toString()
        },
        exchange = { code, verifier, _ ->
            exchangeCode(http, code, verifier)
        },
    )

    internal suspend fun exchangeCode(
        http: OkHttpClient,
        code: String,
        codeVerifier: String,
        exchangeUrl: String = EXCHANGE_URL,
    ): String = withContext(Dispatchers.IO) {
        val payload = buildJsonObject {
            put("code", code)
            put("code_verifier", codeVerifier)
            put("code_challenge_method", "S256")
        }.toString()
        val request = Request.Builder()
            .url(exchangeUrl)
            .post(payload.toRequestBody(jsonMedia))
            .header("Accept", "application/json")
            .build()
        try {
            http.newCall(request).execute().use { res ->
                val text = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw AuthException("OpenRouter sign-in fail ho gaya (HTTP ${res.code}). Dobara try karein.", res.code)
                }
                val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                    ?: throw AuthException("OpenRouter ka response padha nahi ja saka.")
                val key = (obj["key"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: throw AuthException("OpenRouter ne token return nahi kiya.")
                key
            }
        } catch (e: IOException) {
            throw AuthException("Network error: OpenRouter se connect nahi ho paya.")
        }
    }
}
