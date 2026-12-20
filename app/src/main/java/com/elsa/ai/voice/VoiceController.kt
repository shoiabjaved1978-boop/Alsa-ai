package com.elsa.ai.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.elsa.ai.data.Prefs
import java.util.Locale

/** Text-to-speech. Lives for the whole process so replies play over other apps. */
class Speaker(context: Context, private val prefs: Prefs) {
    var onSpeaking: (Boolean) -> Unit = {}
    var onReady: () -> Unit = {}
    private var ready = false
    private var waiting: String? = null
    private lateinit var tts: TextToSpeech

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            ready = status == TextToSpeech.SUCCESS
            if (!ready) return@TextToSpeech
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = onSpeaking(true)
                override fun onDone(id: String?) { if (id == LAST) onSpeaking(false) }
                @Deprecated("Deprecated in Java") override fun onError(id: String?) = onSpeaking(false)
            })
            onReady()
            waiting?.let { speak(it) }
            waiting = null
        }
    }

    fun voices(): List<Voice> = if (!ready) emptyList() else
        runCatching { tts.voices.filter { it.locale.language in listOf("en", "hi", "ur") }.sortedBy { it.name } }.getOrDefault(emptyList())

    fun speak(text: String) {
        if (!ready) { waiting = text; return }
        val clean = text.replace(Regex("```[\\s\\S]*?```"), " code shown on screen. ").replace(Regex("[*_#`]"), "")
        val language = when {
            clean.any { it in 'ऀ'..'ॿ' } -> Locale.forLanguageTag("hi-IN")
            clean.any { it in '؀'..'ۿ' } -> Locale.forLanguageTag("ur-PK")
            else -> Locale.forLanguageTag("en-US")
        }
        tts.language = language
        // Android exposes no gender field, so the user picks a female voice in Settings.
        voices().firstOrNull { it.name == prefs.str("voice") && it.locale.language == language.language }?.let { tts.voice = it }
        tts.setPitch(1.1f)
        val chunks = clean.chunked(3000)
        chunks.forEachIndexed { i, chunk ->
            tts.speak(chunk, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null,
                if (i == chunks.lastIndex) LAST else "part$i")
        }
    }

    fun stop() { waiting = null; if (ready) tts.stop(); onSpeaking(false) }

    private companion object { const val LAST = "last" }
}

/** Speech-to-text. Main thread only. */
class Listener(private val context: Context, private val prefs: Prefs) {
    private var recognizer: SpeechRecognizer? = null
    var active = false
        private set

    fun start(onText: (String) -> Unit, onEnd: (String?) -> Unit) {
        stop()
        if (!SpeechRecognizer.isRecognitionAvailable(context)) { onEnd("No speech recognition service on this phone"); return }
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        active = true
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                if (recognizer !== r) return
                val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                stop(); onEnd(null)
                if (text.isNotBlank()) onText(text)
            }
            override fun onError(error: Int) {
                if (recognizer !== r) return
                stop()
                onEnd(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) null
                      else "Speech recognition error $error")
            }
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(p: Bundle?) {}
            override fun onEvent(type: Int, p: Bundle?) {}
        })
        r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, prefs.language))
    }

    fun stop() {
        active = false
        val r = recognizer
        recognizer = null
        r?.destroy()
    }
}
