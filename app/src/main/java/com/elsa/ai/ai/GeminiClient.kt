package com.elsa.ai.ai

import com.elsa.ai.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Blocking Gemini REST client. Call from a background thread only. */
class GeminiClient(private val prefs: Prefs) {
    @Volatile private var active: HttpURLConnection? = null

    fun cancel() { val c = active; Thread { c?.disconnect() }.start() }

    fun listModels(): List<String> {
        if (prefs.bool("other")) {
            val data = request("models", null).getJSONArray("data")
            return (0 until data.length()).map { data.getJSONObject(it).getString("id") }.sorted()
        }
        val result = mutableListOf<String>()
        var page = ""
        do {
            val json = request("models?pageSize=100$page", null)
            val models = json.optJSONArray("models") ?: JSONArray()
            for (i in 0 until models.length()) {
                val m = models.getJSONObject(i)
                val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                if ("generateContent" in methods) result += m.getString("name").removePrefix("models/")
            }
            val next = json.optString("nextPageToken")
            page = "&pageToken=$next"
        } while (next.isNotEmpty())
        return result
    }

    /**
     * Tries the chosen model first. On a busy/overloaded server (429, 500, 503, 504) it retries
     * with a short backoff, then moves to the fallback models. A missing model (404) skips straight
     * to the next one. Other errors (bad key, blocked request) are thrown immediately.
     */
    fun generate(body: JSONObject): JSONObject {
        if (prefs.bool("other")) return generateOther(body)
        val models = (listOf(prefs.model) + FALLBACK_MODELS).distinct()
        var last: Exception? = null
        for (model in models) {
            require(Regex("[A-Za-z0-9._-]+").matches(model)) { "Invalid model ID" }
            for (attempt in 0..RETRIES) {
                try {
                    return request("models/$model:generateContent", body)
                } catch (e: GeminiHttpException) {
                    last = e
                    if (e.code == 404) break                       // model doesn't exist: next model
                    if (e.code !in RETRYABLE) throw e              // real error: don't hide it
                    if (attempt < RETRIES) sleepBackoff(attempt)   // busy: wait and retry same model
                }
            }
        }
        throw last ?: IOException("Gemini request failed")
    }

    /**
     * Makes one image from a text prompt with a Gemini image model. Returns the MIME type and raw bytes.
     * Tries the model in the "imageModel" setting first, then older/newer image models.
     */
    fun generateImage(prompt: String): Pair<String, ByteArray> {
        require(!prefs.bool("other")) { "Image creation needs Gemini. Turn off the other provider in Settings." }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
        val models = (listOf(prefs.str("imageModel", IMAGE_MODELS[0])) + IMAGE_MODELS).filter { it.isNotBlank() }.distinct()
        var last: Exception? = null
        for (model in models) {
            require(Regex("[A-Za-z0-9._-]+").matches(model)) { "Invalid image model ID" }
            try {
                val parts = request("models/$model:generateContent", body)
                    .optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                    ?: throw IOException("No image returned (the request may have been blocked)")
                for (i in 0 until parts.length()) {
                    val data = parts.getJSONObject(i).optJSONObject("inlineData") ?: continue
                    return data.optString("mimeType", "image/png") to
                        android.util.Base64.decode(data.getString("data"), android.util.Base64.DEFAULT)
                }
                throw IOException("The model answered with text only. Describe the image more clearly.")
            } catch (e: GeminiHttpException) {
                last = e
                if (e.code != 404 && e.code != 400) throw e   // key or quota problem: do not hide it
            }
        }
        throw last ?: IOException("Image creation failed")
    }

    /** Any OpenAI-compatible provider. The chosen model only: no fallback to another one. */
    private fun generateOther(body: JSONObject): JSONObject {
        val model = prefs.str("otherModel")
        require(model.isNotEmpty()) { "Enter the other provider's model ID in Settings" }
        val converted = OpenAiFormat.request(model, body)
        var attempt = 0
        while (true) {
            try {
                return OpenAiFormat.response(request("chat/completions", converted))
            } catch (e: GeminiHttpException) {
                if (e.code !in RETRYABLE || attempt >= RETRIES) throw e
                sleepBackoff(attempt++)
            }
        }
    }

    private fun sleepBackoff(attempt: Int) {
        try { Thread.sleep(1000L shl attempt) }                    // 1s, then 2s
        catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw IOException("Stopped") }
    }

    class GeminiHttpException(val code: Int, message: String) : IOException(message)

    private companion object {
        val RETRYABLE = setOf(429, 500, 502, 503, 504)
        const val RETRIES = 2
        val FALLBACK_MODELS = listOf("gemini-flash-latest", "gemini-flash-lite-latest")
        val IMAGE_MODELS = listOf("gemini-3.1-flash-image", "gemini-2.5-flash-image")
    }

    private fun request(path: String, body: JSONObject?): JSONObject {
        val other = prefs.bool("other")
        val useBackend = !other && prefs.bool("useBackend")
        val base: String
        if (useBackend || other) {
            base = prefs.str(if (other) "otherUrl" else "backendUrl").trim().trimEnd('/')
            require(base.startsWith("https://") || base.startsWith("http://127.0.0.1") || base.startsWith("http://localhost")) {
                "The URL must use https:// (http:// only for 127.0.0.1)"
            }
        } else base = "https://generativelanguage.googleapis.com"

        val secret = prefs.secret(if (other) "otherKey" else if (useBackend) "backendToken" else "apiKey")
        require(secret.isNotEmpty()) { "Add your ${if (useBackend) "backend token" else "API key"} in Settings" }

        val conn = URL(if (other) "$base/$path" else "$base/v1beta/$path").openConnection() as HttpURLConnection
        active = conn
        try {
            conn.connectTimeout = 20_000
            conn.readTimeout = 120_000
            conn.instanceFollowRedirects = false
            if (useBackend || other) conn.setRequestProperty("Authorization", "Bearer $secret")
            else conn.setRequestProperty("x-goog-api-key", secret)
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val message = runCatching { JSONObject(text).getJSONObject("error").getString("message") }.getOrDefault("request failed")
                throw GeminiHttpException(code, "API error $code: ${message.take(300)}")
            }
            return JSONObject(text)
        } finally {
            active = null
            conn.disconnect()
        }
    }
}
