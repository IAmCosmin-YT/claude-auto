package com.claudeauto.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem as ExoItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.claudeauto.core.MediaItem
import com.claudeauto.core.MediaKind
import com.claudeauto.graph
import java.io.File

@Composable
fun MediaThumb(item: MediaItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val g = LocalContext.current.graph
    val path = if (item.kind == MediaKind.IMAGE) item.url else item.thumbUrl
    var bmp by remember(path) { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(path) { bmp = if (path != null) g.mediaCache.bitmap(path, 640) else null }
    Box(
        modifier.clip(RoundedCornerShape(14.dp)).background(C.CardHi).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let { Image(it.asImageBitmap(), item.caption, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        when (item.kind) {
            MediaKind.VIDEO -> Icon(Icons.Filled.PlayCircle, "Video", Modifier.size(44.dp), tint = Color.White.copy(alpha = 0.9f))
            MediaKind.AUDIO -> Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.GraphicEq, "Audio", Modifier.size(32.dp), tint = C.ClaudeLight)
                Spacer(Modifier.width(6.dp))
                Text(fmtDuration(item.durationMs), color = C.Snow, fontSize = 13.sp)
            }
            MediaKind.IMAGE -> if (bmp == null) CircularProgressIndicator(Modifier.size(22.dp), color = C.Claude, strokeWidth = 2.dp)
        }
    }
}

fun fmtDuration(ms: Long): String { val s = (ms / 1000).coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

/** Full-screen viewer: zoomable image, or ExoPlayer for video and audio (phone only). */
@Composable
fun MediaViewerDialog(item: MediaItem, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val g = context.graph
    var file by remember(item.id) { mutableStateOf<File?>(null) }
    LaunchedEffect(item.id) { file = g.mediaCache.mediaFile(item) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            val f = file
            when {
                f == null -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = C.Claude)
                item.kind == MediaKind.IMAGE -> {
                    var bmp by remember(item.url) { mutableStateOf<android.graphics.Bitmap?>(null) }
                    LaunchedEffect(item.url) { bmp = g.mediaCache.bitmap(item.url, 2048) }
                    bmp?.let { Image(it.asImageBitmap(), item.caption, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
                else -> {
                    val player = remember { ExoPlayer.Builder(context).build() }
                    LaunchedEffect(f) {
                        g.playback.stop(); g.speaker.stop()
                        player.setMediaItem(ExoItem.fromUri(android.net.Uri.fromFile(f))); player.prepare(); player.play()
                    }
                    DisposableEffect(Unit) { onDispose { player.release() } }
                    AndroidView(factory = { PlayerView(it).apply { this.player = player; useController = true } }, modifier = Modifier.fillMaxSize().padding(bottom = 40.dp))
                }
            }
            if (item.caption.isNotEmpty()) Text(item.caption, color = Color.White, fontSize = 14.sp, modifier = Modifier.align(Alignment.BottomStart).padding(16.dp))
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp)) { Icon(Icons.Filled.Close, "Close", tint = Color.White) }
            androidx.compose.material3.TextButton(
                onClick = { g.requestOnCar(item); onDismiss() },
                modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            ) { Text("Show on car screen", color = C.ClaudeLight) }
        }
    }
}

@Composable
fun MediaScreen() {
    val g = LocalContext.current.graph
    val media by g.chat.media.collectAsState()
    var open by remember { mutableStateOf<MediaItem?>(null) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Media from Claude", color = C.Snow, fontSize = 22.sp)
        Text("Screenshots, gameplay clips and voice messages from this project", color = C.Muted, fontSize = 13.sp)
        Spacer(Modifier.size(12.dp))
        if (media.isEmpty()) {
            Text("Nothing yet. Ask Claude to “take a screenshot” or “record a 10 second clip of the game”.", color = C.Muted, fontSize = 14.sp)
        }
        LazyVerticalGrid(GridCells.Adaptive(150.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
            items(media, key = { it.id }) { m ->
                Column {
                    MediaThumb(m, Modifier.fillMaxWidth().aspectRatio(16f / 10f)) { open = m }
                    Text(m.caption.ifEmpty { m.name }, color = C.Muted, fontSize = 12.sp, maxLines = 1)
                }
            }
        }
    }
    open?.let { MediaViewerDialog(it) { open = null } }
}
