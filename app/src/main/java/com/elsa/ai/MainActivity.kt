package com.elsa.ai

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.util.Linkify
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.widget.*
import com.elsa.ai.control.ScreenShareService
import com.elsa.ai.ui.AvatarView
import com.elsa.ai.ui.Confirm
import com.elsa.ai.ui.applySystemInsets
import com.elsa.ai.voice.ElsaService
import com.elsa.ai.voice.Listener
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.util.zip.ZipInputStream

class MainActivity : Activity() {
    private lateinit var listener: Listener
    private lateinit var avatar: AvatarView
    private lateinit var status: TextView
    private lateinit var chat: LinearLayout
    private lateinit var input: EditText
    private var attachment: JSONObject? = null
    private var photo: Uri? = null
    private var visible = false
    private var errors = 0
    /** Set by Stop and saved, so reopening the app does not turn the mic on again. */
    private var halted
        get() = Elsa.prefs.bool("halted")
        set(value) = Elsa.prefs.put("halted", value)
    private val wakeRestart = Runnable { if (!listener.active) listen(true) }
    private var shown: List<Elsa.Line> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Elsa.init(this)
        photo = savedInstanceState?.getString("photo")?.let(Uri::parse)
        setContentView(R.layout.activity_main)
        findViewById<View>(R.id.root).applySystemInsets()
        listener = Listener(this, Elsa.prefs)
        avatar = findViewById(R.id.avatar)
        status = findViewById(R.id.status)
        chat = findViewById(R.id.chat)
        input = findViewById(R.id.input)

        findViewById<View>(R.id.settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.send).setOnClickListener {
            val text = input.text.toString().trim()
            if ((text.isNotEmpty() || attachment != null) && !Elsa.busy) { halted = false; input.setText(""); submit(text) }
        }
        findViewById<View>(R.id.mic).setOnClickListener {
            halted = false
            errors = 0
            startBackground()
            if (!hasMic()) requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            else { Elsa.speaker.stop(); listen(wakeOnly = false) }
        }
        findViewById<View>(R.id.stop).setOnClickListener {
            halted = true; status.removeCallbacks(wakeRestart); listener.stop()
            stopService(Intent(this, ElsaService::class.java)); attachment = null; Elsa.stop(); render()
        }
        findViewById<View>(R.id.attach).setOnClickListener { chooseAttachment() }

        // ---- New interface: tiles, Super Agent switch, bottom navigation ----
        findViewById<View>(R.id.menu).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.camera).setOnClickListener {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            } else takePhoto()
        }
        findViewById<View>(R.id.navHome).setOnClickListener { showPage(false) }
        findViewById<View>(R.id.navChat).setOnClickListener { showPage(true) }
        findViewById<View>(R.id.navProfile).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        findViewById<View>(R.id.tileImage).setOnClickListener {
            showPage(true)
            input.setText("Create an image of ")
            input.requestFocus()
            input.setSelection(input.text.length)
        }
        findViewById<View>(R.id.tileCode).setOnClickListener {
            showPage(true)
            input.setText("Write code for: ")
            input.requestFocus()
            input.setSelection(input.text.length)
        }
        findViewById<View>(R.id.tileScreen).setOnClickListener {
            Elsa.prefs.put("screen", true)
            superAgent.isChecked = true
            Toast.makeText(this, "ELSA को Accessibility में चालू करें", Toast.LENGTH_LONG).show()
            startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<View>(R.id.tileCall).setOnClickListener {
            showPage(true)
            Elsa.prefs.put("continuous", true)
            findViewById<View>(R.id.mic).performClick()
        }

        superAgent = findViewById(R.id.superAgent)
        superAgent.isChecked = Elsa.prefs.bool("screen")
        superAgent.setOnCheckedChangeListener { _, on -> Elsa.prefs.put("screen", on) }
        findViewById<View>(R.id.shareBtn).setOnClickListener {
            if (ScreenShareService.active) {
                startService(Intent(this, ScreenShareService::class.java).setAction("com.elsa.ai.STOP_SHARE"))
                it.postDelayed({ updateShare() }, 500)
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Share your screen with ELSA?")
                    .setMessage("ELSA will keep a few recent pictures of your screen in memory. A picture is sent to Google Gemini only when you ask about your screen. Do not use this on banking, passwords or private chats.")
                    .setPositiveButton("Continue") { _, _ ->
                        val mpm = getSystemService(android.media.projection.MediaProjectionManager::class.java)
                        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_SHARE)
                    }
                    .setNegativeButton("Cancel", null).show()
            }
        }
        showPage(false)
    }

    private fun updateShare() {
        findViewById<TextView>(R.id.shareBtn).text =
            if (ScreenShareService.active) "⏹ Stop Screen Share" else "📲 Start Screen Share"
    }

    private lateinit var superAgent: Switch

    /** Home page (avatar and tiles) or Chat page (conversation). */
    private fun showPage(chatPage: Boolean) {
        findViewById<View>(R.id.homePage).visibility = if (chatPage) View.GONE else View.VISIBLE
        findViewById<View>(R.id.scroll).visibility = if (chatPage) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.navHome).setTextColor(getColor(if (chatPage) R.color.muted else R.color.cyan))
        findViewById<TextView>(R.id.navChat).setTextColor(getColor(if (chatPage) R.color.cyan else R.color.muted))
        if (chatPage) findViewById<ScrollView>(R.id.scroll).post { findViewById<ScrollView>(R.id.scroll).fullScroll(View.FOCUS_DOWN) }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        photo?.let { outState.putString("photo", it.toString()) }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        Elsa.visible = true
        ElsaService.instance?.pause()
        errors = 0
        startBackground()
        Confirm.activity = WeakReference(this)
        superAgent.isChecked = Elsa.prefs.bool("screen")
        updateShare()
        if (intent?.getBooleanExtra("ask", false) == true) { intent.removeExtra("ask"); Elsa.listenOnOpen = true }
        Elsa.onChange = { render() }
        Elsa.onReplyFinished = { if (Elsa.prefs.bool("continuous")) listen(false) else idleWake() }
        render()
        if (Elsa.listenOnOpen) {
            Elsa.listenOnOpen = false
            status.postDelayed({ listen(false) }, 500)
        } else idleWake()
    }

    override fun onPause() {
        visible = false
        Elsa.visible = false
        status.removeCallbacks(wakeRestart)
        listener.stop()
        super.onPause()
    }

    override fun onDestroy() {
        Elsa.onChange = {}
        Elsa.onReplyFinished = {}
        super.onDestroy()
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun submit(text: String) {
        showPage(true)
        val a = attachment
        attachment = null
        Elsa.send(text.ifEmpty { "Describe what is in this attachment." }, a)
    }

    private fun startBackground() {
        val service = Intent(this, ElsaService::class.java)
        if (!halted && Elsa.prefs.bool("background") && hasMic()) startForegroundService(service)
        else stopService(service)
    }

    /** Listening happens only while ELSA is on screen. */
    private fun listen(wakeOnly: Boolean) {
        if (!visible || halted || !hasMic() || Elsa.busy || Elsa.speaking) return
        status.removeCallbacks(wakeRestart)
        listener.start(onText = { heard ->
            if (!wakeOnly) submit(heard)
            else {
                val match = Elsa.WAKE.find(heard)
                if (match != null) {
                    val command = heard.substring(match.range.last + 1).trim(' ', ',', '.')
                    if (command.isEmpty()) listen(false) else submit(command)
                }
            }
        }, onEnd = { error ->
            errors = if (error == null) 0 else errors + 1
            if (error != null && !wakeOnly) Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
            render()
            if (!listener.active) idleWake()
        })
        render()
    }

    private fun idleWake() {
        status.removeCallbacks(wakeRestart)
        // Give up after 3 errors in a row; the mic button starts it again.
        if (halted || errors >= 3 || !Elsa.prefs.bool("wake")) return
        status.postDelayed(wakeRestart, 1500L + errors * 5000L)
    }

    private fun render() {
        avatar.state = when {
            listener.active -> AvatarView.State.LISTENING
            Elsa.busy -> AvatarView.State.THINKING
            Elsa.speaking -> AvatarView.State.SPEAKING
            else -> AvatarView.State.IDLE
        }
        status.text = when {
            attachment != null && !Elsa.busy -> "📎 Attached. Type your question and press Send."
            listener.active -> "● Listening…"
            Elsa.busy -> "Thinking…"
            Elsa.speaking -> "♪ Speaking…"
            Elsa.prefs.bool("connected") -> "Ready"
            else -> "Connect Gemini in Settings"
        }
        if (shown == Elsa.lines) return
        shown = Elsa.lines.toList()
        chat.removeAllViews()
        val d = resources.displayMetrics.density
        for (line in shown) {
            val mine = line.who == "You"
            val bubble = TextView(this).apply {
                text = if (mine) line.text else "${line.who}: ${line.text}"
                setTextColor(getColor(R.color.text))
                textSize = 16f
                setBackgroundResource(R.drawable.bg_field)
                val p = (12 * d).toInt()
                setPadding(p, p, p, p)
                setTextIsSelectable(true)
                if (line.who == "Sources") Linkify.addLinks(this, Linkify.WEB_URLS)
            }
            chat.addView(bubble, LinearLayout.LayoutParams(-2, -2).apply {
                gravity = if (mine) Gravity.END else Gravity.START
                topMargin = (8 * d).toInt()
                if (mine) marginStart = (48 * d).toInt() else marginEnd = (24 * d).toInt()
            })
            line.image?.let { uri ->
                val pic = ImageView(this).apply {
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    maxHeight = (360 * d).toInt()
                    runCatching { setImageURI(uri) }
                    setOnClickListener {
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                    }
                }
                chat.addView(pic, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * d).toInt() })
            }
        }
        val scroll = findViewById<ScrollView>(R.id.scroll)
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun chooseAttachment() {
        AlertDialog.Builder(this).setItems(arrayOf("Take a photo", "Choose file, video, code or ZIP")) { _, which ->
            if (which == 1) {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_FILE)
            } else if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            } else takePhoto()
        }.show()
    }

    private fun takePhoto() {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "elsa_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        }
        photo = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        runCatching {
            startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, photo), REQ_PHOTO)
        }.onFailure { Toast.makeText(this, "No camera app found", Toast.LENGTH_SHORT).show() }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (results.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            if (code == REQ_CAMERA) Toast.makeText(this, "Allow Camera in phone Settings > Apps > ELSA > Permissions", Toast.LENGTH_LONG).show()
            return
        }
        if (code == REQ_CAMERA) takePhoto()
        if (code == REQ_MIC) listen(false)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_SHARE) {
            if (resultCode == RESULT_OK && data != null) {
                startForegroundService(Intent(this, ScreenShareService::class.java)
                    .putExtra(ScreenShareService.EXTRA_CODE, resultCode)
                    .putExtra(ScreenShareService.EXTRA_DATA, data))
                Toast.makeText(this, "Screen Share on. Open an app, then tap \"Ask ELSA\" in the notification.", Toast.LENGTH_LONG).show()
                findViewById<View>(R.id.shareBtn).postDelayed({ updateShare() }, 800)
            }
            return
        }
        val uri = when (requestCode) { REQ_PHOTO -> photo; REQ_FILE -> data?.data; else -> null } ?: return
        if (resultCode != RESULT_OK) {
            if (requestCode == REQ_PHOTO) contentResolver.delete(uri, null, null)
            return
        }
        Thread {
            val result = runCatching { load(uri) }
            runOnUiThread {
                result.onSuccess {
                    attachment = it
                    Toast.makeText(this, "File attached. Press Send.", Toast.LENGTH_LONG).show()
                    render()
                }
                    .onFailure { Toast.makeText(this, it.message ?: "Cannot read file", Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    private fun load(uri: Uri): JSONObject {
        var mime = contentResolver.getType(uri) ?: "text/plain"
        val bytes: ByteArray
        if (mime.startsWith("image/")) {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
                val side = maxOf(info.size.width, info.size.height)
                if (side > 1600) decoder.setTargetSampleSize((side + 1599) / 1600)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
            mime = "image/jpeg"
        } else if (mime.startsWith("video/")) {
            // Sent inline, so the whole request must stay under Gemini's 20 MB limit (base64 adds a third).
            val out = ByteArrayOutputStream()
            contentResolver.openInputStream(uri)!!.use { stream ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    require(out.size() <= MAX_VIDEO) { "Video is larger than 12 MB. Send a shorter clip." }
                }
            }
            bytes = out.toByteArray()
        } else {
            val out = ByteArrayOutputStream()
            contentResolver.openInputStream(uri)!!.use { stream ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    require(out.size() <= 10_000_000) { "File is larger than 10 MB" }
                }
            }
            val raw = out.toByteArray()
            // A ZIP file starts with "PK" 03 04, whatever type the file manager reports.
            val zip = raw.size > 4 && raw[0] == 'P'.code.toByte() && raw[1] == 'K'.code.toByte() &&
                raw[2] == 3.toByte() && raw[3] == 4.toByte()
            if (mime == "application/pdf") bytes = raw
            else {
                bytes = if (zip) unzipText(raw) else raw
                require(!bytes.contains(0.toByte())) { "ELSA cannot read this file type" }
                mime = "text/plain"
            }
        }
        return JSONObject().put("mimeType", mime).put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
    }

    /** Joins the text files of a ZIP (for example a code project) into one text attachment. */
    private fun unzipText(zip: ByteArray): ByteArray {
        val out = StringBuilder()
        val skipped = mutableListOf<String>()
        var unpacked = 0L
        ZipInputStream(ByteArrayInputStream(zip)).use { stream ->
            val buf = ByteArray(8192)
            while (true) {
                val entry = stream.nextEntry ?: break
                if (entry.isDirectory) continue
                val data = ByteArrayOutputStream()
                var size = 0L
                while (true) {
                    val n = stream.read(buf)
                    if (n < 0) break
                    size += n
                    unpacked += n
                    require(unpacked <= 50_000_000) { "ZIP is too large when unpacked" }
                    if (size <= MAX_ENTRY) data.write(buf, 0, n)
                }
                val file = entry.name.substringAfterLast('/')
                // Key and password files are never sent.
                val secret = file.startsWith(".env") || file == "local.properties" ||
                    file.endsWith(".jks") || file.endsWith(".keystore")
                val bytes = data.toByteArray()
                if (secret || size > MAX_ENTRY || bytes.contains(0.toByte()) || out.length + bytes.size > MAX_TOTAL) {
                    if (skipped.size < 50) skipped += entry.name
                    continue
                }
                out.append("\n===== ").append(entry.name).append(" =====\n").append(String(bytes))
            }
        }
        require(out.isNotEmpty()) { "No readable text files in this ZIP" }
        if (skipped.isNotEmpty()) out.append("\nNot included: ").append(skipped.joinToString(", "))
        return out.toString().toByteArray()
    }

    private companion object {
        const val MAX_VIDEO = 12_000_000
        const val MAX_ENTRY = 200_000
        const val MAX_TOTAL = 600_000
        const val REQ_MIC = 1
        const val REQ_CAMERA = 2
        const val REQ_FILE = 3
        const val REQ_PHOTO = 4
        const val REQ_SHARE = 5
    }
}
