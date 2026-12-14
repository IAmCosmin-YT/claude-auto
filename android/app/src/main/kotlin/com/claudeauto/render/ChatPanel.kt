package com.claudeauto.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.claudeauto.core.Activity
import com.claudeauto.core.ChatMessage
import com.claudeauto.core.MediaItem
import com.claudeauto.core.MediaKind
import com.claudeauto.core.Role
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The conversation drawn on the car surface: messages, tool steps, inline media and Claude's
 * current progress. Scrolls with the car's touch/rotary scroll events.
 */
class ChatPanel(private val ui: Ui) {
    private val mono = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; color = 0xFFD7E2FF.toInt() }
    private val r = RectF()
    private val path = Path()
    private val px = Pixels()

    val backRect = RectF()
    val mediaRects = mutableListOf<Pair<RectF, MediaItem>>()
    private var contentHeight = 0f
    private var viewport = 0f
    /** Pixels scrolled up from the newest message. */
    var scroll = 0f
        private set

    fun scrollBy(dy: Float) { scroll = (scroll + dy).coerceIn(0f, max(0f, contentHeight - viewport)) }
    fun toBottom() { scroll = 0f }

    private sealed interface Block { val h: Float }
    private class TextBlock(val layout: StaticLayout, val code: Boolean) : Block { override val h get() = layout.height.toFloat() + if (code) 16f else 0f }

    fun draw(
        c: Canvas, area: RectF, messages: List<ChatMessage>, activity: Activity, detail: String, busy: Boolean,
        title: String, t: Float, alpha: Float, driving: Boolean, thumb: (MediaItem) -> Bitmap?,
    ) {
        if (alpha <= 0.01f) return
        val scale = if (driving) 1.2f else 1f
        // Fullscreen: the conversation takes the whole app area (no floating window over the scene).
        val panel = RectF(area)
        ui.fill.color = 0xFF000000.toInt() // the paint's alpha also scales a shader: start opaque
        ui.fill.shader = android.graphics.LinearGradient(0f, area.top, 0f, area.bottom, Pal.alpha(0xFF0B1638.toInt(), alpha), Pal.alpha(0xFF050A1C.toInt(), alpha), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(panel, ui.fill)
        ui.fill.shader = null
        // thin divider under the header
        ui.fill.color = Pal.alpha(0x22FFFFFF, alpha)

        // header
        val headH = ui.dp(54f) * scale
        c.drawRect(panel.left, panel.top + headH - ui.dp(1f), panel.right, panel.top + headH, ui.fill)
        val btn = ui.dp(36f) * scale
        backRect.set(panel.left + ui.dp(10f), panel.top + (headH - btn) / 2, panel.left + ui.dp(10f) + btn, panel.top + (headH + btn) / 2)
        ui.fill.color = Pal.alpha(0x22FFFFFF, alpha); c.drawOval(backRect, ui.fill)
        ui.stroke.color = Pal.alpha(Pal.WHITE, alpha); ui.stroke.strokeWidth = ui.dp(2.4f)
        path.reset()
        path.moveTo(backRect.centerX() + btn * 0.12f, backRect.centerY() - btn * 0.2f)
        path.lineTo(backRect.centerX() - btn * 0.1f, backRect.centerY())
        path.lineTo(backRect.centerX() + btn * 0.12f, backRect.centerY() + btn * 0.2f)
        c.drawPath(path, ui.stroke)
        ui.bold.textSize = ui.dp(16f) * scale
        ui.line(c, title, ui.bold, backRect.right + ui.dp(12f), panel.top + headH / 2 + ui.bold.textSize * 0.36f, panel.width() - btn - ui.dp(150f), alpha)
        drawActivityChip(c, panel.right - ui.dp(10f), panel.top + headH / 2, activity, detail, busy, t, alpha, scale)

        // footer progress strip while Claude works
        val footH = if (busy) ui.dp(6f) else 0f
        val content = RectF(panel.left + ui.dp(12f), panel.top + headH, panel.right - ui.dp(12f), panel.bottom - ui.dp(10f) - footH)
        viewport = content.height()
        if (busy) {
            val w = content.width()
            ui.pill(c, content.left, panel.bottom - ui.dp(12f), w, ui.dp(4f), 0x22FFFFFF, alpha)
            val seg = w * 0.28f
            val x = content.left + ((t * 0.55f) % 1f) * (w + seg) - seg
            c.save(); c.clipRect(content.left, panel.bottom - ui.dp(14f), content.right, panel.bottom)
            ui.pill(c, x, panel.bottom - ui.dp(12f), seg, ui.dp(4f), Pal.CLAUDE, alpha)
            c.restore()
        }

        // messages, newest at the bottom
        mediaRects.clear()
        val list = if (driving) messages.takeLast(4) else messages.takeLast(60)
        val maxBubble = content.width() * 0.82f
        val heights = list.map { measure(it, maxBubble, scale, driving) }
        val gap = ui.dp(10f)
        contentHeight = heights.sumOf { it.toDouble() }.toFloat() + gap * list.size
        scroll = scroll.coerceIn(0f, max(0f, contentHeight - viewport))
        c.save()
        c.clipRect(content)
        var y = content.bottom + scroll
        if (list.isEmpty()) {
            ui.text.textSize = ui.dp(15f) * scale
            ui.text.color = Pal.MUTED
            val l = ui.layout("No messages yet. Tap the microphone and tell Claude what to build.", ui.text, content.width().toInt(), 3, Layout.Alignment.ALIGN_CENTER)
            ui.draw(c, l, content.left, content.centerY() - l.height / 2, alpha)
            ui.text.color = Pal.SNOW
        }
        for (i in list.indices.reversed()) {
            val m = list[i]
            val h = heights[i]
            y -= h
            if (y + h >= content.top && y <= content.bottom) drawMessage(c, m, content, y, maxBubble, scale, driving, alpha, t, thumb)
            y -= gap
        }
        c.restore()
        // scroll indicator
        if (contentHeight > viewport) {
            val frac = viewport / contentHeight
            val th = viewport * frac
            val pos = 1f - (scroll / (contentHeight - viewport))
            ui.pill(c, panel.right - ui.dp(6f), content.top + (viewport - th) * pos, ui.dp(3f), th, 0x55FFFFFF, alpha)
        }
    }

    private fun drawActivityChip(c: Canvas, right: Float, cy: Float, a: Activity, detail: String, busy: Boolean, t: Float, alpha: Float, scale: Float) {
        ui.text.textSize = ui.dp(12f) * scale
        val label = if (busy || a == Activity.LISTENING || a == Activity.WAITING) a.label else if (a == Activity.ERROR) "Problem" else "Ready"
        val tw = ui.text.measureText(label)
        val h = ui.dp(28f) * scale
        val w = tw + ui.dp(40f)
        r.set(right - w, cy - h / 2, right, cy + h / 2)
        ui.fill.color = Pal.alpha(0x22FFFFFF, alpha); c.drawRoundRect(r, h / 2, h / 2, ui.fill)
        // mini mascot head
        val u = h / 14f
        px.at(c, u, r.left + ui.dp(8f), r.top + h * 0.22f, alpha)
        val bob = if (busy) (sin(t * 8f) * 0.6f) else 0f
        px.rect(0f, bob, 8f, 6f, Pal.CLAUDE)
        px.rect(1.5f, 1.5f + bob, 1f, 1.5f, Pal.INK); px.rect(5.5f, 1.5f + bob, 1f, 1.5f, Pal.INK)
        px.rect(-1.5f, 3f + bob, 1.5f, 2f, Pal.CLAUDE); px.rect(8f, 3f + bob, 1.5f, 2f, Pal.CLAUDE)
        ui.text.color = Pal.SNOW
        ui.line(c, label, ui.text, r.left + ui.dp(30f), cy + ui.text.textSize * 0.36f, tw + 4, alpha)
    }

    private fun bodyPaint(m: ChatMessage, scale: Float): TextPaint {
        ui.text.textSize = ui.dp(if (m.role == Role.TOOL) 13f else 15f) * scale
        return ui.text
    }

    private fun segments(text: String, driving: Boolean): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        val parts = text.split("```")
        parts.forEachIndexed { i, p ->
            if (i % 2 == 1) {
                val code = p.substringAfter('\n', p).trimEnd()
                if (driving) out += "‹code shown when parked›" to false
                else {
                    val more = if (code.lines().size > 14) "\n…" else ""
                    out += (code.lines().take(14).joinToString("\n") + more) to true
                }
            } else {
                val clean = p.replace(Regex("^#{1,6}\\s*", RegexOption.MULTILINE), "")
                    .replace("**", "").replace(Regex("`([^`]*)`"), "$1").trim()
                if (clean.isNotEmpty()) out += clean to false
            }
        }
        return out
    }

    private fun measure(m: ChatMessage, maxW: Float, scale: Float, driving: Boolean): Float {
        val inner = (maxW - ui.dp(24f)).toInt()
        var h = 0f
        if (m.text.isNotBlank()) {
            if (m.role == Role.TOOL || m.role == Role.SYSTEM) {
                h += ui.layout(m.text, bodyPaint(m, scale), inner, 2).height
            } else {
                for ((s, code) in segments(m.text, driving)) {
                    if (code) { mono.textSize = ui.dp(12f) * scale; h += ui.layout(s, mono, inner - ui.dp(12f).toInt()).height + ui.dp(14f) }
                    else h += ui.layout(s, bodyPaint(m, scale), inner, if (driving) 6 else Int.MAX_VALUE).height
                    h += ui.dp(6f)
                }
            }
        }
        for (item in m.media) h += mediaHeight(item, maxW, scale) + ui.dp(8f)
        return h + if (m.role == Role.TOOL) ui.dp(8f) else ui.dp(20f)
    }

    private fun mediaHeight(item: MediaItem, maxW: Float, scale: Float) = when (item.kind) {
        MediaKind.AUDIO -> ui.dp(52f) * scale
        else -> min(maxW * 0.5625f, ui.dp(220f) * scale)
    }

    private fun drawMessage(c: Canvas, m: ChatMessage, content: RectF, top: Float, maxW: Float, scale: Float, driving: Boolean, alpha: Float, t: Float, thumb: (MediaItem) -> Bitmap?) {
        val inner = (maxW - ui.dp(24f)).toInt()
        when (m.role) {
            Role.TOOL -> {
                val p = bodyPaint(m, scale)
                p.color = Pal.MUTED
                val l = ui.layout(m.text, p, inner, 2)
                val dotColor = if (m.activity == Activity.ERROR) Pal.RED else Pal.CLAUDE_LIGHT
                ui.fill.color = Pal.alpha(dotColor, alpha); c.drawCircle(content.left + ui.dp(8f), top + ui.dp(4f) + p.textSize * 0.6f, ui.dp(3.5f), ui.fill)
                ui.draw(c, l, content.left + ui.dp(20f), top + ui.dp(4f), alpha)
                p.color = Pal.SNOW
                return
            }
            Role.SYSTEM -> {
                val p = bodyPaint(m, scale)
                p.color = 0xFFFFB4A8.toInt()
                val l = ui.layout(m.text, p, content.width().toInt(), 2, Layout.Alignment.ALIGN_CENTER)
                ui.draw(c, l, content.left, top + ui.dp(8f), alpha)
                p.color = Pal.SNOW
                return
            }
            else -> Unit
        }
        val isUser = m.role == Role.USER
        val segs = if (m.text.isNotBlank()) segments(m.text, driving) else emptyList()
        // bubble width = widest line
        var bw = 0f
        val layouts = segs.map { (s, code) ->
            val l = if (code) { mono.textSize = ui.dp(12f) * scale; ui.layout(s, mono, inner - ui.dp(12f).toInt()) } else ui.layout(s, bodyPaint(m, scale), inner, if (driving) 6 else Int.MAX_VALUE)
            for (i in 0 until l.lineCount) bw = max(bw, l.getLineWidth(i) + if (code) ui.dp(12f) else 0f)
            l to code
        }
        if (m.media.isNotEmpty()) bw = max(bw, maxW - ui.dp(24f))
        val bubbleW = bw + ui.dp(24f)
        val h = measure(m, maxW, scale, driving) - ui.dp(8f)
        val left = if (isUser) content.right - bubbleW else content.left
        r.set(left, top, left + bubbleW, top + h)
        ui.fill.color = Pal.alpha(if (isUser) Pal.CLAUDE else 0xFF1B2856.toInt(), alpha)
        c.drawRoundRect(r, ui.dp(16f), ui.dp(16f), ui.fill)
        var y = top + ui.dp(10f)
        for ((l, code) in layouts) {
            if (code) {
                val cr = RectF(left + ui.dp(10f), y, left + bubbleW - ui.dp(10f), y + l.height + ui.dp(12f))
                ui.fill.color = Pal.alpha(0xFF070B18.toInt(), alpha); c.drawRoundRect(cr, ui.dp(8f), ui.dp(8f), ui.fill)
                ui.draw(c, l, cr.left + ui.dp(6f), y + ui.dp(6f), alpha)
                y += l.height + ui.dp(14f)
            } else {
                ui.draw(c, l, left + ui.dp(12f), y, alpha)
                y += l.height
            }
            y += ui.dp(6f)
        }
        if (m.streaming && sin(t * 8f) > 0) { ui.fill.color = Pal.alpha(Pal.WHITE, alpha); c.drawRect(left + ui.dp(12f), y - ui.dp(4f), left + ui.dp(20f), y - ui.dp(2f), ui.fill) }
        for (item in m.media) {
            val mh = mediaHeight(item, maxW, scale)
            val mr = RectF(left + ui.dp(10f), y, left + bubbleW - ui.dp(10f), y + mh)
            drawMediaCard(c, mr, item, thumb(item), alpha, t, scale)
            mediaRects += RectF(mr) to item
            y += mh + ui.dp(8f)
        }
    }

    fun drawMediaCard(c: Canvas, mr: RectF, item: MediaItem, bmp: Bitmap?, alpha: Float, t: Float, scale: Float) {
        ui.fill.color = Pal.alpha(0xFF0A0F22.toInt(), alpha)
        c.drawRoundRect(mr, ui.dp(12f), ui.dp(12f), ui.fill)
        if (item.kind == MediaKind.AUDIO) {
            val bars = 24
            val bw = (mr.width() - ui.dp(70f)) / bars
            ui.fill.color = Pal.alpha(Pal.CLAUDE, alpha)
            c.drawCircle(mr.left + ui.dp(26f), mr.centerY(), ui.dp(16f), ui.fill)
            playGlyph(c, mr.left + ui.dp(26f), mr.centerY(), ui.dp(7f), alpha)
            for (i in 0 until bars) {
                val hgt = ui.dp(6f) + ui.dp(22f) * (0.3f + 0.7f * kotlin.math.abs(sin(i * 1.7f + item.id.hashCode())))
                ui.pill(c, mr.left + ui.dp(52f) + i * bw, mr.centerY() - hgt / 2, bw * 0.55f, hgt, 0xAAFFFFFF.toInt(), alpha)
            }
            ui.text.textSize = ui.dp(11f) * scale
            ui.text.color = Pal.MUTED
            val dur = "${item.durationMs / 60000}:${"%02d".format((item.durationMs / 1000) % 60)}"
            ui.line(c, dur, ui.text, mr.right - ui.dp(36f), mr.bottom - ui.dp(6f), ui.dp(36f), alpha)
            ui.text.color = Pal.SNOW
            return
        }
        if (bmp != null) {
            c.save()
            path.reset(); path.addRoundRect(mr, ui.dp(12f), ui.dp(12f), Path.Direction.CW); c.clipPath(path)
            val s = max(mr.width() / bmp.width, mr.height() / bmp.height)
            val dw = bmp.width * s; val dh = bmp.height * s
            val dst = RectF(mr.centerX() - dw / 2, mr.centerY() - dh / 2, mr.centerX() + dw / 2, mr.centerY() + dh / 2)
            val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { this.alpha = (255 * alpha).toInt() }
            c.drawBitmap(bmp, null, dst, p)
            c.restore()
        } else {
            // loading shimmer
            val x = mr.left + ((t * 0.8f) % 1f) * mr.width()
            ui.fill.color = Pal.alpha(0x14FFFFFF, alpha); c.drawRect(x - ui.dp(30f), mr.top, x + ui.dp(30f), mr.bottom, ui.fill)
        }
        if (item.kind == MediaKind.VIDEO) {
            ui.fill.color = Pal.alpha(0xAA000000.toInt(), alpha); c.drawCircle(mr.centerX(), mr.centerY(), ui.dp(24f), ui.fill)
            playGlyph(c, mr.centerX(), mr.centerY(), ui.dp(10f), alpha)
        }
    }

    private fun playGlyph(c: Canvas, cx: Float, cy: Float, s: Float, alpha: Float) {
        path.reset(); path.moveTo(cx - s * 0.5f, cy - s); path.lineTo(cx + s, cy); path.lineTo(cx - s * 0.5f, cy + s); path.close()
        ui.fill.color = Pal.alpha(Pal.WHITE, alpha); c.drawPath(path, ui.fill)
    }
}
