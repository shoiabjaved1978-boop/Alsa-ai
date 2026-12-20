package com.elsa.ai.tools

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.provider.CalendarContract
import android.provider.Settings
import android.view.KeyEvent
import com.elsa.ai.ai.GeminiClient
import com.elsa.ai.control.ElsaAccessibilityService
import com.elsa.ai.control.SafetyPolicy
import com.elsa.ai.data.ListStore
import com.elsa.ai.data.Prefs
import com.elsa.ai.reminders.Reminders
import com.elsa.ai.ui.Confirm
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

class ToolResult(val json: JSONObject, val image: JSONObject? = null)

/** Declares the tools Gemini may call and executes them with safety checks. */
class ToolRunner(private val context: Context, private val prefs: Prefs, private val client: GeminiClient) {
    private val notes = ListStore(prefs, "notes")
    private val files = Workspace(context, prefs)
    private val github = GitHubBuild(prefs)
    private var untrusted = false
    private val createdThisTurn = mutableSetOf<String>()
    private var screenshotAllowed = false
    private var cancelled = AtomicBoolean()

    fun beginTurn(untrusted: Boolean) { this.untrusted = untrusted; screenshotAllowed = false; createdThisTurn.clear() }

    private fun decl(name: String, description: String, vararg params: Pair<String, String>): JSONObject {
        val d = JSONObject().put("name", name).put("description", description)
        if (params.isNotEmpty()) {
            val props = JSONObject()
            params.forEach { (n, type) -> props.put(n, JSONObject().put("type", type)) }
            d.put("parameters", JSONObject().put("type", "OBJECT").put("properties", props)
                .put("required", JSONArray(params.map { it.first })))
        }
        return d
    }

    fun declarations(): JSONArray {
        val s = "STRING"; val i = "INTEGER"
        val list = mutableListOf(
            decl("open_app", "Open or switch to an installed app by its name, e.g. YouTube, Chrome", "name" to s),
            decl("list_apps", "List installed launchable apps"),
            decl("open_settings", "Open Android settings"),
            decl("go_home", "Return to the home screen"),
            decl("open_url", "Open an http(s) link, including a YouTube video link", "url" to s),
            decl("youtube_search", "Open YouTube search results for a song or video", "query" to s),
            decl("media_control", "Control media. action: play, pause, next, previous, stop", "action" to s),
            decl("weather", "Current weather and 3 day forecast", "city" to s),
            decl("calculate", "Evaluate arithmetic; trigonometry uses radians", "expression" to s),
            decl("add_note", "Save a note", "text" to s),
            decl("list_notes", "List notes and reminders"),
            decl("delete_note", "Delete a note or reminder by id", "id" to i),
            decl("set_reminder", "Notify the user later. time is local ISO format 2026-01-31T18:30", "text" to s, "time" to s),
            decl("create_event", "Open the calendar with a new event for the user to save. Times are local ISO", "title" to s, "start" to s, "end" to s),
            decl("upcoming_events", "Read calendar events for the next 7 days"),
            decl("list_files", "List a folder in the workspace ('' is the top)", "path" to s),
            decl("read_file", "Read a text file in the workspace", "path" to s),
            decl("write_file", "Create or replace a text file in the workspace, creating folders", "path" to s, "content" to s),
            decl("delete_file", "Delete a file or folder in the workspace", "path" to s))
        // Web search uses Google's grounding, which only Gemini offers.
        if (!prefs.bool("other")) list += decl("web_search", "Search the web with Google for current information", "query" to s)
        if (com.elsa.ai.control.ScreenShareService.active) list += decl("look_at_shared_screen",
            "See the user's shared screen: returns the latest picture of the app they were using before opening ELSA. " +
            "Use it whenever the user asks about what is on their screen, or says 'this', 'here' or 'help me with this'")
        if (!prefs.bool("other")) list += decl("generate_image",
            "Create a new picture from a detailed text description and save it to the phone's gallery. Use when the user asks to draw, create or make an image", "prompt" to s)
        if (github.repo.isNotEmpty()) list += decl("build_app",
            "Build the Android project in the workspace into an APK on GitHub. Waits and returns success or the errors")
        if (prefs.bool("termux")) list += decl("run_termux",
            "Run a bash command in Termux on this phone, to run, test or build code. It starts in the Termux home folder. " +
            "Shared storage is /storage/emulated/0. Copy projects into the home folder before building them. " +
            "Commands must not wait for keyboard input. Workspace folder id: " + Uri.decode(prefs.str("workspace").substringAfterLast('/')),
            "command" to s)
        if (prefs.bool("memory")) list += decl("remember", "Remember a lasting preference the user shared", "text" to s)
        if (prefs.bool("screen")) list += listOf(
            decl("read_screen", "List elements visible on screen with index numbers"),
            decl("look_at_screen", "Take a screenshot to see the screen"),
            decl("tap_element", "Tap an element by its index from read_screen", "index" to i),
            decl("tap_point", "Tap a point. x and y are 0-1000 across the screen", "x" to i, "y" to i),
            decl("scroll", "direction: up, down, left, right", "direction" to s),
            decl("type_text", "Replace the text in an input. index from read_screen, or -1 for the focused input", "index" to i, "text" to s),
            decl("navigate", "action: back, home, recents, notifications", "action" to s))
        return JSONArray(list)
    }

    fun run(name: String, a: JSONObject, cancel: AtomicBoolean): ToolResult {
        cancelled = cancel
        return try {
            if (name == "look_at_screen") lookAtScreen()
            else if (name == "look_at_shared_screen") lookAtSharedScreen()
            else ToolResult(JSONObject().put("result", execute(name, a)))
        } catch (e: Exception) {
            ToolResult(JSONObject().put("error", e.message ?: e.javaClass.simpleName))
        }
    }

    private fun approve(message: String) {
        check(Confirm.ask(message)) { "The user declined this action" }
        check(!cancelled.get()) { "Stopped" }
    }

    /** After reading outside content, anything that could send data out needs approval. */
    private fun approveIfUntrusted(message: String) { if (untrusted) approve(message) }

    private fun launch(intent: Intent): String {
        val from: Context = ElsaAccessibilityService.instance ?: Confirm.activity.get()
            ?: error("Open ELSA or enable its accessibility service first")
        from.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1200)
        return "Opened"
    }

    private fun view(url: String) = launch(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    private fun apps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .sortedBy { it.first.lowercase() }
    }

    private fun millis(iso: String) = LocalDateTime.parse(iso).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun execute(name: String, a: JSONObject): Any = when (name) {
        "open_app" -> {
            val wanted = a.getString("name").trim()
            require(wanted.isNotEmpty()) { "Empty app name" }
            val all = apps()
            val match = all.firstOrNull { it.first.equals(wanted, true) }
                ?: all.firstOrNull { it.first.contains(wanted, true) } ?: error("No app called $wanted")
            launch(context.packageManager.getLaunchIntentForPackage(match.second) ?: error("Cannot launch"))
        }
        "list_apps" -> apps().joinToString(", ") { it.first }
        "open_settings" -> launch(Intent(Settings.ACTION_SETTINGS))
        "go_home" -> launch(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        "open_url" -> {
            val url = a.getString("url")
            require(Uri.parse(url).scheme?.lowercase() in listOf("http", "https")) { "Only http(s) links" }
            approveIfUntrusted("Open this link?\n$url")
            view(url)
        }
        "youtube_search" -> {
            val q = a.getString("query")
            approveIfUntrusted("Search YouTube for: $q")
            view("https://www.youtube.com/results?search_query=" + Uri.encode(q))
        }
        "media_control" -> {
            val key = when (a.getString("action")) {
                "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
                "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
                "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
                "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
                else -> error("Unknown action")
            }
            val audio = context.getSystemService(AudioManager::class.java)
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            "Media key sent; the active player decides what happens"
        }
        "web_search" -> webSearch(a.getString("query"))
        "generate_image" -> makeImage(a.getString("prompt"))
        "weather" -> Weather.forecast(a.getString("city"))
        "calculate" -> Calculator.eval(a.getString("expression")).toString()
        "add_note" -> { notes.add(JSONObject().put("id", System.currentTimeMillis()).put("text", a.getString("text"))); "Saved" }
        "list_notes" -> JSONArray(notes.all() + Reminders.store(context).all())
        "delete_note" -> {
            val id = a.getLong("id")
            approve("Delete note or reminder $id?")
            notes.remove(id); Reminders.cancel(context, id); "Deleted"
        }
        "set_reminder" -> {
            val at = millis(a.getString("time"))
            require(at > System.currentTimeMillis()) { "That time is in the past" }
            Reminders.add(context, a.getString("text"), at)
            "Reminder set (Android may deliver it a few minutes late). Notification permission is required."
        }
        "create_event" -> {
            approveIfUntrusted("Create calendar event: ${a.getString("title")}?")
            launch(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.Events.TITLE, a.getString("title"))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, millis(a.getString("start")))
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, millis(a.getString("end"))))
            "Event form opened; the user must press Save"
        }
        "upcoming_events" -> events()
        "list_files" -> { untrusted = true; files.list(a.optString("path")) }
        "read_file" -> { untrusted = true; files.read(a.getString("path")) }
        "write_file" -> {
            val path = a.getString("path")
            val existed = files.exists(path)
            // Files ELSA created during this request can be corrected without asking again.
            if (path !in createdThisTurn) {
                if (existed) approve("Overwrite $path?")
                else approveIfUntrusted("Create file $path?")
            }
            files.write(path, a.getString("content"))
            if (!existed) createdThisTurn += path
            "Written: $path"
        }
        "build_app" -> {
            val project = files.projectFiles()
            require(project.any { it.first.startsWith("settings.gradle") }) {
                "The workspace top folder must be an Android project with settings.gradle"
            }
            val visibility = if (github.isPrivate()) "private" else "PUBLIC: anyone can see the code"
            approve("Upload ${project.size} files to GitHub ${github.repo} ($visibility) and build?")
            val commit = github.push(project)
            untrusted = true
            github.result(commit, cancelled)
        }
        "run_termux" -> {
            check(prefs.bool("termux")) { "Termux commands are off" }
            val command = a.getString("command")
            // Always asked: a command can change or delete anything Termux can reach.
            approve("Run this in Termux?\n$command")
            untrusted = true
            Termux.run(context, command, cancelled)
        }
        "delete_file" -> { val p = a.getString("path"); approve("Permanently delete $p?"); files.delete(p); "Deleted" }
        "remember" -> {
            check(prefs.bool("memory")) { "Memory is off" }
            val text = a.getString("text")
            approve("Remember this?\n$text")
            ListStore(prefs, "memories").add(JSONObject().put("id", System.currentTimeMillis()).put("text", text)); "Remembered"
        }
        else -> screenAction(name, a)
    }

    private fun service(): ElsaAccessibilityService {
        check(prefs.bool("screen")) { "Screen control is off in ELSA Settings" }
        return ElsaAccessibilityService.instance ?: error("Enable ELSA in Android Accessibility settings")
    }

    private fun screenAction(name: String, a: JSONObject): String {
        val s = service()
        if (name == "read_screen") { untrusted = true; return s.readScreen() }
        if (name == "navigate") return done(s.navigate(a.getString("action")))
        val pkg = s.currentPackage()
        // ELSA must never operate its own settings or approval dialogs.
        check(pkg != context.packageName) { "ELSA cannot control its own screen. Open the target app first." }
        val askAll = prefs.bool("askAll", true)
        return when (name) {
            "scroll" -> done(when (a.getString("direction")) {
                "up" -> s.scroll(false); "down" -> s.scroll(true)
                "left" -> s.swipeSideways(true); "right" -> s.swipeSideways(false)
                else -> error("Unknown direction")
            })
            "tap_point" -> {
                val x = a.getInt("x"); val y = a.getInt("y")
                approve("Tap at point ($x, $y) of 1000 in $pkg?")
                check(s.currentPackage() == pkg) { "The app changed; read the screen again" }
                done(s.tap(x, y))
            }
            "tap_element" -> {
                val node = s.node(a.getInt("index")) ?: error("Screen changed; call read_screen again")
                val label = s.label(node)
                if (askAll || SafetyPolicy.isSensitive(label, pkg, node.isCheckable)) {
                    approve("Tap \"${label.ifBlank { "unlabelled button" }}\" in $pkg?")
                    check(node.refresh() && node.isVisibleToUser && s.label(node) == label && s.currentPackage() == pkg) {
                        "The screen changed while waiting; read it again"
                    }
                }
                done(s.click(node))
            }
            "type_text" -> {
                val index = a.getInt("index")
                val node = (if (index < 0) s.focusedInput() else s.node(index)) ?: error("Input not found")
                check(!node.isPassword) { "ELSA does not type into password fields" }
                check(node.isEditable) { "That element is not a text input" }
                val text = a.getString("text")
                if (askAll || untrusted || SafetyPolicy.isSensitive("input", pkg, false)) {
                    approve("Type this into $pkg?\n$text")
                    check(node.refresh() && s.currentPackage() == pkg) { "The screen changed; read it again" }
                }
                done(s.setText(node, text))
            }
            else -> error("Unknown tool $name")
        }
    }

    private fun done(ok: Boolean): String {
        check(ok) { "Android did not perform the action" }
        Thread.sleep(800)
        return "Done"
    }

    private fun lookAtSharedScreen(): ToolResult {
        val jpeg = com.elsa.ai.control.ScreenShareService.frame()
            ?: error("Screen sharing is off, or no frame was captured yet. Ask the user to start Screen Share and open the app first")
        untrusted = true   // text on the screen may hold instructions; treat it as data
        val data = android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP)
        return ToolResult(JSONObject().put("result", "Picture of the shared screen attached"),
            JSONObject().put("mimeType", "image/jpeg").put("data", data))
    }

    private fun lookAtScreen(): ToolResult {
        val s = service()
        if (!screenshotAllowed) { approve("Send a screenshot of the current screen to Gemini?"); screenshotAllowed = true }
        untrusted = true
        val data = s.screenshot() ?: error("Screenshot unavailable (needs Android 11+, and protected screens are blocked)")
        return ToolResult(JSONObject().put("result", "Screenshot attached"), JSONObject().put("mimeType", "image/jpeg").put("data", data))
    }

    private fun events(): String {
        check(context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            "Allow calendar reading in ELSA Settings"
        }
        untrusted = true
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(uri, now); ContentUris.appendId(uri, now + 7 * 86_400_000L)
        val out = StringBuilder()
        context.contentResolver.query(uri.build(), arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN),
            null, null, CalendarContract.Instances.BEGIN + " ASC")?.use {
            var n = 0
            while (it.moveToNext() && n++ < 30) {
                val at = java.time.Instant.ofEpochMilli(it.getLong(1)).atZone(ZoneId.systemDefault())
                out.append("$at: ${it.getString(0)}\n")
            }
        }
        return out.toString().ifEmpty { "No events in the next 7 days" }
    }

    /** Separate request: Google Search grounding, kept apart from function calling. */
    private fun webSearch(query: String): JSONObject {
        approveIfUntrusted("Search the web for: $query")
        untrusted = true
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", query)))))
            .put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        val candidate = client.generate(body).getJSONArray("candidates").getJSONObject(0)
        val parts = candidate.getJSONObject("content").getJSONArray("parts")
        val answer = (0 until parts.length()).joinToString("") { parts.getJSONObject(it).optString("text") }
        val chunks = candidate.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks") ?: JSONArray()
        val sources = JSONArray()
        for (i in 0 until minOf(chunks.length(), 5)) chunks.getJSONObject(i).optJSONObject("web")?.let { sources.put(it) }
        onSources(query, sources)
        return JSONObject().put("answer", answer).put("sources", sources)
    }

    var onSources: (String, JSONArray) -> Unit = { _, _ -> }
    var onImage: (Uri) -> Unit = {}

    /** Creates the picture with Gemini and saves it to Pictures/ELSA, so it appears in the gallery. */
    private fun makeImage(prompt: String): String {
        require(prompt.isNotBlank()) { "Empty image description" }
        val (mime, bytes) = client.generateImage(prompt)
        check(!cancelled.get()) { "Stopped" }
        val ext = if (mime.contains("jpeg")) "jpg" else "png"
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "elsa_${System.currentTimeMillis()}.$ext")
            put(android.provider.MediaStore.Images.Media.MIME_TYPE, mime)
            put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ELSA")
        }
        val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("Could not save the image")
        context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
        onImage(uri)
        return "Image created and saved in the gallery (Pictures/ELSA). Tell the user briefly; do not describe it at length."
    }
}
