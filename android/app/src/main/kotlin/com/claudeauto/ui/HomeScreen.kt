package com.claudeauto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.claudeauto.core.MediaKind
import com.claudeauto.graph
import com.claudeauto.net.ConnState
import com.claudeauto.voice.VoicePhase
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(onOpenTab: (Tab) -> Unit) {
    val context = LocalContext.current
    val g = context.graph
    val status by g.connection.status.collectAsState()
    val activity by g.chat.activity.collectAsState()
    val info by g.chat.info.collectAsState()
    val voice by g.voice.ui.collectAsState()
    val permission by g.chat.permission.collectAsState()
    var sceneView by remember { mutableStateOf<SceneView?>(null) }

    // Mirror the narrator's speech bubble and new media in the preview, like the car does.
    LaunchedEffect(sceneView) {
        val v = sceneView ?: return@LaunchedEffect
        var seen = System.currentTimeMillis()
        launch { g.showOnCar.collect { r -> if (r.fresh) { v.onOpenMedia(r.item); if (r.item.kind != MediaKind.IMAGE) v.play(r.item) } } }
        launch { g.narrator.last.collect { if (it.at > seen && it.text.isNotBlank()) { seen = it.at; v.renderer.showSpeech(it.text, 7000) } } }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        // Live preview of exactly what the head unit draws.
        Row(verticalAlignment = Alignment.CenterVertically) {
            val dot = when (status.state) { ConnState.CONNECTED -> C.Green; ConnState.CONNECTING -> C.Gold; else -> C.Red }
            Box(Modifier.size(8.dp).background(dot, CircleShape))
            Spacer(Modifier.width(8.dp))
            Text("Live car screen", color = C.Muted, fontSize = 12.sp)
        }
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(22.dp))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(22.dp)),
        ) {
            AndroidView(factory = { ctx ->
                SceneView(ctx).also { v ->
                    sceneView = v
                    v.onOpenMedia = { item ->
                        v.renderer.openMedia(item)
                        when (item.kind) {
                            MediaKind.IMAGE -> g.loadBitmap(item.url, 1600)
                            else -> item.thumbUrl?.let { g.loadBitmap(it, 720) }
                        }
                    }
                }
            }, modifier = Modifier.fillMaxSize())
        }

        Card(title = "Status") {
            val connText = when (status.state) {
                ConnState.CONNECTED -> "Connected to ${info.serverName.ifEmpty { status.host }}" + (if (status.relay) " over mobile data" else "") + if (status.latencyMs >= 0) " · ${status.latencyMs} ms" else ""
                ConnState.CONNECTING -> "Connecting to ${status.host}…"
                ConnState.OFFLINE -> "PC offline — retrying" + if (status.detail.isNotEmpty()) " (${status.detail})" else ""
                ConnState.NOT_PAIRED -> "Not paired"
            }
            KeyValue("Connection", connText, if (status.state == ConnState.CONNECTED) C.Green else C.Gold)
            KeyValue("Claude", activity.activity.label + if (activity.detail.isNotEmpty()) " · ${activity.detail}" else "")
            if (info.projectDir.isNotEmpty()) KeyValue("Project", info.projectDir)
            if (info.model.isNotEmpty()) KeyValue("Model", info.model)
            if (info.authProblem.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("⚠ ${info.authProblem}", color = C.Gold, fontSize = 13.sp)
            }
            if (activity.busy) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Claude, trackColor = C.CardHi)
            }
        }

        permission?.let { p ->
            Card(title = "Claude needs your OK") {
                Text(p.toolName, color = C.ClaudeLight, fontWeight = FontWeight.SemiBold)
                Text(p.summary, color = C.Snow, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { g.chat.answerPermission(true) }, colors = ButtonDefaults.buttonColors(containerColor = C.Green)) { Text("Allow") }
                    OutlinedButton(onClick = { g.chat.answerPermission(true, always = true) }) { Text("Always") }
                    OutlinedButton(onClick = { g.chat.answerPermission(false) }) { Text("Deny") }
                }
            }
        }

        VoiceCard(voice, busy = activity.busy, connected = status.state == ConnState.CONNECTED)

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { onOpenTab(Tab.CHAT) }, modifier = Modifier.weight(1f)) { Text("Conversation") }
            OutlinedButton(onClick = { onOpenTab(Tab.DESKTOP) }, modifier = Modifier.weight(1f)) { Text("Remote desktop") }
        }
    }
}

@Composable
private fun VoiceCard(voice: com.claudeauto.voice.VoiceUi, busy: Boolean, connected: Boolean) {
    val g = LocalContext.current.graph
    var now by remember { mutableLongStateOf(android.os.SystemClock.uptimeMillis()) }
    LaunchedEffect(voice.sendAt) { while (voice.sendAt > 0) { now = android.os.SystemClock.uptimeMillis(); delay(50) } }

    Card(title = "Talk to Claude") {
        when (voice.phase) {
            VoicePhase.LISTENING -> {
                Text(voice.text.ifEmpty { "Listening…" }, color = C.Snow, fontSize = 17.sp)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = { voice.level.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = C.Claude, trackColor = C.CardHi)
                if (voice.source.isNotEmpty()) Text("Mic: ${voice.source}", color = C.Muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { g.voice.finishListening() }) { Text("Done") }
                    OutlinedButton(onClick = { g.voice.cancel() }) { Text("Cancel") }
                }
            }
            VoicePhase.REVIEW -> {
                OutlinedTextField(voice.text, { g.voice.edit(it) }, modifier = Modifier.fillMaxWidth(), label = { Text("Correct before sending") })
                if (voice.sendAt > 0 && voice.countdownMs > 0) {
                    val left = ((voice.sendAt - now).coerceAtLeast(0)).toFloat() / voice.countdownMs
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { left }, modifier = Modifier.fillMaxWidth(), color = C.Gold, trackColor = C.CardHi)
                    Text("Sending automatically… edit the text to hold", color = C.Muted, fontSize = 12.sp)
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = { g.voice.send() }, enabled = connected) { Icon(Icons.AutoMirrored.Filled.Send, null); Spacer(Modifier.width(6.dp)); Text("Send") }
                    OutlinedButton(onClick = { g.voice.listen(null, append = true) }) { Text("Add more") }
                    OutlinedButton(onClick = { g.voice.cancel() }) { Icon(Icons.Filled.Close, null) }
                }
            }
            else -> {
                if (voice.phase == VoicePhase.ERROR && voice.error.isNotEmpty()) Text(voice.error, color = C.Gold, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledIconButton(
                        onClick = { g.voice.listen(null) }, enabled = connected, modifier = Modifier.size(64.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = C.Claude),
                    ) { Icon(Icons.Filled.Mic, "Speak", Modifier.size(30.dp)) }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Tap and speak", color = C.Snow, fontSize = 16.sp)
                        Text("Phone mic. In the car, use the mic button on the screen.", color = C.Muted, fontSize = 12.sp)
                    }
                    if (busy) FilledIconButton(onClick = { g.chat.interrupt(); g.speaker.stop() }, colors = IconButtonDefaults.filledIconButtonColors(containerColor = C.Red)) { Icon(Icons.Filled.Stop, "Stop") }
                }
            }
        }
    }
}
