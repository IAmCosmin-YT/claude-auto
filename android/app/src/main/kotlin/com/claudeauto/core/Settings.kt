package com.claudeauto.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SpeechLanguage(val tag: String, val label: String) {
    ENGLISH("en-US", "English"),
    ROMANIAN("ro-RO", "Română"),
}

enum class CarLayout { BESIDE_MAPS, FULL_SCREEN }

enum class MicSource { AUTO, CAR, PHONE }

/** Every user-tunable option. Stored in plain SharedPreferences (no secrets here). */
data class AppSettings(
    // Connection (the device token lives in SecureStore, not here)
    val hosts: List<String> = emptyList(),
    val port: Int = 8787,
    val fingerprint: String = "",
    val serverName: String = "",
    // Mobile data: the PC's current tunnel address and its encrypted rendezvous topic
    val relayUrl: String = "",
    val relayTopic: String = "",
    val relayBase: String = "",
    val useMobileData: Boolean = true,
    // Voice input
    val language: SpeechLanguage = SpeechLanguage.ENGLISH,
    val autoSendDelayMs: Int = 2500,
    val autoSend: Boolean = true,
    val micSource: MicSource = MicSource.AUTO,
    // Voice output
    val speakReplies: Boolean = true,
    val speakProgress: Boolean = true,
    val ttsVoice: String = "",
    val ttsRate: Float = 1.0f,
    val ttsPitch: Float = 1.0f,
    // Car UI
    val carLayout: CarLayout = CarLayout.BESIDE_MAPS,
    val autoIdle: Boolean = true,
    val idleTimeoutSec: Int = 20,
    // Animation
    val randomEvents: Boolean = true,
    val eventFrequency: Float = 1.0f, // 0.25 .. 2.0
    val animateWhileDriving: Boolean = true,
    /** Claude reacts to the car: runs faster with speed, lurches when braking, celebrates parking. */
    val driveReactions: Boolean = true,
    val sunglassesWhileCoding: Boolean = true,
    // Seasonal theme
    val snow: Boolean = true,
    val snowDensity: Float = 1.0f,
    val decorations: Boolean = true,
    val santaHat: Boolean = true,
    val stars: Boolean = true,
    // Media
    val autoOpenMedia: Boolean = true,
    val autoPlayAudio: Boolean = true,
    val videoMuted: Boolean = false,
    val mediaCacheMb: Int = 300,
)

class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppSettings> = _state.asStateFlow()
    val value: AppSettings get() = _state.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value)
        write(next)
        _state.value = next
    }

    private fun read(): AppSettings {
        val d = AppSettings()
        return with(prefs) {
            AppSettings(
                hosts = getString("hosts", "")!!.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                port = getInt("port", d.port),
                fingerprint = getString("fingerprint", "")!!,
                serverName = getString("serverName", "")!!,
                relayUrl = getString("relayUrl", "")!!,
                relayTopic = getString("relayTopic", "")!!,
                relayBase = getString("relayBase", "")!!,
                useMobileData = getBoolean("useMobileData", d.useMobileData),
                language = enumOr(getString("language", null), d.language),
                autoSendDelayMs = getInt("autoSendDelayMs", d.autoSendDelayMs),
                autoSend = getBoolean("autoSend", d.autoSend),
                micSource = enumOr(getString("micSource", null), d.micSource),
                speakReplies = getBoolean("speakReplies", d.speakReplies),
                speakProgress = getBoolean("speakProgress", d.speakProgress),
                ttsVoice = getString("ttsVoice", "")!!,
                ttsRate = getFloat("ttsRate", d.ttsRate),
                ttsPitch = getFloat("ttsPitch", d.ttsPitch),
                carLayout = enumOr(getString("carLayout", null), d.carLayout),
                autoIdle = getBoolean("autoIdle", d.autoIdle),
                idleTimeoutSec = getInt("idleTimeoutSec", d.idleTimeoutSec),
                randomEvents = getBoolean("randomEvents", d.randomEvents),
                eventFrequency = getFloat("eventFrequency", d.eventFrequency),
                animateWhileDriving = getBoolean("animateWhileDriving", d.animateWhileDriving),
                driveReactions = getBoolean("driveReactions", d.driveReactions),
                sunglassesWhileCoding = getBoolean("sunglassesWhileCoding", d.sunglassesWhileCoding),
                snow = getBoolean("snow", d.snow),
                snowDensity = getFloat("snowDensity", d.snowDensity),
                decorations = getBoolean("decorations", d.decorations),
                santaHat = getBoolean("santaHat", d.santaHat),
                stars = getBoolean("stars", d.stars),
                autoOpenMedia = getBoolean("autoOpenMedia", d.autoOpenMedia),
                autoPlayAudio = getBoolean("autoPlayAudio", d.autoPlayAudio),
                videoMuted = getBoolean("videoMuted", d.videoMuted),
                mediaCacheMb = getInt("mediaCacheMb", d.mediaCacheMb),
            )
        }
    }

    private fun write(s: AppSettings) {
        prefs.edit()
            .putString("hosts", s.hosts.joinToString(","))
            .putInt("port", s.port)
            .putString("fingerprint", s.fingerprint)
            .putString("serverName", s.serverName)
            .putString("relayUrl", s.relayUrl)
            .putString("relayTopic", s.relayTopic)
            .putString("relayBase", s.relayBase)
            .putBoolean("useMobileData", s.useMobileData)
            .putString("language", s.language.name)
            .putInt("autoSendDelayMs", s.autoSendDelayMs)
            .putBoolean("autoSend", s.autoSend)
            .putString("micSource", s.micSource.name)
            .putBoolean("speakReplies", s.speakReplies)
            .putBoolean("speakProgress", s.speakProgress)
            .putString("ttsVoice", s.ttsVoice)
            .putFloat("ttsRate", s.ttsRate)
            .putFloat("ttsPitch", s.ttsPitch)
            .putString("carLayout", s.carLayout.name)
            .putBoolean("autoIdle", s.autoIdle)
            .putInt("idleTimeoutSec", s.idleTimeoutSec)
            .putBoolean("randomEvents", s.randomEvents)
            .putFloat("eventFrequency", s.eventFrequency)
            .putBoolean("animateWhileDriving", s.animateWhileDriving)
            .putBoolean("driveReactions", s.driveReactions)
            .putBoolean("sunglassesWhileCoding", s.sunglassesWhileCoding)
            .putBoolean("snow", s.snow)
            .putFloat("snowDensity", s.snowDensity)
            .putBoolean("decorations", s.decorations)
            .putBoolean("santaHat", s.santaHat)
            .putBoolean("stars", s.stars)
            .putBoolean("autoOpenMedia", s.autoOpenMedia)
            .putBoolean("autoPlayAudio", s.autoPlayAudio)
            .putBoolean("videoMuted", s.videoMuted)
            .putInt("mediaCacheMb", s.mediaCacheMb)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { n -> enumValues<E>().firstOrNull { it.name == n } } ?: default
}
