package com.claudeauto.render

import kotlin.math.roundToInt
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import com.claudeauto.AppGraph
import com.claudeauto.core.Activity
import com.claudeauto.core.MediaItem
import com.claudeauto.core.MediaKind
import com.claudeauto.net.ConnState
import com.claudeauto.voice.VoicePhase
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Composes the whole car screen: winter scene + mascot + HUD, the conversation panel and the
 * media viewer, with fades between them. Used by the Android Auto surface and by the phone's
 * live preview, so both show exactly the same thing.
 */
class SceneRenderer(context: Context, private val graph: AppGraph, density: Float) {
    enum class Mode { SCENE, CHAT, MEDIA }

    sealed interface Tap {
        data object None : Tap
        data object OpenChat : Tap
        data object CloseChat : Tap
        data class OpenMedia(val item: MediaItem) : Tap
        data object CloseMedia : Tap
        data object TogglePlay : Tap
        data object Approve : Tap
        data object Deny : Tap
    }

    private val ui = Ui(density)
    private val backdrop = Backdrop()
    private val mascot = Mascot(backdrop)
    private val hud = Hud(ui)
    private val chat = ChatPanel(ui)
    private val viewer = MediaViewer(ui)

    var mode = Mode.SCENE; private set
    private var chatT = 0f
    private var mediaT = 0f
    var mediaItem: MediaItem? = null; private set
    private var lastFrame = 0L
    private val startedAt = SystemClock.uptimeMillis()
    private var lastUserAt = SystemClock.uptimeMillis()
    private var area = RectF()
    private var bubble: String? = null
    private var bubbleUntil = 0L
    private var lastSeenMessages = 0

    /** True when the vehicle is moving (glanceable layout, video paused). */
    var driving: () -> Boolean = { false }
    /** The car's speed (km/h, NaN unknown) and acceleration (m/s²). Set by the car screen. */
    var motion: () -> Pair<Float, Float> = { Float.NaN to 0f }
    /** Phone only: plays a scripted drive so the driving animations can be previewed parked. */
    var allowDrivePreview = false
    /** Calm = moving and "animate while driving" is off. */
    private fun calm() = driving() && !graph.settings.value.animateWhileDriving

    fun isAnimating() = true

    /** False for small thumbnails: draws only the scene and Claude, no status/HUD text. */
    var showHud = true

    fun showSpeech(text: String, ms: Long) {
        bubble = text
        bubbleUntil = SystemClock.uptimeMillis() + ms
    }

    fun openChat() { mode = Mode.CHAT; chat.toBottom(); userTouched() }
    fun closeChat() { mode = Mode.SCENE; userTouched() }
    private var lastModeBeforeMedia = Mode.SCENE
    fun openMedia(item: MediaItem) {
        if (mode != Mode.MEDIA) lastModeBeforeMedia = mode
        mediaItem = item; mode = Mode.MEDIA; userTouched()
    }
    fun closeMedia() { mode = lastModeBeforeMedia; mediaItem = null; graph.playback.stop(); userTouched() }
    fun userTouched() { lastUserAt = SystemClock.uptimeMillis(); graph.chat.touch() }

    fun draw(c: Canvas, width: Int, height: Int, visible: Rect, now: Long = SystemClock.uptimeMillis()) {
        val dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame) / 1000f).coerceIn(0f, 0.1f)
        lastFrame = now
        val t = (now - startedAt) / 1000f
        val s = graph.settings.value
        val vis = if (visible.isEmpty) Rect(0, 0, width, height) else visible
        area = RectF(vis)
        backdrop.layout(width, height, vis, s)
        val calm = calm()
        val moving = driving()

        // automatic idle: back to the scene after inactivity
        if (mode != Mode.SCENE && s.autoIdle && graph.voice.ui.value.phase == VoicePhase.IDLE) {
            val idleFor = min(now - lastUserAt, System.currentTimeMillis() - graph.chat.lastActivityAt)
            if (idleFor > s.idleTimeoutSec * 1000L && graph.playback.playing.not()) {
                if (mode == Mode.MEDIA) { graph.playback.stop(); mediaItem = null }
                mode = Mode.SCENE
            }
        }
        val targetChat = if (mode == Mode.CHAT || (mode == Mode.MEDIA && lastModeBeforeMedia == Mode.CHAT)) 1f else 0f
        val targetMedia = if (mode == Mode.MEDIA) 1f else 0f
        chatT += (targetChat - chatT) * min(1f, dt * 7f)
        mediaT += (targetMedia - mediaT) * min(1f, dt * 7f)

        // ---- what Claude is doing --------------------------------------------------------------
        val act = graph.chat.activity.value
        val voice = graph.voice.ui.value
        val speaking = graph.speaker.speaking.value
        val ageS = (System.currentTimeMillis() - act.since) / 1000f
        var a = act.activity
        if (a == Activity.DONE && ageS > 15f) a = Activity.IDLE
        if (a == Activity.ERROR && ageS > 25f) a = Activity.IDLE
        if (voice.phase == VoicePhase.LISTENING) a = Activity.LISTENING
        if (speaking && a in setOf(Activity.IDLE, Activity.THINKING) && !act.busy) a = Activity.SPEAKING
        if (graph.chat.permission.value != null) a = Activity.WAITING
        mascot.setActivity(a, t)
        val preview = if (allowDrivePreview) DrivePreview.at(graph.drivePreviewAt.value, now) else null
        if (allowDrivePreview && preview == null && graph.drivePreviewAt.value != 0L) graph.drivePreviewAt.value = 0L
        val (spd, acc) = preview ?: motion()
        mascot.speedKmh = spd; mascot.accel = acc
        mascot.micLevel = voice.level
        mascot.mouthLevel = if (speaking) mouth(now, t) else 0f

        // ---- layers -------------------------------------------------------------------------
        val sceneDim = max(chatT, mediaT)
        backdrop.drawBack(c, t, dt, s, calm)
        val vh = area.height()
        val u = max(2f, ((vh * 0.36f) / 17f).let { if (moving) it * 1.05f else it }).let { kotlin.math.floor(it) }
        mascot.draw(c, t, dt, area.centerX(), backdrop.groundY, u, s, calm)
        backdrop.drawFront(c, t, dt, s, calm)
        if (sceneDim > 0.01f) { ui.fill.shader = null; ui.fill.color = Pal.alpha(0xFF040817.toInt(), 0.55f * sceneDim); c.drawRect(area, ui.fill) }

        val connected = graph.connection.status.value.state == ConnState.CONNECTED
        val info = graph.chat.info.value
        val statusText = when (graph.connection.status.value.state) {
            ConnState.CONNECTED -> if (info.authProblem.isNotEmpty()) "Sign in needed on PC" else a.label
            ConnState.CONNECTING -> "Connecting to PC…"
            ConnState.OFFLINE -> "PC offline · retrying"
            ConnState.NOT_PAIRED -> "Pair with your PC on the phone"
        }
        val detail = when {
            !connected -> graph.settings.value.serverName
            info.authProblem.isNotEmpty() -> "Run claude → /login on the PC"
            else -> act.detail.ifEmpty { graph.settings.value.serverName }
        }
        val speechAlpha = if (bubble != null) ((bubbleUntil - now) / 600f).coerceIn(0f, 1f) else 0f
        if (bubble != null && now > bubbleUntil && !speaking) bubble = null
        if (speaking && bubble != null) bubbleUntil = max(bubbleUntil, now + 2500)
        val countdown = if (voice.phase == VoicePhase.REVIEW && voice.sendAt > 0) ((voice.sendAt - now).toFloat() / voice.countdownMs.coerceAtLeast(1)).coerceIn(0f, 1f) else -1f
        val hudState = HudState(
            statusText = if (preview != null) "Driving preview · ${preview.first.roundToInt()} km/h" else statusText,
            statusDetail = if (preview != null) (mascot.driveTier?.label ?: "") + (if (preview.second < -2.8f) " · braking" else "") else detail, connected = connected,
            listening = voice.phase == VoicePhase.LISTENING, reviewing = voice.phase == VoicePhase.REVIEW,
            transcript = voice.text, micLevel = voice.level, countdownFraction = countdown,
            voiceError = if (voice.phase == VoicePhase.ERROR) voice.error else "",
            permissionSummary = graph.chat.permission.value?.summary,
            speechBubble = bubble, speechAlpha = speechAlpha,
            hint = if (now - startedAt < 9000 && mode == Mode.SCENE) "Tap Claude to open the conversation" else null,
            driving = moving,
        )
        if (showHud) hud.draw(c, area, mascot.bounds, hudState, t, 1f - sceneDim)

        val messages = graph.chat.messages.value
        if (messages.size != lastSeenMessages) { lastSeenMessages = messages.size; if (chat.scroll < ui.dp(40f)) chat.toBottom() }
        chat.draw(c, area, messages, a, act.detail, act.busy, sessionTitle(), t, chatT * (1f - mediaT), moving) { item -> thumb(item) }
        if (chatT > 0.5f && mediaT < 0.5f) {
            // keep the voice prompt and permission card visible over the chat
            if (voice.phase != VoicePhase.IDLE || graph.chat.permission.value != null) hud.draw(c, area, RectF(area.centerX(), area.bottom - ui.dp(20f), area.centerX(), area.bottom), hudState.copy(statusText = "", statusDetail = "", hint = null, speechBubble = null), t, chatT)
        }
        mediaItem?.let { item ->
            val pb = graph.playback
            val playingThis = pb.item?.id == item.id
            viewer.draw(
                c, area,
                MediaViewer.State(
                    item = item,
                    image = if (item.kind == MediaKind.IMAGE) graph.mediaCache.cachedBitmap(item.url, 1600) ?: thumb(item) else thumb(item),
                    frame = if (playingThis) pb.frame else null,
                    playing = playingThis && pb.playing,
                    positionMs = if (playingThis) pb.positionMs else 0, durationMs = if (playingThis) pb.durationMs else item.durationMs,
                    level = if (playingThis) pb.level(t) else 0f,
                    blockedWhileDriving = item.kind == MediaKind.VIDEO && moving,
                    error = if (playingThis) pb.error else "",
                ),
                t, mediaT, moving,
            )
            if (item.kind == MediaKind.IMAGE && graph.mediaCache.cachedBitmap(item.url, 1600) == null) graph.loadBitmap(item.url, 1600)
        }
    }

    private fun sessionTitle(): String {
        val id = graph.chat.sessionId.value
        return graph.chat.sessions.value.firstOrNull { it.sessionId == id }?.title?.take(60) ?: if (id.isEmpty()) "New conversation" else "Conversation"
    }

    private fun thumb(item: MediaItem) = item.thumbUrl?.let { url -> graph.mediaCache.cachedBitmap(url, 720) ?: run { graph.loadBitmap(url, 720); null } }

    private fun mouth(now: Long, t: Float): Float {
        val since = now - graph.speaker.lastWordAt
        return when {
            since < 90 -> 1f
            since < 170 -> 0.6f
            since < 600 -> 0.25f + 0.35f * abs(sin(t * 17f))
            else -> 0.15f
        }
    }

    // ---- input -----------------------------------------------------------------------------

    fun tap(x: Float, y: Float): Tap {
        userTouched()
        if (mode == Mode.MEDIA) {
            if (viewer.closeRect.contains(x, y)) return Tap.CloseMedia
            if (viewer.playRect.contains(x, y)) return Tap.TogglePlay
            return Tap.None
        }
        if (hud.approveRect.contains(x, y)) return Tap.Approve
        if (hud.denyRect.contains(x, y)) return Tap.Deny
        if (mode == Mode.CHAT) {
            if (chat.backRect.contains(x, y)) return Tap.CloseChat
            chat.mediaRects.firstOrNull { it.first.contains(x, y) }?.let { return Tap.OpenMedia(it.second) }
            return Tap.None
        }
        val b = RectF(mascot.bounds).apply { inset(-width() * 0.25f, -height() * 0.2f) }
        if (b.contains(x, y)) { mascot.onTap((SystemClock.uptimeMillis() - startedAt) / 1000f); return Tap.OpenChat }
        return Tap.None
    }

    fun scroll(dy: Float) { userTouched(); if (mode == Mode.CHAT) chat.scrollBy(dy) }
}


/** Scripted drive for the phone preview: pull away, city, road, highway, fast, hard brake, stop, park. */
object DrivePreview {
    // (seconds, km/h) keyframes, linear in between
    private val keys = listOf(
        0f to 0f, 3f to 0f, 7f to 30f, 11f to 32f, 14f to 60f, 18f to 62f, 21f to 100f, 25f to 102f,
        28f to 135f, 32f to 135f, 34f to 70f, 38f to 65f, 41f to 0f, 50f to 0f,
    )
    val durationS = keys.last().first

    fun speedAt(s: Float): Float {
        val i = keys.indexOfLast { it.first <= s }.coerceIn(0, keys.size - 2)
        val (t0, v0) = keys[i]; val (t1, v1) = keys[i + 1]
        return v0 + (v1 - v0) * ((s - t0) / (t1 - t0)).coerceIn(0f, 1f)
    }

    /** (km/h, m/s²) at [now], or null when the preview is not running. */
    fun at(startedAt: Long, now: Long): Pair<Float, Float>? {
        if (startedAt == 0L) return null
        val s = (now - startedAt) / 1000f
        if (s < 0f || s > durationS) return null
        val v = speedAt(s)
        val a = (speedAt(s + 0.25f) - speedAt(s - 0.25f)) / 0.5f / 3.6f
        return v to a
    }
}
