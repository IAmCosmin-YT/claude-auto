package com.claudeauto.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Text and glass panels shared by the HUD, chat and media layers. */
class Ui(var density: Float) {
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.SNOW; typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
    val bold = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Pal.WHITE; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
    private val layouts = LruCache<String, StaticLayout>(160)
    private val r = RectF()

    fun dp(v: Float) = v * density

    fun glass(c: Canvas, rect: RectF, radius: Float, alpha: Float = 1f, color: Int = Pal.GLASS) {
        fill.shader = null
        fill.color = Pal.alpha(color, alpha)
        c.drawRoundRect(rect, radius, radius, fill)
        stroke.color = Pal.alpha(0x33FFFFFF, alpha)
        stroke.strokeWidth = dp(1f)
        c.drawRoundRect(rect, radius, radius, stroke)
    }

    fun layout(s: CharSequence, paint: TextPaint, width: Int, maxLines: Int = Int.MAX_VALUE, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): StaticLayout {
        val key = "${System.identityHashCode(paint)}|${paint.textSize}|${paint.color}|$width|$maxLines|$align|$s"
        layouts.get(key)?.let { return it }
        val l = StaticLayout.Builder.obtain(s, 0, s.length, paint, max(1, width))
            .setAlignment(align)
            .setLineSpacing(0f, 1.08f)
            .setMaxLines(maxLines)
            .setEllipsize(if (maxLines != Int.MAX_VALUE) TextUtils.TruncateAt.END else null)
            .setIncludePad(false)
            .build()
        layouts.put(key, l)
        return l
    }

    fun draw(c: Canvas, l: StaticLayout, x: Float, y: Float, alpha: Float = 1f) {
        val old = l.paint.alpha
        if (alpha < 1f) l.paint.alpha = (255 * alpha).toInt()
        c.save(); c.translate(x, y); l.draw(c); c.restore()
        l.paint.alpha = old
    }

    fun line(c: Canvas, s: String, paint: TextPaint, x: Float, y: Float, maxWidth: Float, alpha: Float = 1f) {
        val t = TextUtils.ellipsize(s, paint, maxWidth, TextUtils.TruncateAt.END)
        val old = paint.alpha
        paint.alpha = (255 * alpha).toInt()
        c.drawText(t, 0, t.length, x, y, paint)
        paint.alpha = old
    }

    fun pill(c: Canvas, x: Float, y: Float, w: Float, h: Float, color: Int, alpha: Float = 1f) {
        r.set(x, y, x + w, y + h); fill.shader = null; fill.color = Pal.alpha(color, alpha); c.drawRoundRect(r, h / 2, h / 2, fill)
    }
}

data class HudState(
    val statusText: String,
    val statusDetail: String,
    val connected: Boolean,
    val listening: Boolean,
    val reviewing: Boolean,
    val transcript: String,
    val micLevel: Float,
    val countdownFraction: Float, // 1 → 0 while the automatic send counts down, -1 = none
    val voiceError: String,
    val permissionSummary: String?,
    val speechBubble: String?,
    val speechAlpha: Float,
    val hint: String?,
    val driving: Boolean,
)

/** Overlays in the animated scene: status, transcript, waveform, permission and speech bubbles. */
class Hud(private val ui: Ui) {
    private val levels = FloatArray(28)
    private var levelIdx = 0
    private val path = Path()
    private val r = RectF()

    /** Approve/Deny areas of the permission card, in screen pixels (for taps). */
    val approveRect = RectF(); val denyRect = RectF()

    fun draw(c: Canvas, area: RectF, mascot: RectF, s: HudState, t: Float, alpha: Float) {
        if (alpha <= 0.01f) return
        val scale = if (s.driving) 1.15f else 1f
        drawStatus(c, area, s, t, alpha, scale)
        if (s.listening || s.reviewing || s.voiceError.isNotEmpty()) drawTranscript(c, area, mascot, s, t, alpha, scale)
        else if (s.speechBubble != null && s.speechAlpha > 0.01f) drawSpeech(c, area, mascot, s.speechBubble, alpha * s.speechAlpha, scale)
        if (s.permissionSummary != null) drawPermission(c, area, s.permissionSummary, alpha, scale) else { approveRect.setEmpty(); denyRect.setEmpty() }
        if (s.hint != null && !s.listening && !s.reviewing && s.permissionSummary == null) {
            ui.text.textSize = ui.dp(12f) * scale
            val w = ui.text.measureText(s.hint)
            val fade = alpha * (0.5f + 0.5f * kotlin.math.sin(t * 2.2f).let { it * it })
            val pad = ui.dp(10f)
            val r = RectF(area.centerX() - w / 2 - pad, area.bottom - ui.dp(34f), area.centerX() + w / 2 + pad, area.bottom - ui.dp(10f))
            ui.glass(c, r, r.height() / 2, fade * 0.9f)
            ui.line(c, s.hint, ui.text, area.centerX() - w / 2, r.bottom - ui.dp(8f), area.width(), fade)
        }
    }

    private fun drawStatus(c: Canvas, area: RectF, s: HudState, t: Float, alpha: Float, scale: Float) {
        val pad = ui.dp(10f)
        val h = ui.dp(40f) * scale
        ui.bold.textSize = ui.dp(14f) * scale
        ui.text.textSize = ui.dp(12f) * scale
        val maxW = min(area.width() - pad * 2, ui.dp(340f) * scale)
        val tw = max(ui.bold.measureText(s.statusText), if (s.statusDetail.isEmpty()) 0f else ui.text.measureText(s.statusDetail))
        val w = min(maxW, tw + ui.dp(44f) * scale)
        r.set(area.left + pad, area.top + pad, area.left + pad + w, area.top + pad + h)
        ui.glass(c, r, h / 2, alpha * 0.92f)
        val dotColor = if (!s.connected) Pal.RED else Pal.GREEN
        val pulse = if (s.connected) 0.6f + 0.4f * sin(t * 3f) else 1f
        ui.fill.color = Pal.alpha(dotColor, alpha * pulse)
        c.drawCircle(r.left + ui.dp(18f) * scale, r.centerY(), ui.dp(5f) * scale, ui.fill)
        val tx = r.left + ui.dp(32f) * scale
        if (s.statusDetail.isEmpty()) {
            ui.line(c, s.statusText, ui.bold, tx, r.centerY() + ui.bold.textSize * 0.36f, r.right - tx - ui.dp(10f), alpha)
        } else {
            ui.line(c, s.statusText, ui.bold, tx, r.top + h * 0.46f, r.right - tx - ui.dp(10f), alpha)
            ui.text.color = Pal.MUTED
            ui.line(c, s.statusDetail, ui.text, tx, r.top + h * 0.82f, r.right - tx - ui.dp(10f), alpha)
            ui.text.color = Pal.SNOW
        }
    }

    private fun drawTranscript(c: Canvas, area: RectF, mascot: RectF, s: HudState, t: Float, alpha: Float, scale: Float) {
        levels[levelIdx] = s.micLevel; levelIdx = (levelIdx + 1) % levels.size
        val w = min(area.width() - ui.dp(24f), ui.dp(420f) * scale)
        val x = area.centerX() - w / 2
        ui.text.textSize = ui.dp(17f) * scale
        val body = when {
            s.voiceError.isNotEmpty() -> s.voiceError
            s.transcript.isNotEmpty() -> s.transcript
            else -> "Listening…"
        }
        val maxLines = if (s.driving) 3 else 5
        val l = ui.layout(body, ui.text, (w - ui.dp(28f)).toInt(), maxLines)
        val waveH = if (s.listening) ui.dp(30f) * scale else 0f
        val footer = if (s.reviewing) ui.dp(26f) * scale else 0f
        val h = l.height + ui.dp(26f) + waveH + footer
        val bottom = (mascot.top - ui.dp(12f)).coerceAtLeast(area.top + ui.dp(58f) * scale + h)
        r.set(x, bottom - h, x + w, bottom)
        ui.glass(c, r, ui.dp(18f), alpha * 0.95f)
        // tail pointing at Claude
        path.reset()
        path.moveTo(area.centerX() - ui.dp(9f), r.bottom - 1); path.lineTo(area.centerX(), r.bottom + ui.dp(10f)); path.lineTo(area.centerX() + ui.dp(9f), r.bottom - 1); path.close()
        ui.fill.color = Pal.alpha(Pal.GLASS, alpha * 0.95f); c.drawPath(path, ui.fill)
        var y = r.top + ui.dp(13f)
        if (s.listening) {
            val bars = levels.size
            val bw = (w - ui.dp(40f)) / bars
            for (i in 0 until bars) {
                val lv = levels[(levelIdx + i) % bars]
                val wave = 0.25f + 0.75f * lv
                val bh = (ui.dp(4f) + waveH * 0.85f * wave * (0.6f + 0.4f * sin(t * 12f + i * 0.7f))).coerceAtMost(waveH)
                val bx = r.left + ui.dp(20f) + i * bw
                val color = Pal.lerp(Pal.CLAUDE_LIGHT, Pal.WHITE, lv)
                ui.pill(c, bx, y + (waveH - bh) / 2, bw * 0.6f, bh, color, alpha)
            }
            y += waveH
        }
        ui.text.color = if (s.voiceError.isNotEmpty()) 0xFFFFB4A8.toInt() else Pal.WHITE
        ui.draw(c, l, r.left + ui.dp(14f), y, alpha)
        ui.text.color = Pal.SNOW
        if (s.reviewing) {
            val fy = r.bottom - footer + ui.dp(4f)
            ui.text.textSize = ui.dp(12f) * scale
            ui.text.color = Pal.MUTED
            val msg = if (s.countdownFraction >= 0f) "Sending automatically…  Send · Cancel · Add more" else "Send · Cancel · Add more"
            ui.line(c, msg, ui.text, r.left + ui.dp(14f), fy + ui.dp(12f), w - ui.dp(28f), alpha)
            ui.text.color = Pal.SNOW
            if (s.countdownFraction >= 0f) {
                ui.pill(c, r.left + ui.dp(14f), r.bottom - ui.dp(7f), (w - ui.dp(28f)), ui.dp(3f), 0x33FFFFFF, alpha)
                ui.pill(c, r.left + ui.dp(14f), r.bottom - ui.dp(7f), (w - ui.dp(28f)) * s.countdownFraction, ui.dp(3f), Pal.CLAUDE, alpha)
            }
        }
    }

    private fun drawSpeech(c: Canvas, area: RectF, mascot: RectF, text: String, alpha: Float, scale: Float) {
        val w = min(area.width() - ui.dp(24f), ui.dp(400f) * scale)
        ui.text.textSize = ui.dp(15f) * scale
        val l = ui.layout(text, ui.text, (w - ui.dp(28f)).toInt(), if (scale > 1f) 3 else 4)
        val h = l.height + ui.dp(24f)
        val bottom = (mascot.top - ui.dp(12f)).coerceAtLeast(area.top + ui.dp(60f) * scale + h)
        val x = area.centerX() - w / 2
        r.set(x, bottom - h, x + w, bottom)
        ui.glass(c, r, ui.dp(18f), alpha * 0.92f, 0xF0FFFFFF.toInt())
        path.reset()
        path.moveTo(area.centerX() - ui.dp(9f), r.bottom - 1); path.lineTo(area.centerX() - ui.dp(2f), r.bottom + ui.dp(10f)); path.lineTo(area.centerX() + ui.dp(9f), r.bottom - 1); path.close()
        ui.fill.color = Pal.alpha(0xF0FFFFFF.toInt(), alpha * 0.92f); c.drawPath(path, ui.fill)
        ui.text.color = 0xFF16203F.toInt()
        ui.draw(c, l, r.left + ui.dp(14f), r.top + ui.dp(12f), alpha)
        ui.text.color = Pal.SNOW
    }

    private fun drawPermission(c: Canvas, area: RectF, summary: String, alpha: Float, scale: Float) {
        val w = min(area.width() - ui.dp(24f), ui.dp(460f) * scale)
        val x = area.centerX() - w / 2
        ui.text.textSize = ui.dp(14f) * scale
        ui.bold.textSize = ui.dp(13f) * scale
        val l = ui.layout(summary, ui.text, (w - ui.dp(28f)).toInt(), 3)
        val btnH = ui.dp(40f) * scale
        val h = ui.dp(38f) + l.height + btnH + ui.dp(12f)
        r.set(x, area.bottom - h - ui.dp(14f), x + w, area.bottom - ui.dp(14f))
        ui.glass(c, r, ui.dp(18f), alpha, 0xF2141E44.toInt())
        ui.fill.color = Pal.alpha(Pal.GOLD, alpha); c.drawCircle(r.left + ui.dp(20f), r.top + ui.dp(20f), ui.dp(5f), ui.fill)
        ui.bold.color = Pal.GOLD
        ui.line(c, "Claude wants to:", ui.bold, r.left + ui.dp(32f), r.top + ui.dp(25f), w, alpha)
        ui.bold.color = Pal.WHITE
        ui.draw(c, l, r.left + ui.dp(14f), r.top + ui.dp(34f), alpha)
        val by = r.bottom - btnH - ui.dp(10f)
        val bw = (w - ui.dp(38f)) / 2
        denyRect.set(r.left + ui.dp(14f), by, r.left + ui.dp(14f) + bw, by + btnH)
        approveRect.set(denyRect.right + ui.dp(10f), by, denyRect.right + ui.dp(10f) + bw, by + btnH)
        ui.fill.color = Pal.alpha(0x33FFFFFF, alpha); c.drawRoundRect(denyRect, btnH / 2, btnH / 2, ui.fill)
        ui.fill.color = Pal.alpha(Pal.CLAUDE, alpha); c.drawRoundRect(approveRect, btnH / 2, btnH / 2, ui.fill)
        ui.bold.textSize = ui.dp(15f) * scale
        for ((rect, label) in listOf(denyRect to "Deny", approveRect to "Approve")) {
            val tw = ui.bold.measureText(label)
            ui.line(c, label, ui.bold, rect.centerX() - tw / 2, rect.centerY() + ui.bold.textSize * 0.36f, rect.width(), alpha)
        }
    }
}
