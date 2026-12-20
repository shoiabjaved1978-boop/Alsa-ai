package com.elsa.ai.ai

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/**
 * Translates between the Gemini format used by the rest of the app and the OpenAI-compatible
 * chat format that many other providers accept.
 */
object OpenAiFormat {
    fun request(model: String, body: JSONObject): JSONObject {
        val messages = JSONArray()
        body.optJSONObject("systemInstruction")?.let {
            messages.put(JSONObject().put("role", "system")
                .put("content", it.getJSONArray("parts").getJSONObject(0).getString("text")))
        }
        val contents = body.getJSONArray("contents")
        for (i in 0 until contents.length()) {
            val content = contents.getJSONObject(i)
            val parts = content.getJSONArray("parts")
            val fromModel = content.optString("role") == "model"
            val text = StringBuilder()
            val media = JSONArray()
            val calls = JSONArray()
            for (j in 0 until parts.length()) {
                val part = parts.getJSONObject(j)
                val call = part.optJSONObject("functionCall")
                val result = part.optJSONObject("functionResponse")
                val data = part.optJSONObject("inlineData")
                if (call != null) {
                    calls.put(JSONObject().put("id", call.getString("id")).put("type", "function")
                        .put("function", JSONObject().put("name", call.getString("name"))
                            .put("arguments", (call.optJSONObject("args") ?: JSONObject()).toString())))
                } else if (result != null) {
                    messages.put(JSONObject().put("role", "tool").put("tool_call_id", result.getString("id"))
                        .put("content", result.getJSONObject("response").toString()))
                } else if (data != null) {
                    media.put(attachment(data))
                } else if (!part.optBoolean("thought")) {
                    text.append(part.optString("text"))
                }
            }
            if (fromModel) {
                val message = JSONObject().put("role", "assistant").put("content", text.toString())
                if (calls.length() > 0) message.put("tool_calls", calls)
                messages.put(message)
            } else if (media.length() > 0) {
                if (text.isNotEmpty()) media.put(JSONObject().put("type", "text").put("text", text.toString()))
                messages.put(JSONObject().put("role", "user").put("content", media))
            } else if (text.isNotEmpty()) {
                messages.put(JSONObject().put("role", "user").put("content", text.toString()))
            }
        }

        val request = JSONObject().put("model", model).put("messages", messages)
        val declarations = body.optJSONArray("tools")?.optJSONObject(0)?.optJSONArray("functionDeclarations")
        if (declarations != null) {
            val tools = JSONArray()
            for (i in 0 until declarations.length()) {
                val d = declarations.getJSONObject(i)
                val parameters = JSONObject().put("type", "object")
                val properties = JSONObject()
                d.optJSONObject("parameters")?.let { p ->
                    val source = p.getJSONObject("properties")
                    source.keys().forEach { key ->
                        properties.put(key, JSONObject().put("type", source.getJSONObject(key).getString("type").lowercase()))
                    }
                    parameters.put("required", p.getJSONArray("required"))
                }
                parameters.put("properties", properties)
                tools.put(JSONObject().put("type", "function").put("function", JSONObject()
                    .put("name", d.getString("name")).put("description", d.getString("description"))
                    .put("parameters", parameters)))
            }
            request.put("tools", tools)
        }
        return request
    }

    private fun attachment(data: JSONObject): JSONObject {
        val mime = data.getString("mimeType")
        val encoded = data.getString("data")
        if (mime.startsWith("image/")) return JSONObject().put("type", "image_url")
            .put("image_url", JSONObject().put("url", "data:$mime;base64,$encoded"))
        require(mime == "text/plain") { "PDF files work only with Gemini" }
        return JSONObject().put("type", "text")
            .put("text", "Attached file:\n" + String(Base64.decode(encoded, Base64.NO_WRAP)))
    }

    fun response(json: JSONObject): JSONObject {
        val message = json.getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        val parts = JSONArray()
        if (!message.isNull("content")) parts.put(JSONObject().put("text", message.optString("content")))
        val calls = message.optJSONArray("tool_calls") ?: JSONArray()
        for (i in 0 until calls.length()) {
            val call = calls.getJSONObject(i)
            val function = call.getJSONObject("function")
            val args = runCatching { JSONObject(function.optString("arguments")) }.getOrDefault(JSONObject())
            parts.put(JSONObject().put("functionCall", JSONObject()
                .put("id", call.optString("id").ifEmpty { "call_${System.nanoTime()}_$i" })
                .put("name", function.getString("name")).put("args", args)))
        }
        val content = JSONObject().put("role", "model").put("parts", parts)
        return JSONObject().put("candidates", JSONArray().put(JSONObject().put("content", content)))
    }
}
