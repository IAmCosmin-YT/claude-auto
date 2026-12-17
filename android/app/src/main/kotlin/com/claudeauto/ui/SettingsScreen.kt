package com.claudeauto.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claudeauto.BuildConfig
import com.claudeauto.core.AppSettings
import com.claudeauto.core.CarLayout
import com.claudeauto.core.MicSource
import com.claudeauto.core.SpeechLanguage
import com.claudeauto.graph
import com.claudeauto.net.ConnState
import com.claudeauto.net.ConnectionService
import com.claudeauto.net.PinnedTls
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val g = context.graph
    val s by g.settings.state.collectAsState()
    val status by g.connection.status.collectAsState()
    val info by g.chat.info.collectAsState()
    val sessions by g.chat.sessions.collectAsState()
    val currentSession by g.chat.sessionId.collectAsState()
    val scope = rememberCoroutineScope()
    fun set(t: (AppSettings) -> AppSettings) = g.settings.update(t)
    var diag by remember { mutableStateOf<JSONObject?>(null) }
    var diagError by remember { mutableStateOf("") }
    var keepConnected by remember { mutableStateOf(false) }
    var cacheBytes by remember { mutableStateOf(g.mediaCache.sizeBytes()) }
    var serverMsg by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { g.chat.refreshSessions() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("Settings", color = C.Snow, fontSize = 24.sp)

        // ---- Connection --------------------------------------------------------------------------
        Card(title = "PC connection") {
            KeyValue("PC", s.serverName.ifEmpty { "—" })
            KeyValue("Addresses", s.hosts.joinToString(", ").ifEmpty { "—" })
            KeyValue("Port", s.port.toString())
            KeyValue("Certificate", if (s.fingerprint.isEmpty()) "—" else PinnedTls.short(s.fingerprint))
            KeyValue("State", status.state.name.lowercase() + if (status.detail.isNotEmpty()) " · ${status.detail}" else "",
                if (status.state == ConnState.CONNECTED) C.Green else C.Gold)
            KeyValue("Mobile data", when {
                status.relay && status.state == ConnState.CONNECTED -> "Connected through the tunnel"
                s.relayUrl.isNotEmpty() -> "Ready (PC tunnel known)"
                s.relayTopic.isNotEmpty() -> "Waiting for the PC's tunnel"
                else -> "Not set up on the PC"
            })
            ToggleRow("Use mobile data when away", s.useMobileData, "Reaches the PC through its Cloudflare tunnel when it isn't on your network") { v -> set { it.copy(useMobileData = v) }; g.connection.reconnectNow() }
            ToggleRow("Stay connected in background", keepConnected, "Keeps a notification while monitoring with the screen off. Android Auto doesn't need this.") {
                keepConnected = it; if (it) ConnectionService.start(context) else ConnectionService.stop(context)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { g.connection.reconnectNow() }) { Text("Reconnect") }
                OutlinedButton(onClick = { g.connection.forget() }) { Text("Unpair") }
            }
        }

        CarVoiceCard()

        Card(title = "Diagnostics") {
            Button(onClick = {
                diagError = ""
                scope.launch { runCatching { g.connection.get("/api/status") }.onSuccess { diag = it }.onFailure { diagError = it.message ?: "failed" } }
            }) { Text("Run diagnostics") }
            if (diagError.isNotEmpty()) Text(diagError, color = C.Red, fontSize = 13.sp)
            diag?.let { d ->
                val dd = d.optJSONObject("diagnostics") ?: JSONObject()
                Spacer(Modifier.height(8.dp))
                KeyValue("Companion", dd.optString("serverVersion"))
                KeyValue("PC", "${dd.optString("hostname")} · ${dd.optString("platform")}")
                KeyValue("Node", dd.optString("node"))
                KeyValue("FFmpeg", if (dd.optBoolean("ffmpeg")) "found" else "missing", if (dd.optBoolean("ffmpeg")) C.Green else C.Red)
                KeyValue("Project folder", if (dd.optBoolean("projectDirExists")) d.optString("projectDir") else "missing", if (dd.optBoolean("projectDirExists")) C.Snow else C.Red)
                KeyValue("Claude login", d.optString("authProblem").ifEmpty { "OK" }, if (d.optString("authProblem").isEmpty()) C.Green else C.Gold)
                KeyValue("Remote desktop", if (dd.optBoolean("remoteDesktop")) "enabled" else "disabled on PC")
                dd.optJSONObject("remoteAccess")?.let { ra ->
                    val st = ra.optString("state")
                    KeyValue("Mobile data tunnel", when (st) { "up" -> "up"; "missing" -> "cloudflared not installed on PC"; "off" -> "off"; else -> "$st ${ra.optString("detail")}" }, if (st == "up") C.Green else C.Gold)
                }
                KeyValue("Clients", dd.optInt("connectedClients").toString())
                KeyValue("Latency", if (status.latencyMs >= 0) "${status.latencyMs} ms" else "—")
                KeyValue("Paired devices", dd.optJSONArray("devices")?.length()?.toString() ?: "—")
            }
        }

        // ---- Claude Code -------------------------------------------------------------------------
        if (status.state == ConnState.CONNECTED) ClaudeSetupCard()
        Card(title = "Claude Code session") {
            if (info.projectDir.isNotEmpty()) KeyValue("Project", info.projectDir)
            if (info.claudeCodeVersion.isNotEmpty()) KeyValue("Claude Code", info.claudeCodeVersion)
            if (info.tools > 0) KeyValue("Tools", info.tools.toString())
            if (info.mcpServers.isNotEmpty()) KeyValue("MCP servers", info.mcpServers.joinToString { "${it.first} (${it.second})" })
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { g.chat.newSession() }) { Text("New conversation") }
                OutlinedButton(onClick = { g.chat.refreshSessions() }) { Text("Refresh") }
            }
            Spacer(Modifier.height(6.dp))
            sessions.take(15).forEach { ss ->
                Row(Modifier.fillMaxWidth().clickable { g.chat.selectSession(ss.sessionId) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = ss.sessionId == currentSession, onClick = { g.chat.selectSession(ss.sessionId) })
                    Column(Modifier.weight(1f)) {
                        Text(ss.title.ifEmpty { ss.sessionId.take(8) }, color = C.Snow, fontSize = 14.sp, maxLines = 1)
                        Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ss.lastModified)) + if (ss.gitBranch.isNotEmpty()) " · ${ss.gitBranch}" else "", color = C.Muted, fontSize = 11.sp)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("Permission mode", color = C.Snow, fontSize = 15.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("default" to "Ask", "acceptEdits" to "Accept edits", "plan" to "Plan", "bypassPermissions" to "Allow all").forEach { (mode, label) ->
                    FilterChip(info.permissionMode == mode, {
                        scope.launch {
                            serverMsg = runCatching { g.connection.post("/api/settings", JSONObject().put("permissionMode", mode)); "Saved" }.getOrElse { it.message ?: "failed" }
                        }
                    }, { Text(label) })
                }
            }
            Text("“Ask” sends tool approvals to the car screen. “Allow all” never asks — use with care.", color = C.Muted, fontSize = 12.sp)
            if (serverMsg.isNotEmpty()) Text(serverMsg, color = C.Muted, fontSize = 12.sp)
        }

        // ---- Voice input -------------------------------------------------------------------------
        Card(title = "Speech recognition") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SpeechLanguage.entries.forEach { l -> FilterChip(s.language == l, { set { it.copy(language = l) } }, { Text(l.label) }) }
            }
            Text("Microphone", color = C.Snow, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(MicSource.AUTO to "Car if available", MicSource.CAR to "Car mic", MicSource.PHONE to "Phone mic").forEach { (m, label) ->
                    FilterChip(s.micSource == m, { set { it.copy(micSource = m) } }, { Text(label) })
                }
            }
            ToggleRow("Send automatically", s.autoSend, "After you stop talking, send unless you correct it") { v -> set { it.copy(autoSend = v) } }
            if (s.autoSend) SliderRow("Automatic send delay", s.autoSendDelayMs / 1000f, 0.5f..8f, "%.1f s".format(s.autoSendDelayMs / 1000f)) { v -> set { it.copy(autoSendDelayMs = (v * 1000).toInt()) } }
        }

        // ---- Voice output ------------------------------------------------------------------------
        Card(title = "Text-to-speech") {
            ToggleRow("Read Claude's replies", s.speakReplies, "Code blocks are skipped; long replies are summarised") { v -> set { it.copy(speakReplies = v) } }
            ToggleRow("Spoken progress updates", s.speakProgress, "“Editing player.js”, “Taking a screenshot”…") { v -> set { it.copy(speakProgress = v) } }
            VoicePicker(s.ttsVoice, s.language) { name -> set { it.copy(ttsVoice = name) }; g.speaker.applyVoice() }
            SliderRow("Speed", s.ttsRate, 0.5f..2f, "%.2f×".format(s.ttsRate)) { v -> set { it.copy(ttsRate = v) }; g.speaker.applyVoice() }
            SliderRow("Pitch", s.ttsPitch, 0.5f..2f, "%.2f".format(s.ttsPitch)) { v -> set { it.copy(ttsPitch = v) }; g.speaker.applyVoice() }
            OutlinedButton(onClick = {
                g.speaker.speak(if (s.language == SpeechLanguage.ROMANIAN) "Salut! Sunt Claude. Ce construim azi?" else "Hi! I'm Claude. What are we building today?")
            }) { Text("Test voice") }
        }

        // ---- Car display -------------------------------------------------------------------------
        Card(title = "Android Auto display") {
            Text("Layout", color = C.Snow, fontSize = 15.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(s.carLayout == CarLayout.BESIDE_MAPS, { set { it.copy(carLayout = CarLayout.BESIDE_MAPS) }; g.applyCarLayout(CarLayout.BESIDE_MAPS) }, { Text("Beside Google Maps") })
                FilterChip(s.carLayout == CarLayout.FULL_SCREEN, { set { it.copy(carLayout = CarLayout.FULL_SCREEN) }; g.applyCarLayout(CarLayout.FULL_SCREEN) }, { Text("Full screen") })
            }
            Text("Beside Maps runs as a weather-category app in the side panel next to navigation. The car decides the panel size. Reconnect Android Auto after you change this.", color = C.Muted, fontSize = 12.sp)
            ToggleRow("Automatic idle mode", s.autoIdle, "Return from chat to the animated scene when nothing happens") { v -> set { it.copy(autoIdle = v) } }
            if (s.autoIdle) SliderRow("Idle timeout", s.idleTimeoutSec.toFloat(), 5f..120f, "${s.idleTimeoutSec} s") { v -> set { it.copy(idleTimeoutSec = v.toInt()) } }
        }

        Card(title = "Animation") {
            ToggleRow("Random events", s.randomEvents, "Santa hat, snowball fun, dancing, slipping on ice…") { v -> set { it.copy(randomEvents = v) } }
            if (s.randomEvents) SliderRow("Event frequency", s.eventFrequency, 0.25f..2f, "%.2f×".format(s.eventFrequency)) { v -> set { it.copy(eventFrequency = v) } }
            ToggleRow("React to driving", s.driveReactions, "Claude runs faster with speed, lurches when you brake and celebrates when you park") { v -> set { it.copy(driveReactions = v) } }
            OutlinedButton(onClick = { g.drivePreviewAt.value = android.os.SystemClock.uptimeMillis() }) { Text("Preview driving animations (on the phone)") }
            Text("Plays a 50-second pretend drive on the phone's live preview only. In the car Claude uses the real speed.", color = C.Muted, fontSize = 12.sp)
            ToggleRow("Animate while driving", s.animateWhileDriving, "Off = calmer, lower frame rate when the car is moving") { v -> set { it.copy(animateWhileDriving = v) } }
            ToggleRow("Sunglasses while coding", s.sunglassesWhileCoding) { v -> set { it.copy(sunglassesWhileCoding = v) } }
        }

        Card(title = "Seasonal theme") {
            ToggleRow("Falling snow", s.snow) { v -> set { it.copy(snow = v) } }
            if (s.snow) SliderRow("Snow density", s.snowDensity, 0.2f..2f, "%.1f×".format(s.snowDensity)) { v -> set { it.copy(snowDensity = v) } }
            ToggleRow("Christmas decorations", s.decorations, "Trees, lights, garland, presents, snowman") { v -> set { it.copy(decorations = v) } }
            ToggleRow("Santa hat events", s.santaHat) { v -> set { it.copy(santaHat = v) } }
            ToggleRow("Stars and aurora", s.stars) { v -> set { it.copy(stars = v) } }
        }

        // ---- Media -------------------------------------------------------------------------------
        Card(title = "Media") {
            ToggleRow("Open new media automatically", s.autoOpenMedia, "Screenshots and clips appear on the car screen as they arrive") { v -> set { it.copy(autoOpenMedia = v) } }
            ToggleRow("Play voice messages automatically", s.autoPlayAudio) { v -> set { it.copy(autoPlayAudio = v) } }
            ToggleRow("Mute video", s.videoMuted) { v -> set { it.copy(videoMuted = v) } }
            SliderRow("Cache limit", s.mediaCacheMb.toFloat(), 50f..2000f, "${s.mediaCacheMb} MB") { v -> set { it.copy(mediaCacheMb = v.toInt()) } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Cached: %.1f MB".format(cacheBytes / 1048576f), color = C.Muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { g.mediaCache.clear(); cacheBytes = g.mediaCache.sizeBytes() }) { Text("Clear cache") }
            }
            Text("Videos play on the car screen only when parked. Pictures and voice messages work while driving.", color = C.Muted, fontSize = 12.sp)
        }

        Text("Claude Auto ${BuildConfig.VERSION_NAME}", color = C.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(20.dp))
    }
}

@Composable
private fun VoicePicker(current: String, language: SpeechLanguage, onPick: (String) -> Unit) {
    val g = LocalContext.current.graph
    var open by remember { mutableStateOf(false) }
    val voices = remember(language, open) {
        val lang = language.tag.substringBefore('-')
        g.speaker.voices().filter { it.locale.language == lang }.sortedBy { it.name }
    }
    Column(Modifier.padding(vertical = 6.dp)) {
        Text("Voice", color = C.Snow, fontSize = 15.sp)
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(current.ifEmpty { "System default" }, maxLines = 1)
        }
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text("System default") }, onClick = { onPick(""); open = false })
            voices.forEach { v ->
                val tag = buildString {
                    append(v.locale.displayCountry.ifEmpty { v.locale.toLanguageTag() })
                    if (v.isNetworkConnectionRequired) append(" · online")
                    if (v.quality >= android.speech.tts.Voice.QUALITY_HIGH) append(" · high quality")
                }
                DropdownMenuItem(text = { Column { Text(v.name, fontSize = 13.sp); Text(tag, fontSize = 11.sp, color = C.Muted) } }, onClick = { onPick(v.name); open = false })
            }
            if (voices.isEmpty()) DropdownMenuItem(text = { Text("No ${language.label} voices installed — add one in Android TTS settings") }, onClick = { open = false })
        }
    }
}


/** Car microphone and speed sensor: permissions, last results, a streamed-dictation test and the log. */
@Composable
private fun CarVoiceCard() {
    val context = LocalContext.current
    val g = context.graph
    val speed by com.claudeauto.core.CarDiag.speed.collectAsState()
    val mic by com.claudeauto.core.CarDiag.mic.collectAsState()
    val log by com.claudeauto.core.CarDiag.log.collectAsState()
    val voice by g.voice.ui.collectAsState()
    var refresh by remember { mutableStateOf(0) }
    val activity = context as? androidx.activity.ComponentActivity
    fun granted(p: String) = androidx.core.content.ContextCompat.checkSelfPermission(context, p) == android.content.pm.PackageManager.PERMISSION_GRANTED
    val ask = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { refresh++ }
    Card(title = "Car voice & speed") {
        refresh.let { }
        val micOk = granted(android.Manifest.permission.RECORD_AUDIO)
        val speedOk = granted("com.google.android.gms.permission.CAR_SPEED")
        val gpsOk = granted(android.Manifest.permission.ACCESS_FINE_LOCATION)
        KeyValue("Microphone permission", if (micOk) "allowed" else "off", if (micOk) C.Green else C.Red)
        KeyValue("Car speed permission", if (speedOk) "allowed" else "off", if (speedOk) C.Green else C.Red)
        KeyValue("GPS speed (precise location)", if (gpsOk) "allowed" else "off", if (gpsOk) C.Green else C.Red)
        Text("Many cars don't share their speed with apps. Then the phone's GPS speed drives Claude's driving reactions. " +
            "Location is used only for the speed: never stored or sent.", color = C.Muted, fontSize = 12.sp)
        if (!micOk || !speedOk || !gpsOk) {
            Button(onClick = { ask.launch(arrayOf(android.Manifest.permission.RECORD_AUDIO, "com.google.android.gms.permission.CAR_SPEED",
                android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text("Allow microphone, speed and location") }
            if (activity == null) Text("Open this screen from the Claude Auto app to allow them.", color = C.Muted, fontSize = 12.sp)
        }
        KeyValue("Speed sensor", speed)
        KeyValue("Last dictation", mic)
        Spacer(Modifier.height(6.dp))
        OutlinedButton(onClick = { g.voice.listen(null, pipeTest = true) }, enabled = micOk) {
            Text(if (voice.phase == com.claudeauto.voice.VoicePhase.LISTENING) "Listening… speak now" else "Test the car's dictation path on the phone")
        }
        Text("Streams the phone microphone to the speech service exactly the way the car microphone is streamed. " +
            "If this works but the car doesn't, the car isn't sending audio.", color = C.Muted, fontSize = 12.sp)
        if (voice.text.isNotBlank()) Text("Heard: ${voice.text}", fontSize = 13.sp)
        if (voice.error.isNotBlank()) Text(voice.error, color = C.Gold, fontSize = 13.sp)
        if (log.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Recent car log", color = C.Muted, fontSize = 12.sp)
            log.takeLast(14).forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = C.Muted) }
        }
    }
}
