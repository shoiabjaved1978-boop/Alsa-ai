package com.elsa.ai

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.elsa.ai.ai.Agent
import com.elsa.ai.ai.GeminiClient
import com.elsa.ai.data.Prefs
import com.elsa.ai.tools.ToolRunner
import com.elsa.ai.ui.Confirm
import com.elsa.ai.voice.Speaker
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Process-wide session, so a task keeps running while ELSA works in another app. */
object Elsa {
    class Line(val who: String, val text: String, val image: android.net.Uri? = null)

    lateinit var prefs: Prefs
    lateinit var client: GeminiClient
    lateinit var speaker: Speaker
    private lateinit var agent: Agent
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var cancel = AtomicBoolean()

    val WAKE = Regex("\\b(elsa|alsa|else a)\\b|एल्सा|ایلسا|السا", RegexOption.IGNORE_CASE)
    var visible = false
    var listenOnOpen = false
    val lines = mutableListOf<Line>()
    var busy = false; private set
    var speaking = false; private set
    var onChange: () -> Unit = {}
    var onReplyFinished: () -> Unit = {}

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        val app = context.applicationContext
        prefs = Prefs(app)
        client = GeminiClient(prefs)
        val tools = ToolRunner(app, prefs, client)
        tools.onSources = { query, sources ->
            val links = (0 until sources.length()).joinToString("\n") { sources.getJSONObject(it).optString("uri") }
            main.post { add("Sources", "https://www.google.com/search?q=" + android.net.Uri.encode(query) + "\n" + links) }
        }
        tools.onImage = { uri -> main.post { add("ELSA", "🖼️ Image saved in Gallery > Pictures/ELSA", uri) } }
        agent = Agent(prefs, client, tools)
        speaker = Speaker(app, prefs)
        speaker.onSpeaking = { on -> main.post {
            val finished = speaking && !on
            speaking = on; onChange()
            if (finished) onReplyFinished()
        } }
    }

    fun add(who: String, text: String, image: android.net.Uri? = null) {
        lines += Line(who, text, image)
        if (lines.size > 100) lines.removeAt(0)
        onChange()
    }

    fun send(text: String, attachment: JSONObject? = null) {
        if (busy) return
        speaker.stop()
        add("You", text)
        busy = true; onChange()
        val flag = AtomicBoolean().also { cancel = it }
        worker.execute {
            val result = runCatching { agent.ask(text, attachment, flag) }
            main.post {
                if (cancel !== flag) return@post
                busy = false
                if (flag.get()) { onChange(); return@post }
                result.onSuccess {
                    add("ELSA", it)
                    if (prefs.bool("speak", true)) speaker.speak(it) else onReplyFinished()
                }.onFailure { add("Error", it.message ?: "Something went wrong") }
            }
        }
    }

    fun stop() {
        cancel.set(true)
        client.cancel()
        Confirm.cancel()
        busy = false
        speaking = false
        speaker.stop()
        onChange()
    }

    fun clearChat() { stop(); lines.clear(); worker.execute { agent.clear() }; onChange() }
}
