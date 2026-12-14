package com.claudeauto.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.media.CarAudioRecord
import androidx.core.content.ContextCompat
import com.claudeauto.core.MicSource
import com.claudeauto.core.Settings
import java.io.FileOutputStream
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
 * Elsewhere (or if the car path fails) the recognizer records the phone microphone itself.
 */
class SpeechInput(private val context: Context, private val settings: Settings) {
    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var carThread: Thread? = null
    @Volatile private var carRunning = false
    private var callbacks: SpeechCallbacks? = null
    private var lastPartial = ""
    private var delivered = false
    var lastSource: String = ""
        private set

    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS) stopCarAudio() }
        .build()

    fun hasPermission() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun isAvailable() = SpeechRecognizer.isRecognitionAvailable(context)

    /** Starts a dictation. [carContext] is given when called from the Android Auto screen. */
    fun start(carContext: CarContext?, cb: SpeechCallbacks) {
        cancel()
        callbacks = cb
        lastPartial = ""
        delivered = false
        if (!hasPermission()) { cb.onError("Microphone permission is off. Open Claude Auto on the phone to allow it."); return }
        if (!isAvailable()) { cb.onError("No speech recognition service on this phone. Install or enable Google speech services."); return }
        val pref = settings.value.micSource
        val carCapable = carContext != null && carContext.carAppApiLevel >= 5 && Build.VERSION.SDK_INT >= 33
        if (pref != MicSource.PHONE && carCapable) {
            try { startWithCarMic(carContext!!); return } catch (e: Exception) {
                Log.w(TAG, "Car microphone unavailable, falling back to phone mic", e)
                stopCarAudio()
            }
        }
        startWithPhoneMic()
    }

    private fun baseIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, settings.value.language.tag)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, settings.value.language.tag)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
    }

    private fun startWithPhoneMic() {
        lastSource = "Phone microphone"
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(listener(useRms = true))
        r.startListening(baseIntent())
        callbacks?.onReady(lastSource)
    }

    @android.annotation.SuppressLint("MissingPermission") // RECORD_AUDIO is checked in start()
    private fun startWithCarMic(carContext: CarContext) {
        val record = CarAudioRecord.create(carContext)
        val pipe = ParcelFileDescriptor.createPipe()
        val read = pipe[0]
        val write = pipe[1]
        val intent = baseIntent().apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE)
        }
        audio.requestAudioFocus(focus)
        record.startRecording()
        lastSource = "Car microphone"
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(listener(useRms = false))
        r.startListening(intent)
        read.close() // the recognizer holds its own duplicate
        carRunning = true
        carThread = Thread({ pumpCarAudio(record, write) }, "car-mic").apply { start() }
        callbacks?.onReady(lastSource)
    }

    /** Copies car PCM into the recognizer, reports levels and ends the stream after trailing silence. */
    private fun pumpCarAudio(record: CarAudioRecord, out: ParcelFileDescriptor) {
        val buf = ByteArray(CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE)
        val rate = CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE
        var heardSpeech = false
        var silentMs = 0L
        var totalMs = 0L
        var noise = 0.01f
        try {
            FileOutputStream(out.fileDescriptor).use { os ->
                while (carRunning) {
                    val n = record.read(buf, 0, buf.size)
                    if (n <= 0) break
                    os.write(buf, 0, n)
                    // RMS of 16-bit little endian samples
                    var sum = 0.0
                    val samples = n / 2
                    for (i in 0 until samples) {
                        val s = (buf[2 * i].toInt() and 0xff) or (buf[2 * i + 1].toInt() shl 8)
                        sum += (s.toShort().toDouble() / 32768.0).let { it * it }
                    }
                    val rms = sqrt(sum / samples.coerceAtLeast(1)).toFloat()
                    val chunkMs = samples * 1000L / rate
                    totalMs += chunkMs
                    if (!heardSpeech) noise = noise * 0.95f + rms * 0.05f
                    val speaking = rms > (noise * 2.6f).coerceAtLeast(0.02f)
                    if (speaking) { heardSpeech = true; silentMs = 0 } else silentMs += chunkMs
                    val level = (rms * 6f).coerceIn(0f, 1f)
                    main.post { callbacks?.onLevel(level) }
                    val endSilence = if (heardSpeech) END_SILENCE_MS else NO_SPEECH_MS
                    if (silentMs > endSilence || totalMs > MAX_DICTATION_MS) break
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "car audio pump ended: ${e.message}")
        } finally {
            runCatching { record.stopRecording() }
            runCatching { out.close() } // EOF tells the recognizer the utterance is complete
            audio.abandonAudioFocusRequest(focus)
            carRunning = false
        }
    }

    private fun listener(useRms: Boolean) = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) { if (useRms) callbacks?.onLevel(((rmsdB + 2f) / 12f).coerceIn(0f, 1f)) }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onError(error: Int) {
            stopCarAudio()
            if (delivered) return
            if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) && lastPartial.isNotBlank()) {
                deliver(lastPartial); return
            }
            delivered = true
            callbacks?.onError(describe(error))
        }
        override fun onResults(results: Bundle?) {
            stopCarAudio()
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            deliver(text.ifBlank { lastPartial })
        }
        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) { lastPartial = text; callbacks?.onPartial(text) }
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun deliver(text: String) {
        if (delivered) return
        delivered = true
        if (text.isBlank()) callbacks?.onError("I didn't catch that.") else callbacks?.onFinal(text.trim())
    }

    /** Ends listening now and keeps what was heard. */
    fun finishNow() {
        if (carRunning) stopCarAudio() else recognizer?.stopListening()
    }

    fun cancel() {
        stopCarAudio()
        recognizer?.let { runCatching { it.cancel() }; runCatching { it.destroy() } }
        recognizer = null
        delivered = true
    }

    private fun stopCarAudio() {
        carRunning = false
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
    }
}
