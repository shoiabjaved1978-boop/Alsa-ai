package com.elsa.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.*
import com.elsa.ai.ai.Persona
import com.elsa.ai.data.ListStore
import com.elsa.ai.reminders.Reminders
import com.elsa.ai.ui.applySystemInsets
import org.json.JSONArray
import org.json.JSONObject

class SettingsActivity : Activity() {
    private val prefs get() = Elsa.prefs
    private var voiceNames = listOf("")

    private val switches = listOf(R.id.useBackend to ("useBackend" to false), R.id.other to ("other" to false), R.id.speak to ("speak" to true),
        R.id.continuous to ("continuous" to false), R.id.wake to ("wake" to false),
        R.id.background to ("background" to false), R.id.termux to ("termux" to false), R.id.screen to ("screen" to false),
        R.id.askAll to ("askAll" to true), R.id.memory to ("memory" to false))
    private val texts = listOf(R.id.backendUrl to "backendUrl", R.id.model to "model", R.id.otherUrl to "otherUrl", R.id.otherModel to "otherModel", R.id.githubRepo to "githubRepo",
        R.id.instructions to "instructions", R.id.userName to "userName")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Elsa.init(this)
        setContentView(R.layout.activity_settings)
        findViewById<View>(R.id.root).applySystemInsets()

        for ((id, p) in switches) findViewById<Switch>(id).isChecked = prefs.bool(p.first, p.second)
        for ((id, key) in texts) edit(id).setText(if (key == "model") prefs.model else prefs.str(key))
        secretHints()
        spinner(R.id.personality, Persona.PERSONALITIES, prefs.str("personality", Persona.PERSONALITIES[0]))
        spinner(R.id.length, Persona.LENGTHS, prefs.str("length", Persona.LENGTHS[1]))
        spinner(R.id.thinking, Persona.THINKING, prefs.str("thinking", Persona.THINKING[0]))
        spinner(R.id.language, Persona.LANGUAGES.map { it.second },
            Persona.LANGUAGES.first { it.first == prefs.language }.second)
        fillVoices()
        Elsa.speaker.onReady = { runOnUiThread { fillVoices() } }
        connectionStatus(if (prefs.bool("connected")) "Connected" else "Not connected")

        click(R.id.connect) { save(); check(connect = true) }
        click(R.id.test) { save(); check(connect = false) }
        click(R.id.disconnect) {
            prefs.putSecret("apiKey", ""); prefs.putSecret("backendToken", ""); prefs.putSecret("otherKey", ""); prefs.putSecret("githubToken", "")
            prefs.put("connected", false); Elsa.stop(); secretHints()
            connectionStatus("Disconnected. Keys erased from this phone.")
        }
        click(R.id.loadModels) {
            save()
            background({ Elsa.client.listModels() }) { models ->
                AlertDialog.Builder(this).setTitle("Models")
                    .setItems(models.toTypedArray()) { _, i ->
                        edit(if (prefs.bool("other")) R.id.otherModel else R.id.model).setText(models[i]); save()
                    }.show()
            }
        }
        click(R.id.testVoice) {
            save()
            Elsa.speaker.speak(when (prefs.language) {
                "hi-IN" -> "नमस्ते, मैं एल्सा हूँ।"
                "ur-PK" -> "سلام، میں ایلسا ہوں۔"
                else -> "Hi, I'm Elsa. How are you today?"
            })
        }
        click(R.id.accessibility) {
            AlertDialog.Builder(this).setTitle("Screen control")
                .setMessage(R.string.accessibility_description)
                .setPositiveButton("Open settings") { _, _ -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .setNegativeButton("Cancel", null).show()
        }
        click(R.id.permMic) { ask(Manifest.permission.RECORD_AUDIO) }
        click(R.id.permCamera) { ask(Manifest.permission.CAMERA) }
        click(R.id.permCalendar) { ask(Manifest.permission.READ_CALENDAR) }
        click(R.id.permNotify) { ask(Manifest.permission.POST_NOTIFICATIONS) }
        click(R.id.permTermux) { ask(com.elsa.ai.tools.Termux.PERMISSION) }
        click(R.id.folder) { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 1) }
        click(R.id.viewMemory) { showItems("Memories", ListStore(prefs, "memories").all()) { ListStore(prefs, "memories").remove(it) } }
        click(R.id.viewNotes) {
            showItems("Notes and reminders", ListStore(prefs, "notes").all() + Reminders.store(this).all()) {
                ListStore(prefs, "notes").remove(it); Reminders.cancel(this, it)
            }
        }
        click(R.id.clearChat) { Elsa.clearChat(); toast("Conversation cleared") }
        click(R.id.eraseAll) {
            AlertDialog.Builder(this).setMessage("Erase keys, settings, notes, reminders and memories?")
                .setPositiveButton("Erase") { _, _ ->
                    Reminders.store(this).all().forEach { Reminders.cancel(this, it.getLong("id")) }
                    Elsa.clearChat(); prefs.store.edit().clear().apply(); finish()
                }.setNegativeButton("Cancel", null).show()
        }
        click(R.id.save) { save(); toast("Saved"); finish() }
    }

    private fun edit(id: Int) = findViewById<EditText>(id)
    private fun selected(id: Int) = findViewById<Spinner>(id).selectedItemPosition
    private fun click(id: Int, action: () -> Unit) = findViewById<View>(id).setOnClickListener { action() }
    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    private fun ask(permission: String) {
        if (permission == Manifest.permission.POST_NOTIFICATIONS && android.os.Build.VERSION.SDK_INT < 33) {
            toast("Already allowed on this Android version"); return
        }
        if (checkSelfPermission(permission) == 0) toast("Already allowed") else requestPermissions(arrayOf(permission), 2)
    }
    private fun connectionStatus(text: String) { findViewById<TextView>(R.id.connStatus).text = text }

    private fun secretHints() {
        edit(R.id.apiKey).hint = if (prefs.str("apiKey").isEmpty()) "Gemini API key (direct mode)" else "API key saved (type to replace)"
        edit(R.id.otherKey).hint = if (prefs.str("otherKey").isEmpty()) "Other provider API key" else "Key saved (type to replace)"
        edit(R.id.githubToken).hint = if (prefs.str("githubToken").isEmpty()) "GitHub token" else "Token saved (type to replace)"
        edit(R.id.backendToken).hint = if (prefs.str("backendToken").isEmpty()) "Backend access token" else "Token saved (type to replace)"
    }

    private fun spinner(id: Int, items: List<String>, current: String) {
        val view = findViewById<Spinner>(id)
        view.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, items)
        view.setSelection(maxOf(0, items.indexOf(current)))
    }

    private fun fillVoices() {
        val voices = Elsa.speaker.voices()
        voiceNames = listOf("") + voices.map { it.name }
        val labels = listOf("Default voice") + voices.map { "${it.locale.displayName} · ${it.name}" }
        spinner(R.id.voice, labels, labels.getOrElse(voiceNames.indexOf(prefs.str("voice"))) { labels[0] })
    }

    private fun save() {
        // One provider's chat history cannot be continued on another.
        if (findViewById<Switch>(R.id.other).isChecked != prefs.bool("other")) Elsa.clearChat()
        for ((id, p) in switches) prefs.put(p.first, findViewById<Switch>(id).isChecked)
        for ((id, key) in texts) prefs.put(key, edit(id).text.toString().trim())
        if (prefs.str("model").isEmpty()) prefs.put("model", com.elsa.ai.data.Prefs.DEFAULT_MODEL)
        for ((id, key) in listOf(R.id.apiKey to "apiKey", R.id.backendToken to "backendToken", R.id.otherKey to "otherKey", R.id.githubToken to "githubToken")) {
            val value = edit(id).text.toString().trim()
            if (value.isNotEmpty()) { prefs.putSecret(key, value); edit(id).setText("") }
        }
        secretHints()
        prefs.put("personality", Persona.PERSONALITIES[selected(R.id.personality)])
        prefs.put("length", Persona.LENGTHS[selected(R.id.length)])
        prefs.put("thinking", Persona.THINKING[selected(R.id.thinking)])
        prefs.put("language", Persona.LANGUAGES[selected(R.id.language)].first)
        if (Elsa.speaker.voices().isNotEmpty()) prefs.put("voice", voiceNames.getOrElse(selected(R.id.voice)) { "" })
    }

    /** Sends a real request with the selected model. */
    private fun check(connect: Boolean) {
        connectionStatus("Contacting the model…")
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", "Reply with OK")))))
        background({ Elsa.client.generate(body) }, onError = { if (connect) prefs.put("connected", false) }) {
            if (connect) prefs.put("connected", true)
            val name = if (prefs.bool("other")) prefs.str("otherModel") else prefs.model
            connectionStatus(if (connect) "Connected to $name" else "Test passed: $name")
        }
    }

    private fun <T> background(work: () -> T, onError: () -> Unit = {}, done: (T) -> Unit) {
        Thread {
            val result = runCatching(work)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.onSuccess(done).onFailure { onError(); connectionStatus(it.message ?: "Failed"); toast(it.message ?: "Failed") }
            }
        }.start()
    }

    private fun showItems(title: String, items: List<JSONObject>, remove: (Long) -> Unit) {
        if (items.isEmpty()) { toast("Nothing saved"); return }
        val labels = items.map { it.optString("text") }.toTypedArray()
        AlertDialog.Builder(this).setTitle("$title (tap to erase)")
            .setItems(labels) { _, i -> remove(items[i].getLong("id")); toast("Erased") }
            .setNegativeButton("Close", null).show()
    }

    override fun onDestroy() { Elsa.speaker.onReady = {}; super.onDestroy() }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (requestCode == 1 && resultCode == RESULT_OK) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            prefs.put("workspace", uri.toString())
            toast("Workspace folder set")
        }
    }
}
