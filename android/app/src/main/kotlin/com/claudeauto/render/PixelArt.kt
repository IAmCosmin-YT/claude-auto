package com.claudeauto.render

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.floor
import kotlin.math.roundToInt

/** Palette: Claude terracotta + a winter night. */
object Pal {
    const val CLAUDE = 0xFFD97757.toInt()
    const val CLAUDE_LIGHT = 0xFFE99A7E.toInt()
    const val CLAUDE_DARK = 0xFFB85C3F.toInt()
    const val CLAUDE_DEEP = 0xFF9A4A33.toInt()
    const val INK = 0xFF141414.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val SNOW = 0xFFEAF0FF.toInt()
    const val SNOW_SHADE = 0xFFB9C7EE.toInt()
    const val SNOW_DEEP = 0xFF8FA3D6.toInt()
    const val SKY_TOP = 0xFF050A1E.toInt()
    const val SKY_MID = 0xFF0C1840.toInt()
    const val SKY_LOW = 0xFF1C2E68.toInt()
    const val HILL_FAR = 0xFF1A2A5C.toInt()
    const val HILL_NEAR = 0xFF223874.toInt()
    const val PINE = 0xFF1B4A3C.toInt()
    const val PINE_DARK = 0xFF123328.toInt()
    const val PINE_LIGHT = 0xFF2A6B53.toInt()
    const val TRUNK = 0xFF5A3726.toInt()
    const val GOLD = 0xFFFFD166.toInt()
    const val RED = 0xFFE5484D.toInt()
    const val GREEN = 0xFF46C37B.toInt()
    const val BLUE = 0xFF5AA9FF.toInt()
    const val PURPLE = 0xFFB18CFF.toInt()
    const val GLASS = 0xE00B1430.toInt()
    const val GLASS_LIGHT = 0x26FFFFFF
    const val MUTED = 0xFF93A3CC.toInt()
    const val KEYBOARD = 0xFF262B38.toInt()
    const val KEY = 0xFF454D63.toInt()
    const val SCREEN_GREEN = 0xFF7CF29C.toInt()

    fun alpha(color: Int, a: Float): Int = Color.argb((Color.alpha(color) * a.coerceIn(0f, 1f)).roundToInt(), Color.red(color), Color.green(color), Color.blue(color))

    fun lerp(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * k).roundToInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * k).roundToInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * k).roundToInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).roundToInt(),
        )
    }
}

/**
 * Draws on a pixel grid: every shape is a whole number of "art pixels" of [unit] screen pixels,
 * snapped to screen pixels, so the character stays crisp at any car display size.
 */
class Pixels {
    val paint = Paint().apply { isAntiAlias = false; isFilterBitmap = false; style = Paint.Style.FILL }
    private val r = RectF()
    lateinit var canvas: Canvas
    var unit = 4f
    var ox = 0f
    var oy = 0f
    var alpha = 1f

    fun at(canvas: Canvas, unit: Float, ox: Float, oy: Float, alpha: Float = 1f): Pixels {
        this.canvas = canvas; this.unit = unit; this.ox = ox; this.oy = oy; this.alpha = alpha
        return this
    }

    private fun snap(v: Float) = floor(v + 0.5f)

    fun rect(x: Float, y: Float, w: Float, h: Float, color: Int, a: Float = 1f) {
        if (w <= 0f || h <= 0f) return
        paint.color = if (alpha * a >= 0.999f) color else Pal.alpha(color, alpha * a)
        r.set(snap(ox + x * unit), snap(oy + y * unit), snap(ox + (x + w) * unit), snap(oy + (y + h) * unit))
        canvas.drawRect(r, paint)
    }

    fun rect(x: Int, y: Int, w: Int, h: Int, color: Int, a: Float = 1f) = rect(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat(), color, a)

    fun px(x: Float, y: Float, color: Int, a: Float = 1f) = rect(x, y, 1f, 1f, color, a)

    /** Draws a small bitmap described by strings; '.' is transparent, other chars map via [colors]. */
    fun sprite(x: Float, y: Float, rows: Array<String>, colors: Map<Char, Int>, a: Float = 1f, scale: Float = 1f) {
        for ((j, row) in rows.withIndex()) {
            var i = 0
            while (i < row.length) {
                val c = row[i]
                if (c == '.' || c == ' ') { i++; continue }
                // merge horizontal runs of the same colour into one rect
                var n = 1
                while (i + n < row.length && row[i + n] == c) n++
                colors[c]?.let { rect(x + i * scale, y + j * scale, n * scale, scale, it, a) }
                i += n
            }
        }
    }
}

/** Tiny 3x5 pixel font for labels drawn in the art layer ("REC", "</>", digits). */
object PixelFont {
    private val glyphs = mapOf(
        'R' to arrayOf("##.", "#.#", "##.", "#.#", "#.#"),
        'E' to arrayOf("###", "#..", "##.", "#..", "###"),
        'C' to arrayOf(".##", "#..", "#..", "#..", ".##"),
        '<' to arrayOf("..#", ".#.", "#..", ".#.", "..#"),
        '>' to arrayOf("#..", ".#.", "..#", ".#.", "#.."),
        '/' to arrayOf("..#", "..#", ".#.", "#..", "#.."),
        '{' to arrayOf(".##", ".#.", "#..", ".#.", ".##"),
        '}' to arrayOf("##.", ".#.", "..#", ".#.", "##."),
        ';' to arrayOf("...", ".#.", "...", ".#.", "#.."),
        '=' to arrayOf("...", "###", "...", "###", "..."),
        '(' to arrayOf(".#.", "#..", "#..", "#..", ".#."),
        ')' to arrayOf(".#.", "..#", "..#", "..#", ".#."),
        '?' to arrayOf("##.", "..#", ".#.", "...", ".#."),
        '!' to arrayOf(".#.", ".#.", ".#.", "...", ".#."),
        '_' to arrayOf("...", "...", "...", "...", "###"),
        'P' to arrayOf("##.", "#.#", "##.", "#..", "#.."),
        'Z' to arrayOf("###", "..#", ".#.", "#..", "###"),
        'z' to arrayOf("...", "###", ".#.", "#..", "###"),
        '♪' to arrayOf(".##", ".#.", ".#.", "##.", "##."),
        '+' to arrayOf("...", ".#.", "###", ".#.", "..."),
        '0' to arrayOf("###", "#.#", "#.#", "#.#", "###"),
        '1' to arrayOf(".#.", "##.", ".#.", ".#.", "###"),
    )

    fun draw(p: Pixels, x: Float, y: Float, text: String, color: Int, a: Float = 1f, scale: Float = 1f) {
        var cx = x
        for (ch in text) {
            glyphs[ch]?.let { p.sprite(cx, y, it, mapOf('#' to color), a, scale) }
            cx += 4 * scale
        }
    }

    fun width(text: String, scale: Float = 1f) = text.length * 4 * scale - scale
}

/** Easing helpers. */
object Ease {
    fun outBack(t: Float): Float { val c1 = 1.70158f; val c3 = c1 + 1; val x = t - 1; return 1 + c3 * x * x * x + c1 * x * x }
    fun outCubic(t: Float): Float { val x = 1 - t; return 1 - x * x * x }
    fun inOut(t: Float): Float = if (t < 0.5f) 4 * t * t * t else 1 - Math.pow((-2.0 * t + 2), 3.0).toFloat() / 2
    fun outBounce(t0: Float): Float {
        var t = t0
        val n1 = 7.5625f; val d1 = 2.75f
        return when {
            t < 1 / d1 -> n1 * t * t
            t < 2 / d1 -> { t -= 1.5f / d1; n1 * t * t + 0.75f }
            t < 2.5 / d1 -> { t -= 2.25f / d1; n1 * t * t + 0.9375f }
            else -> { t -= 2.625f / d1; n1 * t * t + 0.984375f }
        }
    }
    fun clamp01(t: Float) = t.coerceIn(0f, 1f)
}
