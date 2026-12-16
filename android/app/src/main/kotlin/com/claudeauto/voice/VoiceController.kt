package com.claudeauto.voice

import androidx.car.app.CarContext
import com.claudeauto.core.Activity
import com.claudeauto.core.ChatStore
import com.claudeauto.core.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class VoicePhase { IDLE, LISTENING, REVIEW, SENT, ERROR }

data class VoiceUi(
    val phase: VoicePhase = VoicePhase.IDLE,
    val text: String = "",
    val level: Float = 0f,
    val source: String = "",
    /** Uptime when the automatic send fires (0 = no countdown). */
    val sendAt: Long = 0L,
    val countdownMs: Long = 0L,
    val error: String = "",
)

/**
 * Dictation flow shared by the car and the phone:
 * mic → live transcript → review with an automatic-send countdown → send.
 * The driver can send immediately, cancel, or dictate again to append a correction.
 */
class VoiceController(
    private val input: SpeechInput,
    private val speaker: Speaker,
    private val chat: ChatStore,
    private val settings: Settings,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _ui = MutableStateFlow(VoiceUi())
    val ui: StateFlow<VoiceUi> = _ui.asStateFlow()
    private var countdown: Job? = null
    private var appendTo = ""

    /** Starts listening. When [append] is true the new words are added to the current draft. */
    fun listen(carContext: CarContext?, append: Boolean = false, pipeTest: Boolean = false) {
        countdown?.cancel()
        speaker.stop()
        appendTo = if (append) _ui.value.text.trim() else ""
        _ui.value = VoiceUi(VoicePhase.LISTENING, text = appendTo)
        chat.setLocalActivity(Activity.LISTENING)
        input.start(carContext, object : SpeechCallbacks {
            override fun onReady(source: String) { _ui.value = _ui.value.copy(source = source) }
            override fun onPartial(text: String) { _ui.value = _ui.value.copy(text = join(appendTo, text)) }
            override fun onLevel(level: Float) { _ui.value = _ui.value.copy(level = level) }
            override fun onFinal(text: String) {
                chat.restoreRemoteActivity()
                // A test from Settings shows what was heard but never sends it to Claude.
                if (pipeTest) _ui.value = VoiceUi(VoicePhase.ERROR, text = text, error = "Test OK — heard it fine.")
                else review(join(appendTo, text))
            }
            override fun onError(message: String) {
                chat.restoreRemoteActivity()
                if (appendTo.isNotEmpty()) { review(appendTo); return }
                _ui.value = VoiceUi(VoicePhase.ERROR, error = message)
                scope.launch { delay(3500); if (_ui.value.phase == VoicePhase.ERROR) _ui.value = VoiceUi() }
            }
        }, pipeTest)
    }

    private fun join(a: String, b: String) = listOf(a, b).filter { it.isNotBlank() }.joinToString(" ")

    private fun review(text: String) {
        val s = settings.value
        val delayMs = s.autoSendDelayMs.toLong()
        val sendAt = if (s.autoSend) android.os.SystemClock.uptimeMillis() + delayMs else 0L
        _ui.value = VoiceUi(VoicePhase.REVIEW, text = text, sendAt = sendAt, countdownMs = if (s.autoSend) delayMs else 0)
        countdown?.cancel()
        if (s.autoSend) countdown = scope.launch { delay(delayMs); send() }
    }

    /** Replaces the draft (typed correction on the phone). Stops the countdown. */
    fun edit(text: String) {
        countdown?.cancel()
        _ui.value = _ui.value.copy(phase = VoicePhase.REVIEW, text = text, sendAt = 0, countdownMs = 0)
    }

    fun holdCountdown() { countdown?.cancel(); _ui.value = _ui.value.copy(sendAt = 0, countdownMs = 0) }

    fun finishListening() = input.finishNow()

    fun send() {
        countdown?.cancel()
        val text = _ui.value.text.trim()
        if (text.isEmpty()) { cancel(); return }
        val ok = chat.sendPrompt(text)
        _ui.value = if (ok) VoiceUi(VoicePhase.SENT, text = text) else VoiceUi(VoicePhase.ERROR, text = text, error = "Not connected to the PC — kept your message.")
        if (ok) scope.launch { delay(1200); if (_ui.value.phase == VoicePhase.SENT) _ui.value = VoiceUi() }
    }

    fun cancel() {
        countdown?.cancel()
        input.cancel()
        chat.restoreRemoteActivity()
        _ui.value = VoiceUi()
    }
}
