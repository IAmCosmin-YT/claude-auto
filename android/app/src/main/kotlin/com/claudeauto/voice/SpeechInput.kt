package com.claudeauto.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.media.CarAudioRecord
import androidx.core.content.ContextCompat
import com.claudeauto.core.CarDiag
import com.claudeauto.core.MicSource
import com.claudeauto.core.Settings
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.sqrt

/** Callbacks from one dictation. All are delivered on the main thread. */
interface SpeechCallbacks {
    fun onReady(source: String)
    fun onPartial(text: String)
    fun onLevel(level: Float) // 0..1
    fun onFinal(text: String)
    fun onError(message: String)
}

/**
 * Android speech recognition.
 *
 * In the car the audio comes from the car's microphone through the Car App Library
 * ([CarAudioRecord], car API 5+). It is streamed into Android's SpeechRecognizer via
 * EXTRA_AUDIO_SOURCE (Android 13+), and end-of-speech is detected locally from the PCM energy.
 * If the car microphone delivers no audio, or the recognizer refuses the stream, dictation falls
 * back to the phone microphone by itself. Every dictation takes audio focus first, so music pauses.
 * What happened is written to [CarDiag] for later diagnosis (never the words themselves).
 */
class SpeechInput(private val context: Context, private val settings: Settings) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var pumpThread: Thread? = null
    @Volatile private var pumping = false
    private var callbacks: SpeechCallbacks? = null
    private var lastPartial = ""
    private var delivered = false
    /** Incremented per attempt; callbacks from an abandoned attempt are ignored. */
    private var session = 0
    private var startedAt = 0L
    private var pipeMode = false
    private var carMode = false
    private var focusHeld = false
    /** Our copy of the pipe's read end: it must stay open until the speech service has received it. */
    private var readEnd: ParcelFileDescriptor? = null
    @Volatile private var bytesIn = 0L
    @Volatile private var peak = 0f
    var lastSource: String = ""
        private set

    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS) { focusHeld = false; finishNow() } }
        .build()

    fun hasPermission() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun isAvailable() = SpeechRecognizer.isRecognitionAvailable(context)

    /**
     * Starts a dictation. [carContext] is given when called from the Android Auto screen.
     * [pipeTest] runs the car's streaming path with the phone microphone, to check on the phone
     * that the speech service accepts streamed audio.
     */
    fun start(carContext: CarContext?, cb: SpeechCallbacks, pipeTest: Boolean = false) {
        cancel()
        callbacks = cb
        lastPartial = ""
        delivered = false
        if (!hasPermission()) { fail("Microphone permission is off. Open Claude Auto on the phone to allow it.", "no RECORD_AUDIO permission"); return }
        if (!isAvailable()) { fail("No speech recognition service on this phone. Install or enable Speech Services by Google.", "no recognition service"); return }
        takeFocus()
        val pref = settings.value.micSource
        val api = carContext?.carAppApiLevel ?: 0
        val carCapable = carContext != null && api >= 5 && Build.VERSION.SDK_INT >= 33
        CarDiag.note("mic", "start: car=${carContext != null} carApi=$api android=${Build.VERSION.SDK_INT} pref=$pref service=${recognitionService()}")
        when {
            pipeTest && Build.VERSION.SDK_INT >= 33 -> runCatching { startPiped(PhonePcm(), "Phone microphone (streamed test)", car = false) }
                .onFailure { CarDiag.note("mic", "streamed test failed to start: $it"); startWithPhoneMic() }
            pref != MicSource.PHONE && carCapable -> runCatching { startPiped(CarPcm(carContext!!), "Car microphone", car = true) }
                .onFailure {
                    Log.w(TAG, "Car microphone unavailable, falling back to phone mic", it)
                    CarDiag.note("mic", "car microphone failed to open: $it")
                    stopPump()
                    startWithPhoneMic()
                }
            else -> {
                if (carContext != null) CarDiag.note("mic", if (pref == MicSource.PHONE) "phone mic chosen in settings" else "car mic needs car API 5 + Android 13 (have $api / ${Build.VERSION.SDK_INT})")
                startWithPhoneMic()
            }
        }
    }

    private fun recognitionService(): String =
        android.provider.Settings.Secure.getString(context.contentResolver, "voice_recognition_service")?.substringBefore('/') ?: "default"

    private fun takeFocus() {
        if (focusHeld) return
        val r = audio.requestAudioFocus(focus)
        focusHeld = r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        CarDiag.note("mic", "audio focus ${when (r) { AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> "granted"; AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> "delayed"; else -> "refused" }}")
    }

    private fun releaseFocus() {
        if (!focusHeld) return
        focusHeld = false
        audio.abandonAudioFocusRequest(focus)
    }

    private fun baseIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.value.language.tag)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, settings.value.language.tag)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        // No silence-length extras: Google's service applies them to the silence *before* speech
        // too and gives up after ~1.5 s. Its own endpointing (phone mic) or ours (streamed) is used.
    }

    private fun startWithPhoneMic() {
        session++
        pipeMode = false; carMode = false
        startedAt = SystemClock.elapsedRealtime()
        lastSource = "Phone microphone"
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(listener(session, useRms = true))
        r.startListening(baseIntent())
        callbacks?.onReady(lastSource)
    }

    /** A 16-bit mono PCM stream that is fed to the recognizer through a pipe. */
    private interface Pcm {
        val rate: Int
        val bufferSize: Int
        fun start()
        fun read(buf: ByteArray): Int
        fun stop()
    }

    private class CarPcm(carContext: CarContext) : Pcm {
        @android.annotation.SuppressLint("MissingPermission") // checked in start()
        private val record = CarAudioRecord.create(carContext)
        override val rate = CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE
        override val bufferSize = CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE
        override fun start() = record.startRecording()
        override fun read(buf: ByteArray) = record.read(buf, 0, buf.size)
        override fun stop() { runCatching { record.stopRecording() } }
    }

    private class PhonePcm : Pcm {
        override val rate = 16000
        override val bufferSize = 1280
        @android.annotation.SuppressLint("MissingPermission") // checked in start()
        private val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            max(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 4096))
        override fun start() = record.startRecording()
        override fun read(buf: ByteArray) = record.read(buf, 0, buf.size)
        override fun stop() { runCatching { record.stop() }; runCatching { record.release() } }
    }

    private fun startPiped(pcm: Pcm, source: String, car: Boolean) {
        session++
        val id = session
        pipeMode = true; carMode = car
        bytesIn = 0; peak = 0f
        val pipe = ParcelFileDescriptor.createPipe()
        val read = pipe[0]
        val write = pipe[1]
        val intent = baseIntent().apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, pcm.rate)
        }
        pcm.start()
        lastSource = source
        startedAt = SystemClock.elapsedRealtime()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(listener(id, useRms = false))
        r.startListening(intent)
        readEnd = read // closed once the service is ready (startListening hands it over asynchronously)
        pumping = true
        pumpThread = Thread({ pump(id, pcm, write) }, "mic-pump").apply { start() }
        CarDiag.note("mic", "$source opened (${pcm.rate} Hz)")
        callbacks?.onReady(lastSource)
    }

    /** Copies PCM into the recognizer, reports levels and ends the stream after trailing silence. */
    private fun pump(id: Int, pcm: Pcm, out: ParcelFileDescriptor) {
        val buf = ByteArray(pcm.bufferSize)
        var heardSpeech = false
        var silentMs = 0L
        var totalMs = 0L
        var noise = 0.01f
        var nonZero = false
        var reason = "stopped"
        try {
            FileOutputStream(out.fileDescriptor).use { os ->
                while (pumping) {
                    val n = pcm.read(buf)
                    if (n <= 0) { reason = "microphone returned $n"; break }
                    os.write(buf, 0, n)
                    bytesIn += n
                    var sum = 0.0
                    val samples = n / 2
                    for (i in 0 until samples) {
                        val s = ((buf[2 * i].toInt() and 0xff) or (buf[2 * i + 1].toInt() shl 8)).toShort().toInt()
                        if (s != 0) nonZero = true
                        sum += (s / 32768.0).let { it * it }
                    }
                    val rms = sqrt(sum / samples.coerceAtLeast(1)).toFloat()
                    if (rms > peak) peak = rms
                    val chunkMs = samples * 1000L / pcm.rate
                    totalMs += chunkMs
                    if (!heardSpeech) noise = noise * 0.95f + rms * 0.05f
                    val speaking = rms > (noise * 2.6f).coerceAtLeast(0.02f)
                    if (speaking) { heardSpeech = true; silentMs = 0 } else silentMs += chunkMs
                    val level = (rms * 6f).coerceIn(0f, 1f)
                    main.post { if (id == session) callbacks?.onLevel(level) }
                    if (!nonZero && totalMs >= DEAD_MIC_MS) { reason = "dead"; break }
                    val endSilence = if (heardSpeech) END_SILENCE_MS else NO_SPEECH_MS
                    if (silentMs > endSilence) { reason = if (heardSpeech) "end of speech" else "no speech"; break }
                    if (totalMs > MAX_DICTATION_MS) { reason = "time limit"; break }
                }
            }
        } catch (e: Exception) {
            reason = "pump error: ${e.message}"
            Log.w(TAG, "audio pump ended: ${e.message}")
        } finally {
            pcm.stop()
            runCatching { out.close() } // EOF tells the recognizer the utterance is complete
            pumping = false
        }
        val summary = "stream ended ($reason) after ${totalMs} ms, ${bytesIn / 1024} KB, peak level ${"%.3f".format(peak)}"
        main.post {
            CarDiag.note("mic", summary)
            if (reason == "dead" && id == session && !delivered) fallBack("car microphone sent only silence")
        }
    }

    /** Abandons the streamed attempt and listens with the phone microphone instead. */
    private fun fallBack(why: String) {
        if (!carMode) return
        CarDiag.note("mic", "falling back to the phone microphone: $why")
        stopPump(); closeReadEnd()
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
        startWithPhoneMic()
    }

    private fun listener(id: Int, useRms: Boolean) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (id != session) return
            closeReadEnd()
            CarDiag.note("mic", "recognizer ready ($lastSource)")
        }
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) {
            if (id != session || !useRms) return
            val level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            if (level > peak) peak = level
            callbacks?.onLevel(level)
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onError(error: Int) {
            if (id != session) return
            val early = SystemClock.elapsedRealtime() - startedAt < EARLY_ERROR_MS
            CarDiag.note("mic", "recognizer error $error (${errorName(error)}) from $lastSource after ${SystemClock.elapsedRealtime() - startedAt} ms")
            if (carMode && !delivered && lastPartial.isBlank() && (early || error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_AUDIO)) {
                fallBack("speech service refused the car audio stream (${errorName(error)})"); return
            }
            stopPump(); closeReadEnd()
            if (delivered) return
            if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) && lastPartial.isNotBlank()) {
                deliver(lastPartial); return
            }
            fail(describe(error), "error ${errorName(error)}")
        }
        override fun onResults(results: Bundle?) {
            if (id != session) return
            stopPump(); closeReadEnd()
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            deliver(text.ifBlank { lastPartial })
        }
        override fun onPartialResults(partialResults: Bundle?) {
            if (id != session) return
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) { lastPartial = text; callbacks?.onPartial(text) }
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun deliver(text: String) {
        if (delivered) return
        if (text.isBlank()) { fail("I didn't catch that.", "nothing recognised"); return }
        delivered = true
        releaseFocus()
        CarDiag.micState("OK: ${text.trim().split(Regex("\\s+")).size} words from $lastSource")
        callbacks?.onFinal(text.trim())
    }

    private fun fail(message: String, diag: String) {
        if (delivered) return
        delivered = true
        releaseFocus()
        CarDiag.micState("Failed: $diag ($lastSource, peak level ${"%.2f".format(peak)})")
        callbacks?.onError(message)
    }

    /** Ends listening now and keeps what was heard. */
    fun finishNow() {
        if (pumping) stopPump() else recognizer?.stopListening()
    }

    fun cancel() {
        session++
        stopPump(); closeReadEnd()
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
        delivered = true
        releaseFocus()
    }

    private fun stopPump() {
        pumping = false
    }

    private fun closeReadEnd() {
        readEnd?.let { runCatching { it.close() } }
        readEnd = null
    }

    private fun errorName(error: Int) = when (error) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network timeout"
        SpeechRecognizer.ERROR_NETWORK -> "network"
        SpeechRecognizer.ERROR_AUDIO -> "audio"
        SpeechRecognizer.ERROR_SERVER -> "server"
        SpeechRecognizer.ERROR_CLIENT -> "client"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "speech timeout"
        SpeechRecognizer.ERROR_NO_MATCH -> "no match"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permissions"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "too many requests"
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "server disconnected"
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "language not supported"
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language unavailable"
        else -> "code $error"
    }

    private fun describe(error: Int) = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I didn't catch that."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs a network connection."
        SpeechRecognizer.ERROR_AUDIO -> "The microphone could not be opened."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is off."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognition is busy, try again."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "${settings.value.language.label} speech recognition isn't installed on this phone."
        else -> "Speech recognition error $error."
    }

    private companion object {
        const val TAG = "SpeechInput"
        const val END_SILENCE_MS = 1300L
        const val NO_SPEECH_MS = 7000L
        const val MAX_DICTATION_MS = 45_000L
        /** All-zero audio for this long means the microphone isn't really delivering sound. */
        const val DEAD_MIC_MS = 2000L
        /** A recognizer error this soon after a streamed start means it refused the stream. */
        const val EARLY_ERROR_MS = 1500L
    }
}
