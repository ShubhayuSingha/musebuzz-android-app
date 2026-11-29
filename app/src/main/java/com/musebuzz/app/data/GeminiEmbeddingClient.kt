package com.musebuzz.app.data

import android.content.Context
import android.util.Log
import com.musebuzz.app.BuildConfig
import io.github.jan.supabase.auth.auth
import io.ktor.client.HttpClient
import io.ktor.client.engine.android.Android
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class EmbedQueryRequest(val text: String)

@Serializable
data class EmbedQueryResponse(val values: List<Float>? = null)

object GeminiEmbeddingClient {
    private const val TAG = "GeminiEmbeddingClient"

    fun init(@Suppress("UNUSED_PARAMETER") context: Context) {
        // Embeddings are generated server-side via the Supabase Edge Function.
    }

    fun saveApiKey(
        @Suppress("UNUSED_PARAMETER") context: Context,
        @Suppress("UNUSED_PARAMETER") newKey: String
    ) {
        // No-op: Gemini API key lives exclusively in Supabase Edge Function Secrets.
    }

    fun hasApiKey(): Boolean = true

    private val httpClient = HttpClient(Android) {
        engine {
            connectTimeout = 10_000
            socketTimeout = 15_000
        }
    }

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = true
    }

    /**
     * Generates a 768-dimensional vector embedding for the input text via the
     * Supabase Edge Function ("embed-query"), keeping GEMINI_API_KEY off the device.
     */
    suspend fun getEmbedding(text: String): List<Float>? = withContext(Dispatchers.IO) {
        val trimmedText = text.trim()
        if (trimmedText.isBlank()) return@withContext null

        val accessToken = Supabase.client.auth.currentAccessTokenOrNull()
        if (accessToken.isNullOrBlank()) {
            Log.w(TAG, "Cannot generate embedding: user is not authenticated.")
            return@withContext null
        }

        val endpoint = "${BuildConfig.SUPABASE_URL.trimEnd('/')}/functions/v1/embed-query"
        val requestPayload = EmbedQueryRequest(text = trimmedText.take(300))

        try {
            val response = httpClient.post(endpoint) {
                contentType(ContentType.Application.Json)
                header("apikey", BuildConfig.SUPABASE_ANON_KEY)
                header("Authorization", "Bearer $accessToken")
                setBody(json.encodeToString(EmbedQueryRequest.serializer(), requestPayload))
            }

            val body = response.bodyAsText()
            if (!response.status.isSuccess()) {
                Log.e(TAG, "Edge function embed-query error: HTTP ${response.status} -> $body")
                return@withContext null
            }

            val parsed = json.decodeFromString(EmbedQueryResponse.serializer(), body)
            val values = parsed.values
            if (values != null && values.isNotEmpty()) {
                Log.d(TAG, "Successfully generated vector embedding (${values.size} dims) via Edge Function for query: $trimmedText")
                values
            } else {
                Log.w(TAG, "Edge Function returned empty embedding values: $body")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to call embed-query Edge Function: ${e.message}", e)
            null
        }
    }
}
