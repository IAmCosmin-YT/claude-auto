package com.claudeauto.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import com.claudeauto.core.MediaItem
import com.claudeauto.graph
import com.claudeauto.render.SceneRenderer
import kotlinx.coroutines.launch

/**
 * Phone monitor: the same renderer the car draws, in a normal View. It mirrors what the head unit
 * shows (scene, chat, media) so the phone can be filmed alongside the car display.
 */
class SceneView(context: Context) : View(context) {
    val renderer = SceneRenderer(context, context.graph, resources.displayMetrics.density).apply { allowDrivePreview = true }
    private val visible = Rect()
    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var dragged = false
    var onOpenMedia: (MediaItem) -> Unit = {}

    override fun onDraw(canvas: Canvas) {
        visible.set(0, 0, width, height)
        renderer.draw(canvas, width, height, visible)
        if (isAttachedToWindow) postInvalidateOnAnimation()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; lastY = e.y; dragged = false
                // When the conversation or media is open, one-finger drags scroll it instead of the phone page.
                if (renderer.mode != SceneRenderer.Mode.SCENE) parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(e.y - downY) > 12f) dragged = true
                if (dragged) { renderer.scroll(e.y - lastY); lastY = e.y }
            }
            MotionEvent.ACTION_UP -> { parent?.requestDisallowInterceptTouchEvent(false); if (!dragged) handleTap(e.x, e.y) }
            MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    /** Same rules as the car: toggles the current item, otherwise downloads and starts it. */
    fun play(item: MediaItem) {
        val g = context.graph
        if (g.playback.item?.id == item.id) { g.playback.toggle(); return }
        g.scope.launch {
            val f = g.mediaCache.mediaFile(item) ?: return@launch
            g.speaker.stop()
            g.playback.play(item, f, muted = g.settings.value.videoMuted && item.kind == com.claudeauto.core.MediaKind.VIDEO)
        }
    }

    private fun handleTap(x: Float, y: Float) {
        val g = context.graph
        when (val t = renderer.tap(x, y)) {
            SceneRenderer.Tap.OpenChat -> renderer.openChat()
            SceneRenderer.Tap.CloseChat -> renderer.closeChat()
            is SceneRenderer.Tap.OpenMedia -> onOpenMedia(t.item)
            SceneRenderer.Tap.CloseMedia -> renderer.closeMedia()
            SceneRenderer.Tap.TogglePlay -> renderer.mediaItem?.let { play(it) }
            SceneRenderer.Tap.Approve -> g.chat.answerPermission(true)
            SceneRenderer.Tap.Deny -> g.chat.answerPermission(false)
            SceneRenderer.Tap.None -> Unit
        }
    }
}
