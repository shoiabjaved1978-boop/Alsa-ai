package com.elsa.ai.ai

import com.elsa.ai.data.Prefs
import com.elsa.ai.tools.ToolRunner
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/** Conversation history plus the Gemini function-calling loop. Runs on one worker thread. */
class Agent(private val prefs: Prefs, private val client: GeminiClient, private val tools: ToolRunner) {
    private val history = mutableListOf<JSONObject>()

    @Synchronized fun clear() = history.clear()

    @Synchronized
    fun ask(text: String, attachment: JSONObject?, cancelled: AtomicBoolean): String {
        val start = history.size
        try {
            val parts = JSONArray().put(JSONObject().put("text", text))
            attachment?.let { parts.put(JSONObject().put("inlineData", it)) }
            history += JSONObject().put("role", "user").put("parts", parts)
            tools.beginTurn(untrusted = attachment != null)

            repeat(MAX_STEPS) {
                check(!cancelled.get()) { "Stopped" }
                val body = JSONObject()
                    .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", Persona.instruction(prefs)))))
                    .put("contents", JSONArray(history))
                    .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools.declarations())))
                val level = prefs.str("thinking", Persona.THINKING[0])
                if (level != Persona.THINKING[0]) {
                    body.put("generationConfig", JSONObject().put("thinkingConfig", JSONObject().put("thinkingLevel", level)))
                }
                val response = client.generate(body)
                check(!cancelled.get()) { "Stopped" }

                val content = response.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")
                val out = content?.optJSONArray("parts")
                    ?: throw IllegalStateException("Gemini returned no answer (it may have been blocked)")
                // Kept verbatim so thought signatures are sent back unchanged.
                history += content!!

                val results = JSONArray()
                val images = mutableListOf<JSONObject>()
                val reply = StringBuilder()
                for (i in 0 until out.length()) {
                    val part = out.getJSONObject(i)
                    val call = part.optJSONObject("functionCall")
                    if (call != null) {
                        check(!cancelled.get()) { "Stopped" }
                        val result = tools.run(call.getString("name"), call.optJSONObject("args") ?: JSONObject(), cancelled)
                        val fr = JSONObject().put("name", call.getString("name")).put("response", result.json)
                        if (call.has("id")) fr.put("id", call.getString("id"))
                        results.put(JSONObject().put("functionResponse", fr))
                        result.image?.let { images += it }
                    } else if (!part.optBoolean("thought")) reply.append(part.optString("text"))
                }
                if (results.length() == 0) {
                    trim()
                    return reply.toString().trim().ifEmpty { "I have no answer for that." }
                }
                images.forEach { results.put(JSONObject().put("inlineData", it)) }
                history += JSONObject().put("role", "user").put("parts", results)
            }
            trim()
            return "I stopped after $MAX_STEPS steps. Tell me to continue if you want."
        } catch (e: Exception) {
            while (history.size > start) history.removeAt(history.size - 1)
            throw e
        }
    }

    /** Drops old attachments, then whole old exchanges so call/response pairs stay together. */
    private fun trim() {
        for (content in history) {
            val parts = content.getJSONArray("parts")
            for (i in 0 until parts.length()) {
                if (parts.getJSONObject(i).has("inlineData")) parts.put(i, JSONObject().put("text", "[earlier attachment removed]"))
            }
        }
        while (history.size > 40) {
            var next = 1
            while (next < history.size && !isUserMessage(history[next])) next++
            if (next >= history.size) break
            repeat(next) { history.removeAt(0) }
        }
    }

    private fun isUserMessage(c: JSONObject) =
        c.optString("role") == "user" && c.getJSONArray("parts").getJSONObject(0).has("text")

    private companion object { const val MAX_STEPS = 24 }
}
