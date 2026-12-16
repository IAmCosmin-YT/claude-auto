package com.claudeauto

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.claudeauto.car.ClaudeCarAppService
import com.claudeauto.car.ClaudeWeatherCarAppService
import com.claudeauto.core.ChatEvent
import com.claudeauto.core.ChatStore
import com.claudeauto.core.CarLayout
import com.claudeauto.core.MediaKind
import com.claudeauto.core.SecureStore
import com.claudeauto.core.Settings
import com.claudeauto.media.MediaCache
import com.claudeauto.media.Playback
import com.claudeauto.net.Connection
import com.claudeauto.voice.SpeechInput
import com.claudeauto.voice.Speaker
import com.claudeauto.voice.VoiceController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class CarMediaRequest(val item: com.claudeauto.core.MediaItem, val at: Long) {
    /** Requests are acted on only while fresh, so a screen opened later doesn't replay old ones. */
    val fresh: Boolean get() = System.currentTimeMillis() - at < 15_000
}

/** Process-wide objects shared by the Android Auto session and the phone UI. */
class AppGraph(private val app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val settings = Settings(app)
    val secure = SecureStore(app)
    val connection = Connection(app, settings, secure)
    val chat = ChatStore(connection)
    val mediaCache = MediaCache(app, connection, settings)
    val speaker = Speaker(app, settings)
    val speechInput = SpeechInput(app, settings)
    val voice = VoiceController(speechInput, speaker, chat, settings)
    val playback = Playback(app)
    val narrator = Narrator(this)

    /** Media the phone asked to show on the car screen (and the phone's car preview). */
    val showOnCar = kotlinx.coroutines.flow.MutableSharedFlow<CarMediaRequest>(replay = 1, extraBufferCapacity = 4)
    /** Start time (uptime ms) of the phone-only driving preview, 0 when off. Never affects the car. */
    val drivePreviewAt = kotlinx.coroutines.flow.MutableStateFlow(0L)
    fun requestOnCar(item: com.claudeauto.core.MediaItem) { showOnCar.tryEmit(CarMediaRequest(item, System.currentTimeMillis())) }

    private val loading = ConcurrentHashMap.newKeySet<String>()

    /** Fire-and-forget bitmap load for the renderers (they poll the cache each frame). */
    fun loadBitmap(url: String, maxSide: Int) {
        val key = "$url@$maxSide"
        if (!loading.add(key)) return
        scope.launch(Dispatchers.IO) {
            try { mediaCache.bitmap(url, maxSide) } finally { loading.remove(key) }
        }
    }

    /** Enables exactly one Android Auto component for the chosen layout (read on next AA connect). */
    fun applyCarLayout(layout: CarLayout) {
        val pm = app.packageManager
        fun set(cls: Class<*>, on: Boolean) {
            val cn = ComponentName(app, cls)
            val state = if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (pm.getComponentEnabledSetting(cn) != state) pm.setComponentEnabledSetting(cn, state, PackageManager.DONT_KILL_APP)
        }
        set(ClaudeWeatherCarAppService::class.java, layout == CarLayout.BESIDE_MAPS)
        set(ClaudeCarAppService::class.java, layout == CarLayout.FULL_SCREEN)
    }
}

/**
 * Speaks Claude's replies and short progress updates (never code), and remembers the last spoken
 * line so the car can show it in a speech bubble.
 */
class Narrator(private val g: AppGraph) {
    data class Line(val text: String, val at: Long)

    private val _last = MutableStateFlow(Line("", 0))
    val last: StateFlow<Line> = _last.asStateFlow()
    private var lastProgressAt = 0L

    init {
        g.scope.launch {
            g.chat.events.collect { e ->
                val s = g.settings.value
                when (e) {
                    is ChatEvent.TurnEnded -> {
                        if (e.spoken.isNotBlank()) {
                            _last.value = Line(e.spoken, System.currentTimeMillis())
                            if (s.speakReplies) g.speaker.speak(e.spoken)
                        }
                    }
                    is ChatEvent.Progress -> {
                        val now = System.currentTimeMillis()
                        if (s.speakProgress && e.spoken.isNotBlank() && !g.speaker.speaking.value && now - lastProgressAt > 9000 && g.voice.ui.value.phase == com.claudeauto.voice.VoicePhase.IDLE) {
                            lastProgressAt = now
                            g.speaker.speak(e.spoken, flush = false)
                        }
                    }
                    is ChatEvent.PermissionAsked -> if (s.speakProgress) g.speaker.speak("I need your OK. ${e.request.summary.take(90)}")
                    is ChatEvent.MediaArrived -> {
                        if (s.speakProgress && !g.speaker.speaking.value) {
                            val what = when (e.item.kind) { MediaKind.IMAGE -> "a picture"; MediaKind.VIDEO -> "a video clip"; MediaKind.AUDIO -> "a voice message" }
                            g.speaker.speak("I sent you $what.", flush = false)
                        }
                    }
                    is ChatEvent.Error -> Unit
                }
            }
        }
    }
}

class ClaudeAutoApp : Application() {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        com.claudeauto.core.CarDiag.init(this)
        graph = AppGraph(this)
        graph.applyCarLayout(graph.settings.value.carLayout)
    }
}

val Context.graph: AppGraph get() = (applicationContext as ClaudeAutoApp).graph
