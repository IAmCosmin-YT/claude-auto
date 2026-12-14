package com.claudeauto.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.claudeauto.core.MediaItem
import com.claudeauto.core.MediaKind
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Full-panel image / video / audio viewer drawn on the car surface. */
class MediaViewer(private val ui: Ui) {
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    val closeRect = RectF()
    val playRect = RectF()

    data class State(
        val item: MediaItem,
        val image: Bitmap?,      // image or poster
        val frame: Bitmap?,      // current video frame
        val playing: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val level: Float,
        val blockedWhileDriving: Boolean,
        val error: String,
    )

    fun draw(c: Canvas, area: RectF, s: State, t: Float, alpha: Float, driving: Boolean) {
        if (alpha <= 0.01f) return
        val pad = ui.dp(10f)
        val panel = RectF(area.left + pad, area.top + pad, area.right - pad, area.bottom - pad)
        ui.glass(c, panel, ui.dp(22f), alpha * 0.97f, 0xFA05081A.toInt())
        val scale = if (driving) 1.15f else 1f
        val captionH = if (s.item.caption.isNotBlank()) ui.dp(34f) * scale else ui.dp(8f)
        val barH = if (s.item.kind != MediaKind.IMAGE) ui.dp(26f) else 0f
        val stage = RectF(panel.left + ui.dp(8f), panel.top + ui.dp(8f), panel.right - ui.dp(8f), panel.bottom - captionH - barH)

        when (s.item.kind) {
            MediaKind.IMAGE, MediaKind.VIDEO -> {
                val bmp = if (s.item.kind == MediaKind.VIDEO && !s.blockedWhileDriving) (s.frame ?: s.image) else s.image
                if (bmp != null) {
                    val sc = min(stage.width() / bmp.width, stage.height() / bmp.height)
                    val w = bmp.width * sc; val h = bmp.height * sc
                    val dst = RectF(stage.centerX() - w / 2, stage.centerY() - h / 2, stage.centerX() + w / 2, stage.centerY() + h / 2)
                    c.save()
                    path.reset(); path.addRoundRect(dst, ui.dp(12f), ui.dp(12f), Path.Direction.CW); c.clipPath(path)
                    bmpPaint.alpha = (255 * alpha).toInt()
                    c.drawBitmap(bmp, null, dst, bmpPaint)
                    c.restore()
                } else loading(c, stage, t, alpha)
                if (s.item.kind == MediaKind.VIDEO) {
                    playRect.set(stage)
                    if (s.blockedWhileDriving) {
                        pill(c, stage.centerX(), stage.centerY(), "Video plays when parked", alpha, scale)
                    } else if (!s.playing) {
                        ui.fill.color = Pal.alpha(0xAA000000.toInt(), alpha); c.drawCircle(stage.centerX(), stage.centerY(), ui.dp(30f) * scale, ui.fill)
                        play(c, stage.centerX(), stage.centerY(), ui.dp(13f) * scale, alpha)
                    }
                } else playRect.setEmpty()
            }
            MediaKind.AUDIO -> {
                playRect.set(stage)
                val cx = stage.centerX(); val cy = stage.centerY()
                val base = min(stage.width(), stage.height()) * 0.2f
                for (k in 0..2) {
                    val ph = ((t * 0.7f + k / 3f) % 1f)
                    ui.stroke.color = Pal.alpha(Pal.CLAUDE_LIGHT, alpha * (1f - ph) * (0.25f + s.level * 0.6f))
                    ui.stroke.strokeWidth = ui.dp(3f)
                    c.drawCircle(cx, cy, base * (1f + ph * 1.2f), ui.stroke)
                }
                ui.fill.color = Pal.alpha(Pal.CLAUDE, alpha); c.drawCircle(cx, cy, base * (0.9f + s.level * 0.12f), ui.fill)
                if (s.playing) {
                    for (i in -2..2) {
                        val bh = base * (0.25f + 0.55f * abs(sin(t * 9f + i * 1.3f)) * s.level.coerceAtLeast(0.3f))
                        ui.pill(c, cx + i * base * 0.22f - base * 0.06f, cy - bh / 2, base * 0.12f, bh, Pal.WHITE, alpha)
                    }
                } else play(c, cx, cy, base * 0.4f, alpha)
            }
        }
        if (s.error.isNotEmpty()) pill(c, stage.centerX(), stage.bottom - ui.dp(24f), s.error.take(60), alpha, scale)

        // progress bar
        if (barH > 0f && s.durationMs > 0) {
            val y = panel.bottom - captionH - barH / 2
            val w = panel.width() - ui.dp(120f)
            val x = panel.left + ui.dp(60f)
            ui.pill(c, x, y - ui.dp(2f), w, ui.dp(4f), 0x33FFFFFF, alpha)
            ui.pill(c, x, y - ui.dp(2f), w * (s.positionMs.toFloat() / s.durationMs).coerceIn(0f, 1f), ui.dp(4f), Pal.CLAUDE, alpha)
            ui.text.textSize = ui.dp(11f) * scale; ui.text.color = Pal.MUTED
            ui.line(c, fmt(s.positionMs), ui.text, panel.left + ui.dp(14f), y + ui.dp(4f), ui.dp(44f), alpha)
            ui.line(c, fmt(s.durationMs), ui.text, panel.right - ui.dp(52f), y + ui.dp(4f), ui.dp(44f), alpha)
            ui.text.color = Pal.SNOW
        }
        if (s.item.caption.isNotBlank()) {
            ui.text.textSize = ui.dp(14f) * scale
            ui.line(c, s.item.caption, ui.text, panel.left + ui.dp(16f), panel.bottom - ui.dp(12f), panel.width() - ui.dp(32f), alpha)
        }
        // close button
        val b = ui.dp(38f) * scale
        closeRect.set(panel.left + ui.dp(12f), panel.top + ui.dp(12f), panel.left + ui.dp(12f) + b, panel.top + ui.dp(12f) + b)
        ui.fill.color = Pal.alpha(0xAA000000.toInt(), alpha); c.drawOval(closeRect, ui.fill)
        ui.stroke.color = Pal.alpha(Pal.WHITE, alpha); ui.stroke.strokeWidth = ui.dp(2.4f)
        val k = b * 0.18f
        c.drawLine(closeRect.centerX() - k, closeRect.centerY() - k, closeRect.centerX() + k, closeRect.centerY() + k, ui.stroke)
        c.drawLine(closeRect.centerX() + k, closeRect.centerY() - k, closeRect.centerX() - k, closeRect.centerY() + k, ui.stroke)
    }

    private fun fmt(ms: Long) = "${ms / 60000}:${"%02d".format((ms / 1000) % 60)}"

    private fun loading(c: Canvas, r: RectF, t: Float, alpha: Float) {
        for (i in 0..2) {
            val a = 0.3f + 0.7f * max(0f, sin(t * 5f - i * 0.8f))
            ui.fill.color = Pal.alpha(Pal.WHITE, alpha * a)
            c.drawCircle(r.centerX() + (i - 1) * ui.dp(16f), r.centerY(), ui.dp(5f), ui.fill)
        }
    }

    private fun play(c: Canvas, cx: Float, cy: Float, s: Float, alpha: Float) {
        path.reset(); path.moveTo(cx - s * 0.5f, cy - s); path.lineTo(cx + s, cy); path.lineTo(cx - s * 0.5f, cy + s); path.close()
        ui.fill.color = Pal.alpha(Pal.WHITE, alpha); c.drawPath(path, ui.fill)
    }

    private fun pill(c: Canvas, cx: Float, cy: Float, text: String, alpha: Float, scale: Float) {
        ui.bold.textSize = ui.dp(14f) * scale
        val w = ui.bold.measureText(text) + ui.dp(28f)
        val h = ui.dp(36f) * scale
        val r = RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
        ui.fill.color = Pal.alpha(0xCC000000.toInt(), alpha); c.drawRoundRect(r, h / 2, h / 2, ui.fill)
        ui.line(c, text, ui.bold, r.left + ui.dp(14f), cy + ui.bold.textSize * 0.36f, w, alpha)
    }
}
