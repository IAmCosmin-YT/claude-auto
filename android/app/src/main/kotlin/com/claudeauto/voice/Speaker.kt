package com.claudeauto.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.claudeauto.core.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Text-to-speech for Claude's replies. Audio uses the assistant usage so Android Auto plays it
 * through the car speakers and ducks music. Word-boundary callbacks drive the mascot's mouth.
 */
class Speaker(private val context: Context, private val settings: Settings) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attrs)
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS) stop() }
        .build()

    private var tts: TextToSpeech? = null
    @Volatile private var ready = false
    private val pending = mutableListOf<String>()
    private val ids = AtomicInteger()
    private val queued = AtomicInteger()

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /** Uptime (ms) of the last word boundary; the renderer opens the mouth right after it. */
    @Volatile var lastWordAt = 0L
        private set
    @Volatile var lastWordLength = 0
        private set

    @Volatile var initError: String = ""
        private set

    init { create() }

    private fun create() {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ready = true
                tts?.setAudioAttributes(attrs)
                tts?.setOnUtteranceProgressListener(listener)
                applyVoice()
                synchronized(pending) { pending.forEach { speak(it, flush = false) }; pending.clear() }
            } else {
                initError = "Text-to-speech engine failed to start"
            }
        }
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) { _speaking.value = true }
        override fun onDone(utteranceId: String?) { finishOne() }
        @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { finishOne() }
        override fun onError(utteranceId: String?, errorCode: Int) { finishOne() }
        override fun onStop(utteranceId: String?, interrupted: Boolean) { finishOne() }
        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            lastWordAt = android.os.SystemClock.uptimeMillis()
            lastWordLength = end - start
        }
    }

    private fun finishOne() {
        if (queued.decrementAndGet() <= 0) {
            queued.set(0)
            _speaking.value = false
            audio.abandonAudioFocusRequest(focus)
        }
    }

    fun applyVoice() {
        val t = tts ?: return
        if (!ready) return
        val s = settings.value
        val locale = Locale.forLanguageTag(s.language.tag)
        t.language = locale
        t.setSpeechRate(s.ttsRate)
        t.setPitch(s.ttsPitch)
        val chosen = runCatching { t.voices }.getOrNull()?.firstOrNull { it.name == s.ttsVoice }
        if (chosen != null && chosen.locale.language == locale.language) t.voice = chosen
    }

    /** Voices for the selected language, best quality first (offline ones preferred for the car). */
    fun voices(): List<Voice> {
        val t = tts ?: return emptyList()
        val lang = Locale.forLanguageTag(settings.value.language.tag).language
        return runCatching { t.voices }.getOrNull().orEmpty()
            .filter { it.locale.language == lang && !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.isNetworkConnectionRequired }.thenBy { it.name })
    }

    fun speak(text: String, flush: Boolean = true) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val t = tts
        if (t == null || !ready) { synchronized(pending) { pending += clean }; return }
        audio.requestAudioFocus(focus)
        val chunks = chunk(clean)
        if (flush) { t.stop(); queued.set(0) }
        chunks.forEachIndexed { i, c ->
            queued.incrementAndGet()
            val mode = if (flush && i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            t.speak(c, mode, Bundle(), "u${ids.incrementAndGet()}")
        }
    }

    fun stop() {
        tts?.stop()
        queued.set(0)
        _speaking.value = false
        audio.abandonAudioFocusRequest(focus)
    }

    fun shutdown() { tts?.shutdown(); tts = null; ready = false }

    private fun chunk(s: String): List<String> {
        val max = TextToSpeech.getMaxSpeechInputLength() - 10
        if (s.length <= max) return listOf(s)
        val out = mutableListOf<String>()
        var rest = s
        while (rest.length > max) {
            val cut = rest.lastIndexOf(". ", max).takeIf { it > 0 }?.plus(1) ?: max
            out += rest.substring(0, cut)
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }
}
