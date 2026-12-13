/*
 * Adapted from ShinKu (https://github.com/Harrys-HQ/ShinKu), Copyright (c) ShinKu contributors.
 * Licensed under the Apache License, Version 2.0.
 */
package tachiyomi.domain.ai

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The exact prompt used by [GeminiApi.testConnection]; shown verbatim in the consent dialog. */
const val GEMINI_TEST_PROMPT = "Respond with 'OK'"

/** Human-readable destination label for consent prompts. No user data is ever attached to it. */
const val GEMINI_DESTINATION = "Google Gemini (generativelanguage.googleapis.com)"

/** Shared by discovery, translation and the settings connection check. */
object GeminiModels {
    const val DEFAULT = "gemini-3.5-flash-lite"

    fun resolve(rawModel: String): String {
        val model = rawModel.trim().removePrefix("models/")
        if (model.isBlank() || model.equals("auto", ignoreCase = true)) return DEFAULT
        require(model.matches(Regex("gemini-[A-Za-z0-9._-]+"))) { "Enter a Gemini model ID, such as $DEFAULT." }
        return model
    }

    fun isAutomatic(rawModel: String) = rawModel.isBlank() || rawModel.trim().equals("auto", ignoreCase = true)

    fun isLegacy(model: String) = model.startsWith("gemini-1.") || model.startsWith("gemini-2.")
}

data class GeminiText(val model: String, val text: String)
data class GeminiModel(val id: String, val displayName: String)

class GeminiApiException(val statusCode: Int, message: String) : IOException(message)

/**
 * Stateless generateContent calls; API keys are sent in the `x-goog-api-key`
 * header, never in the URL and never as an OAuth Bearer token.
 *
 * Keys are normalized by removing ALL whitespace before use. API keys are
 * single tokens, so any whitespace in the stored value is paste damage
 * (AI Studio's key display wraps long keys, and a copied line break survives
 * a plain trim when it lands mid-key). A damaged AQ. authorization key is
 * not merely rejected as invalid: Google answers 401 UNAUTHENTICATED with
 * reason ACCESS_TOKEN_TYPE_UNSUPPORTED, the same response an unrecognized
 * AQ. token gets, which makes the failure look like an auth-form problem
 * when the credential itself is what is broken.
 */
class GeminiApi(
    client: OkHttpClient,
    private val baseUrl: HttpUrl = "https://generativelanguage.googleapis.com/v1beta/".toHttpUrl(),
) {
    /**
     * Every Gemini call runs on a copy of the supplied client with a
     * per-call timeout. The base client's call timeout is two minutes,
     * which — multiplied by the up-to-three-model fallback and catalog
     * pagination — let a single AI request hang for many minutes.
     */
    private val client: OkHttpClient = client.newBuilder()
        .callTimeout(AI_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    /** The catalog describes listed capability, not successful inference, quota or billing. */
    suspend fun listTextModels(apiKey: String, forceRefresh: Boolean = false): List<GeminiModel> {
        val key = normalizeKey(apiKey)
        require(key.isNotBlank()) { "Gemini API key is not configured." }
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val cacheKey = CatalogKey(client, baseUrl.toString(), digest)
        if (forceRefresh) synchronized(catalogCache) { catalogCache.remove(cacheKey) }
        if (!forceRefresh) {
            synchronized(catalogCache) {
                catalogCache[cacheKey]?.takeIf { System.nanoTime() - it.createdAt < TimeUnit.MINUTES.toNanos(10) }
                    ?.let { return it.models }
            }
        }
        val models = linkedMapOf<String, GeminiModel>()
        val seenTokens = mutableSetOf<String>()
        var pageToken: String? = null
        var pages = 0
        do {
            if (++pages > 20) throw IOException("Gemini model catalog exceeded the pagination limit. Retry loading models.")
            val url = baseUrl.newBuilder().addPathSegment("models").addQueryParameter("pageSize", "1000")
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }.build()
            val request = Request.Builder().url(url).header("x-goog-api-key", key).build()
            client.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) throw apiError(response.code, response.body.string(), null)
                val body = json.parseToJsonElement(response.body.string()).jsonObject
                for (item in body["models"]?.jsonArray.orEmpty()) {
                    val data = item.jsonObject
                    val id = (data["name"] as? JsonPrimitive)?.content?.removePrefix("models/") ?: continue
                    val textMethod = data["supportedGenerationMethods"]?.jsonArray.orEmpty()
                        .any { (it as? JsonPrimitive)?.content == "generateContent" }
                    val specialized = Regex("(^|-)(image|audio|tts|live|transcribe|embedding|banana)(-|$)").containsMatchIn(id)
                    if (!textMethod || specialized || !id.matches(Regex("gemini-[A-Za-z0-9._-]+"))) continue
                    models[id] = GeminiModel(id, (data["displayName"] as? JsonPrimitive)?.content ?: id)
                }
                pageToken = (body["nextPageToken"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                if (pageToken != null && !seenTokens.add(pageToken!!)) throw IOException("Gemini returned a repeated catalog page. Retry loading models.")
            }
        } while (pageToken != null)
        val ranked = models.values.sortedWith(
            compareBy<GeminiModel> { currentModelRank(it.id) }
                .thenBy { it.id.contains("preview") || it.id.contains("exp") }
                .thenBy { !it.id.contains("flash") }
                .thenBy { it.id },
        )
        synchronized(catalogCache) { catalogCache[cacheKey] = CachedCatalog(System.nanoTime(), ranked) }
        return ranked
    }

    suspend fun generateText(prompt: String, apiKey: String, model: String, allowFallback: Boolean = true): GeminiText =
        generate(listOf(buildJsonObject { put("text", prompt) }), apiKey, model, allowFallback)

    suspend fun testConnection(apiKey: String, model: String): GeminiText =
        generateText(GEMINI_TEST_PROMPT, apiKey, model, allowFallback = GeminiModels.isAutomatic(model))

    suspend fun generateImageText(prompt: String, base64Image: String, apiKey: String, model: String): GeminiText = generate(
        listOf(
            buildJsonObject { put("text", prompt) },
            buildJsonObject {
                put(
                    "inline_data",
                    buildJsonObject {
                        put("mime_type", "image/jpeg")
                        put("data", base64Image)
                    },
                )
            },
        ),
        apiKey,
        model,
        allowFallback = true,
    )

    private suspend fun generate(parts: List<JsonObject>, apiKey: String, rawModel: String, allowFallback: Boolean): GeminiText {
        val key = normalizeKey(apiKey)
        require(key.isNotBlank()) { "Gemini API key is not configured." }
        val automatic = GeminiModels.isAutomatic(rawModel)
        val selected = GeminiModels.resolve(rawModel)
        val models = ArrayDeque(
            if (automatic) {
                val listed = listTextModels(key).map { it.id }
                if (listed.isEmpty()) throw IOException("No Gemini text models were listed for this API key. Check the key and project access.")
                listed.take(if (allowFallback) 3 else 1)
            } else {
                listOf(selected)
            },
        )
        val attempted = mutableSetOf<String>()
        val body = buildJsonObject {
            put(
                "contents",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("role", "user")
                            put("parts", JsonArray(parts))
                        },
                    ),
                ),
            )
        }.toString().toRequestBody("application/json".toMediaType())
        var lastError: GeminiApiException? = null
        while (models.isNotEmpty() && attempted.size < 3) {
            val model = models.removeFirst()
            if (!attempted.add(model)) continue
            val request = Request.Builder()
                .url(baseUrl.newBuilder().addPathSegment("models").addPathSegment("$model:generateContent").build())
                .header("x-goog-api-key", key)
                .post(body)
                .build()
            client.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) {
                    val error = apiError(response.code, response.body.string(), model)
                    if (response.code !in listOf(404, 500, 503)) throw error
                    lastError = error
                    if (allowFallback && !automatic && GeminiModels.isLegacy(selected) && attempted.size == 1) {
                        models.addAll(listTextModels(key).map { it.id }.filterNot { it in attempted }.take(2))
                    }
                } else {
                    val result = json.parseToJsonElement(response.body.string()).jsonObject
                    val content = result["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                    val text = content.orEmpty().mapNotNull { part ->
                        val value = part.jsonObject
                        if (value["thought"]?.jsonPrimitive?.booleanOrNull == true) {
                            null
                        } else {
                            (value["text"] as? JsonPrimitive)?.content
                        }
                    }.joinToString("").trim()
                    if (text.isBlank()) throw IOException("Gemini returned no text. The response may have been blocked.")
                    return GeminiText(model, text)
                }
            }
        }
        throw checkNotNull(lastError)
    }

    /** API keys are single tokens; any whitespace in the value is paste damage. See the class doc. */
    private fun normalizeKey(apiKey: String): String = apiKey.filterNot { it.isWhitespace() }

    private fun apiError(code: Int, body: String, model: String?): GeminiApiException {
        val error = runCatching { json.parseToJsonElement(body).jsonObject["error"]?.jsonObject }.getOrNull()
        fun safeCode(value: String?) = value?.takeIf { it.matches(Regex("[A-Z][A-Z0-9_]{0,79}")) }
        val status = safeCode((error?.get("status") as? JsonPrimitive)?.content)
        val reason = runCatching {
            error?.get("details")?.jsonArray?.firstNotNullOfOrNull {
                safeCode((it.jsonObject["reason"] as? JsonPrimitive)?.content)
            }
        }.getOrNull()
        val detail = listOfNotNull(status, reason).distinct().joinToString(" / ").let { if (it.isBlank()) "" else " ($it)" }
        val message = when (code) {
            400 -> "Gemini rejected the request. Check the API key, model ID and project configuration."
            404 -> "Gemini model ${model ?: "catalog"} is unavailable. Load models for this API key or choose Automatic."
            401 -> "Gemini did not accept this API key. Re-paste the complete key; for AQ. keys, its API restriction must allow the Generative Language API, not only the Gemini API."
            403 -> "Gemini authentication or access failed. Check the API key and project permissions."
            429 -> "Gemini quota or rate limit reached. Check the project's quota before retrying."
            500, 503 -> "Gemini is temporarily unavailable. Retry later or select another listed model."
            else -> "Gemini request failed. Check the project's API configuration."
        }
        return GeminiApiException(code, "HTTP $code$detail: $message")
    }

    private fun currentModelRank(id: String): Int = listOf(
        "gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash", "gemini-3.5-flash", "gemini-3.1-flash-lite",
    ).indexOf(id).let { if (it < 0) Int.MAX_VALUE else it }

    private data class CatalogKey(val client: OkHttpClient, val baseUrl: String, val keyDigest: String)
    private data class CachedCatalog(val createdAt: Long, val models: List<GeminiModel>)

    companion object {
        /** Per-call ceiling for every Gemini request; see the [client] note. */
        private const val AI_CALL_TIMEOUT_SECONDS = 35L

        private val catalogCache = object : LinkedHashMap<CatalogKey, CachedCatalog>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CatalogKey, CachedCatalog>?) = size > 8
        }
    }
}

/**
 * Suspending OkHttp call: enqueues this call and resumes with its
 * response. Cancelling the awaiting coroutine cancels the call itself,
 * so a caller-side timeout or dismissal tears the request down — the
 * blocking `execute()` this replaces ignored coroutine cancellation
 * and ran to completion (or to the two-minute call timeout) regardless.
 */
private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isCancelled) return
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                // If the awaiter was cancelled first, the resume is
                // dropped by the continuation and the cancelled call's
                // teardown discards the body unread.
                cont.resume(response)
            }
        },
    )
}
