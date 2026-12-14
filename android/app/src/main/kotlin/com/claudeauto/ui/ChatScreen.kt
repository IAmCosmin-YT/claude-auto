package com.claudeauto.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claudeauto.core.ChatMessage
import com.claudeauto.core.MediaItem
import com.claudeauto.core.Role
import com.claudeauto.graph
import com.claudeauto.net.ConnState
import com.claudeauto.voice.VoicePhase

@Composable
fun ChatScreen() {
    val g = LocalContext.current.graph
    val messages by g.chat.messages.collectAsState()
    val activity by g.chat.activity.collectAsState()
    val status by g.connection.status.collectAsState()
    val voice by g.voice.ui.collectAsState()
    var draft by remember { mutableStateOf("") }
    var open by remember { mutableStateOf<MediaItem?>(null) }
    val list = rememberLazyListState()
    var showChats by remember { mutableStateOf(false) }
    var showModel by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<Catalog?>(null) }
    LaunchedEffect(status.state) { if (status.state == com.claudeauto.net.ConnState.CONNECTED) runCatching { loadCatalog(g) }.onSuccess { catalog = it } }

    LaunchedEffect(messages.size, messages.lastOrNull()?.text?.length) { if (messages.isNotEmpty()) list.animateScrollToItem(messages.size - 1) }
    // Dictation on the phone lands in the draft box so it can be corrected before sending.
    LaunchedEffect(voice.phase, voice.text) {
        if (voice.phase == VoicePhase.REVIEW) { draft = voice.text; g.voice.holdCountdown() }
    }

    if (showChats) ChatsDialog(onDismiss = { showChats = false })
    if (showModel) ModelDialog(catalog, onDismiss = { showModel = false }) { catalog = it }
    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { showChats = true }) { Icon(Icons.AutoMirrored.Filled.List, "All chats", tint = C.Snow) }
            Column(Modifier.weight(1f)) {
                Text("Conversation", color = C.Snow, fontSize = 20.sp)
                Text(activity.activity.label + if (activity.detail.isNotEmpty()) " · ${activity.detail}" else "", color = C.Muted, fontSize = 12.sp, maxLines = 1)
            }
            ModelChip(onClick = { showModel = true }, label = catalog?.label ?: "Model")
            IconButton(onClick = { g.chat.newSession() }) { Icon(Icons.Filled.Add, "New conversation", tint = C.Snow) }
            if (activity.busy) IconButton(onClick = { g.chat.interrupt(); g.speaker.stop() }) { Icon(Icons.Filled.Stop, "Stop", tint = C.Red) }
        }
        if (activity.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = C.Claude, trackColor = Color.Transparent)

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (messages.isEmpty()) item { Text("No messages yet. Say or type what you want to build.", color = C.Muted, modifier = Modifier.padding(8.dp)) }
            items(messages, key = { it.id.ifEmpty { it.ts.toString() } }) { m -> Bubble(m) { open = it } }
        }

        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                draft, { draft = it }, modifier = Modifier.weight(1f), maxLines = 5,
                placeholder = { Text(if (voice.phase == VoicePhase.LISTENING) voice.text.ifEmpty { "Listening…" } else "Message Claude Code") },
            )
            IconButton(onClick = { if (voice.phase == VoicePhase.LISTENING) g.voice.finishListening() else g.voice.listen(null) }) {
                Icon(Icons.Filled.Mic, "Dictate", tint = if (voice.phase == VoicePhase.LISTENING) C.Claude else C.Snow)
            }
            IconButton(
                onClick = { if (g.chat.sendPrompt(draft.trim())) { draft = ""; g.voice.cancel() } },
                enabled = draft.isNotBlank() && status.state == ConnState.CONNECTED,
            ) { Icon(Icons.AutoMirrored.Filled.Send, "Send", tint = if (draft.isNotBlank()) C.ClaudeLight else C.Muted) }
        }
    }
    open?.let { MediaViewerDialog(it) { open = null } }
}

@Composable
private fun Bubble(m: ChatMessage, onMedia: (MediaItem) -> Unit) {
    when (m.role) {
        Role.TOOL -> Text("⚙ ${m.text}", color = C.Muted, fontSize = 12.sp, fontFamily = FontFamily.Monospace, maxLines = 2, modifier = Modifier.padding(horizontal = 6.dp))
        Role.SYSTEM -> Text(m.text, color = C.Gold, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 6.dp))
        else -> {
            val mine = m.role == Role.USER
            Box(Modifier.fillMaxWidth(), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                Column(
                    Modifier.widthIn(max = 340.dp)
                        .background(if (mine) C.Claude else C.CardHi, RoundedCornerShape(18.dp, 18.dp, if (mine) 4.dp else 18.dp, if (mine) 18.dp else 4.dp))
                        .padding(12.dp),
                ) {
                    if (m.text.isNotBlank()) SelectionContainer { RichText(m.text) }
                    m.media.forEach { item ->
                        Spacer(Modifier.size(8.dp))
                        MediaThumb(item, Modifier.fillMaxWidth().size(width = 300.dp, height = 170.dp)) { onMedia(item) }
                    }
                }
            }
        }
    }
}

/** Plain text with fenced code blocks shown in monospace. */
@Composable
private fun RichText(text: String) {
    val parts = text.split("```")
    Column {
        parts.forEachIndexed { i, part ->
            if (i % 2 == 1) {
                val code = part.substringAfter('\n', part)
                Text(code.trimEnd(), color = Color(0xFFCFE3FF), fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).background(Color(0xFF060B1E), RoundedCornerShape(8.dp)).padding(8.dp))
            } else if (part.isNotBlank()) {
                Text(part.trim(), color = C.Snow, fontSize = 15.sp)
            }
        }
    }
}
