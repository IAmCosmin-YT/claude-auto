package com.claudeauto.car

import android.Manifest
import android.content.pm.PackageManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.lifecycleScope
import com.claudeauto.R
import com.claudeauto.core.ChatEvent
import com.claudeauto.core.MediaItem
import com.claudeauto.core.MediaKind
import com.claudeauto.graph
import com.claudeauto.render.SceneRenderer
import com.claudeauto.voice.VoicePhase
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The Android Auto screen. A NavigationTemplate provides the full drawing surface (the animated
 * scene, chat and media are drawn by [SceneRenderer]); its action strip carries the driver
 * controls, which change with the situation: mic / chat / stop, then Send / Add / Cancel while
 * dictating, Approve / Deny when Claude asks for permission.
 */
class MainCarScreen(carContext: CarContext) : Screen(carContext) {
    private val g = carContext.graph
    private val driving = DrivingMonitor(carContext)
    private var renderer: SceneRenderer? = null
    private val surface = CarSurface(
        carContext,
        renderer = { renderer },
        onSurface = { density -> if (renderer == null) renderer = SceneRenderer(carContext, g, density).also { it.driving = { driving.isMoving }; it.motion = { driving.speedKmh to driving.accel } } },
        onTap = { x, y -> onSurfaceTap(x, y) },
        calm = { driving.isMoving && !g.settings.value.animateWhileDriving },
    )
    private var lastNarration = 0L

    init {
        lifecycle.addObserver(driving)
        lifecycle.addObserver(surface)
        driving.onChange = { moving ->
            if (moving && g.playback.item?.kind == MediaKind.VIDEO) g.playback.pause()
            invalidate()
        }
        // Rebuild the action strip only when the controls actually change.
        lifecycleScope.launch {
            combine(g.voice.ui, g.chat.permission, g.chat.activity, g.connection.status) { v, p, a, c ->
                listOf(v.phase, p?.requestId, a.busy, c.state)
            }.distinctUntilChanged().collect { invalidate() }
        }
        lifecycleScope.launch {
            g.chat.events.collect { e ->
                if (e is ChatEvent.MediaArrived && g.settings.value.autoOpenMedia) showMedia(e.item, autoplay = true)
            }
        }
        lifecycleScope.launch { g.showOnCar.collect { if (it.fresh) showMedia(it.item, autoplay = true) } }
        lifecycleScope.launch {
            g.narrator.last.collect { line ->
                if (line.at > lastNarration && line.text.isNotBlank()) {
                    lastNarration = line.at
                    renderer?.showSpeech(line.text, 7000)
                }
            }
        }
    }

    // ---- surface taps --------------------------------------------------------------------------

    private fun onSurfaceTap(x: Float, y: Float) {
        val r = renderer ?: return
        when (val tap = r.tap(x, y)) {
            SceneRenderer.Tap.OpenChat -> { r.openChat(); invalidate() }
            SceneRenderer.Tap.CloseChat -> { r.closeChat(); invalidate() }
            is SceneRenderer.Tap.OpenMedia -> showMedia(tap.item, autoplay = true)
            SceneRenderer.Tap.CloseMedia -> { r.closeMedia(); invalidate() }
            SceneRenderer.Tap.TogglePlay -> r.mediaItem?.let { item ->
                if (g.playback.item?.id == item.id) g.playback.toggle() else startPlayback(item)
            }
            SceneRenderer.Tap.Approve -> g.chat.answerPermission(true)
            SceneRenderer.Tap.Deny -> g.chat.answerPermission(false)
            SceneRenderer.Tap.None -> Unit
        }
    }

    private fun showMedia(item: MediaItem, autoplay: Boolean) {
        val r = renderer ?: return
        r.openMedia(item)
        invalidate()
        when (item.kind) {
            MediaKind.IMAGE -> g.loadBitmap(item.url, 1600)
            MediaKind.VIDEO -> { item.thumbUrl?.let { g.loadBitmap(it, 720) }; if (autoplay && !driving.isMoving) startPlayback(item) }
            MediaKind.AUDIO -> if (autoplay && g.settings.value.autoPlayAudio) startPlayback(item)
        }
    }

    private fun startPlayback(item: MediaItem) {
        if (item.kind == MediaKind.VIDEO && driving.isMoving) {
            CarToast.makeText(carContext, "Video plays when parked", CarToast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val file = g.mediaCache.mediaFile(item)
            if (file == null) { CarToast.makeText(carContext, "Couldn't download from the PC", CarToast.LENGTH_SHORT).show(); return@launch }
            g.speaker.stop()
            g.playback.play(item, file, muted = g.settings.value.videoMuted && item.kind == MediaKind.VIDEO)
        }
    }

    // ---- controls ------------------------------------------------------------------------------

    private fun startListening(append: Boolean) {
        if (ContextCompat.checkSelfPermission(carContext, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { granted, _ ->
                if (granted.contains(Manifest.permission.RECORD_AUDIO)) g.voice.listen(carContext, append)
                else CarToast.makeText(carContext, "Allow the microphone on your phone", CarToast.LENGTH_LONG).show()
            }
            return
        }
        g.playback.pause()
        g.voice.listen(carContext, append)
    }

    private fun icon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()

    /** Highlighted (terracotta) buttons need the host's primary-action support; plain buttons otherwise. */
    private var styled = true

    private fun action(res: Int, title: String? = null, primary: Boolean = false, onClick: () -> Unit): Action =
        carAction(icon(res), title, primary && styled, carContext.carAppApiLevel) { renderer?.userTouched(); onClick() }

    override fun onGetTemplate(): Template = try {
        buildTemplate()
    } catch (e: IllegalArgumentException) {
        // Never take the car screen down over a button style the host rejects: retry with plain buttons.
        android.util.Log.w("ClaudeAuto", "template rejected, using plain buttons: ${e.message}")
        styled = false
        buildTemplate()
    }

    private fun buildTemplate(): Template {
        val voice = g.voice.ui.value
        val permission = g.chat.permission.value
        val busy = g.chat.activity.value.busy
        val r = renderer
        val strip = ActionStrip.Builder()
        when {
            permission != null -> {
                strip.addAction(action(R.drawable.ic_check, "Approve", primary = true) { g.chat.answerPermission(true) })
                strip.addAction(action(R.drawable.ic_close, "Deny") { g.chat.answerPermission(false) })
            }
            voice.phase == VoicePhase.LISTENING -> {
                strip.addAction(action(R.drawable.ic_check, "Done", primary = true) { g.voice.finishListening() })
                strip.addAction(action(R.drawable.ic_close, "Cancel") { g.voice.cancel() })
            }
            voice.phase == VoicePhase.REVIEW -> {
                strip.addAction(action(R.drawable.ic_send, "Send", primary = true) { g.voice.send() })
                strip.addAction(action(R.drawable.ic_mic, "Add") { startListening(append = true) })
                strip.addAction(action(R.drawable.ic_close, "Cancel") { g.voice.cancel() })
            }
            else -> {
                strip.addAction(action(R.drawable.ic_mic, primary = true) { startListening(append = false) })
                val inChat = r?.mode == SceneRenderer.Mode.CHAT
                strip.addAction(action(if (inChat) R.drawable.ic_scene else R.drawable.ic_chat) {
                    if (renderer?.mode == SceneRenderer.Mode.CHAT) renderer?.closeChat() else renderer?.openChat()
                    invalidate()
                })
                if (busy) strip.addAction(action(R.drawable.ic_stop) { g.chat.interrupt(); g.speaker.stop() })
                else g.chat.media.value.firstOrNull()?.let { latest -> strip.addAction(action(R.drawable.ic_image) { showMedia(latest, autoplay = true) }) }
            }
        }
        // PAN lets hosts deliver scroll gestures to the surface (chat scrolling).
        val mapStrip = ActionStrip.Builder().addAction(Action.PAN).build()
        return NavigationTemplate.Builder()
            .setActionStrip(strip.build())
            .setMapActionStrip(mapStrip)
            .build()
    }
}


/**
 * One action-strip button. A background colour is only allowed on a primary action
 * (Action.FLAG_PRIMARY, car API 4+); older hosts get a plain button.
 */
internal fun carAction(icon: CarIcon, title: String?, primary: Boolean, carApiLevel: Int, onClick: () -> Unit): Action =
    Action.Builder()
        .setIcon(icon)
        .apply { if (title != null) setTitle(title) }
        .apply {
            if (primary && carApiLevel >= 4) {
                setFlags(Action.FLAG_PRIMARY)
                setBackgroundColor(CarColor.createCustom(0xFFD97757.toInt(), 0xFFD97757.toInt()))
            }
        }
        .setOnClickListener(onClick)
        .build()
