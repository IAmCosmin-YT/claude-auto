package com.claudeauto.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import com.claudeauto.core.AppSettings
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * The winter night: navy gradient sky, twinkling stars, a soft aurora, moon, drifting clouds,
 * snowy hills, pine trees with blinking lights, presents, a glowing garland and falling pixel
 * snow. Static layers are cached in bitmaps; only the light and motion are drawn per frame.
 */
class Backdrop {
    private val px = Pixels()
    private val smooth = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rnd = Random(7)

    private var w = 0; private var h = 0
    private var area = Rect()
    var unit = 4f; private set
    var groundY = 0f; private set
    private var skyBmp: Bitmap? = null
    private var landBmp: Bitmap? = null
    private var settingsKey = ""

    private class Star(val x: Float, val y: Float, val size: Int, val phase: Float, val speed: Float, val sparkle: Boolean)
    private class Flake(var x: Float, var y: Float, var vy: Float, var size: Float, var phase: Float, val layer: Int, var a: Float)
    private class Cloud(var x: Float, val y: Float, val scale: Float, val speed: Float, val shape: Int, val a: Float)
    private class Light(val x: Float, val y: Float, val color: Int, val phase: Float)
    private class Burst(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, val size: Float)

    private var stars = listOf<Star>()
    private val flakes = mutableListOf<Flake>()
    private val clouds = mutableListOf<Cloud>()
    private val lights = mutableListOf<Light>()
    private val bursts = mutableListOf<Burst>()
    private var treeTopX = 0f; private var treeTopY = 0f
    private var moonX = 0f; private var moonY = 0f; private var moonR = 0f

    /** Wind gust strength, nudged by random events. */
    var gust = 0f
    /** Head wind while the car drives (0 = parked … ~1.2 = fast): snow streams sideways past Claude. */
    var wind = 0f
    private var windNow = 0f

    fun layout(width: Int, height: Int, visible: Rect, s: AppSettings) {
        val key = "${s.decorations}${s.stars}"
        if (width == w && height == h && visible == area && key == settingsKey) return
        w = width; h = height; area = Rect(visible); settingsKey = key
        val vh = visible.height().toFloat().coerceAtLeast(1f)
        val vw = visible.width().toFloat().coerceAtLeast(1f)
        unit = max(2f, (min(vw, vh) / 110f).roundToInt().toFloat())
        groundY = visible.top + vh * 0.82f
        buildStars(s)
        buildClouds()
        buildSky()
        buildLand(s)
        flakes.clear()
    }

    // ---- static layers -------------------------------------------------------------------------

    private fun buildSky() {
        val bmp = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint()
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), intArrayOf(Pal.SKY_TOP, Pal.SKY_MID, Pal.SKY_LOW, 0xFF2B3F7E.toInt()), floatArrayOf(0f, 0.45f, 0.8f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        // horizon glow
        p.shader = RadialGradient(area.exactCenterX(), groundY, max(w, h) * 0.6f, intArrayOf(0x334B6BD6, 0x00000000), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        skyBmp?.recycle(); skyBmp = bmp
        moonR = unit * 7
        moonX = area.right - area.width() * 0.16f
        moonY = area.top + area.height() * 0.17f
    }

    private fun buildStars(s: AppSettings) {
        val n = if (s.stars) ((area.width() * area.height()) / 9000f).roundToInt().coerceIn(25, 140) else 0
        stars = List(n) {
            Star(
                x = area.left + rnd.nextFloat() * area.width(),
                y = area.top + rnd.nextFloat() * area.height() * 0.6f,
                size = if (rnd.nextFloat() < 0.12f) 2 else 1,
                phase = rnd.nextFloat() * 6.28f,
                speed = 0.6f + rnd.nextFloat() * 2.2f,
                sparkle = rnd.nextFloat() < 0.08f,
            )
        }
    }

    private fun buildClouds() {
        clouds.clear()
        repeat(4) { i ->
            clouds += Cloud(
                x = area.left + rnd.nextFloat() * area.width(),
                y = area.top + area.height() * (0.08f + 0.12f * i + rnd.nextFloat() * 0.05f),
                scale = 0.8f + rnd.nextFloat() * 0.8f, speed = 4f + rnd.nextFloat() * 8f, shape = i % 3, a = 0.10f + rnd.nextFloat() * 0.12f,
            )
        }
    }

    private fun buildLand(s: AppSettings) {
        val bmp = Bitmap.createBitmap(max(1, w), max(1, h), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val u = unit
        px.at(c, u, 0f, 0f)
        val cols = (w / u).toInt() + 2
        // far hills
        for (i in 0 until cols) {
            val x = i.toFloat()
            val hh = (sin(x * 0.045f) * 6 + sin(x * 0.11f + 1.3f) * 3 + 14)
            val top = groundY / u - hh
            px.rect(x, top, 1f, h / u - top, Pal.HILL_FAR)
            px.rect(x, top, 1f, 1f, 0xFF3A5196.toInt())
        }
        // near hills with snow caps
        for (i in 0 until cols) {
            val x = i.toFloat()
            val hh = (sin(x * 0.07f + 2f) * 4 + sin(x * 0.023f) * 3 + 7)
            val top = groundY / u - hh
            px.rect(x, top, 1f, h / u - top, Pal.HILL_NEAR)
            px.rect(x, top, 1f, 2f, 0xFF7E93D0.toInt())
            px.rect(x, top, 1f, 1f, Pal.SNOW_SHADE)
        }
        // snow ground
        val gTop = groundY / u
        for (i in 0 until cols) {
            val x = i.toFloat()
            val bump = (sin(x * 0.19f) * 1.2f + sin(x * 0.05f + 0.7f) * 1.5f).roundToInt()
            px.rect(x, gTop - 1 + bump * 0.5f, 1f, h / u, Pal.SNOW)
        }
        px.rect(0f, gTop + 3, cols.toFloat(), h / u, 0xFFD3DDF8.toInt())
        px.rect(0f, gTop + 8, cols.toFloat(), h / u, Pal.SNOW_SHADE)
        // sparkles in the snow
        repeat(cols / 3) { px.px(rnd.nextInt(cols).toFloat(), gTop + 1 + rnd.nextInt(12), Pal.WHITE) }

        lights.clear()
        if (s.decorations) {
            val vw = area.width() / u
            val left = area.left / u
            drawPine(left + vw * 0.13f, gTop + 1, 0.42f * area.height() / u, true)
            drawPine(left + vw * 0.90f, gTop + 1, 0.27f * area.height() / u, false)
            drawPine(left + vw * 0.80f, gTop + 0, 0.17f * area.height() / u, false)
            // presents under the big tree
            drawPresent(left + vw * 0.13f + 6, gTop - 5, 6, 5, Pal.RED, Pal.GOLD)
            drawPresent(left + vw * 0.13f - 10, gTop - 4, 5, 4, Pal.BLUE, Pal.WHITE)
            drawPresent(left + vw * 0.13f + 13, gTop - 3, 4, 3, Pal.GREEN, Pal.RED)
            // a tiny snowman on the right
            drawSnowman(left + vw * 0.70f, gTop)
        }
        landBmp?.recycle(); landBmp = bmp
    }

    private fun drawPine(cx: Float, base: Float, height: Float, big: Boolean) {
        val hgt = height.coerceAtLeast(12f)
        val trunkH = (hgt * 0.1f).coerceAtLeast(2f)
        px.rect(cx - 1, base - trunkH, 3f, trunkH, Pal.TRUNK)
        val tiers = if (big) 4 else 3
        val tierH = (hgt - trunkH) / tiers
        val lightColors = intArrayOf(Pal.RED, Pal.GOLD, Pal.GREEN, Pal.BLUE, Pal.PURPLE)
        for (t in 0 until tiers) {
            val bottom = base - trunkH - t * tierH * 0.78f
            val halfW = (hgt * 0.36f) * (1f - t / (tiers + 0.6f))
            val rows = tierH.roundToInt().coerceAtLeast(3)
            for (r in 0 until rows) {
                val y = bottom - r
                val hw = (halfW * (1f - r / rows.toFloat())).roundToInt().coerceAtLeast(1)
                px.rect(cx - hw, y - 1, hw * 2f + 1, 1f, if (r % 3 == 0) Pal.PINE_DARK else Pal.PINE)
                px.rect(cx - hw, y - 1, 1f, 1f, Pal.PINE_DARK)
                if (r < 2) {
                    // snow resting on the tier edge
                    px.rect(cx - hw, y - 1, (hw * 0.6f).coerceAtLeast(1f), 1f, Pal.SNOW)
                    px.rect(cx + hw * 0.4f, y - 1, (hw * 0.6f).coerceAtLeast(1f), 1f, Pal.SNOW_SHADE)
                }
                if (r % 2 == 1) px.rect(cx + hw * 0.2f, y - 1, (hw * 0.5f).coerceAtLeast(1f), 1f, Pal.PINE_LIGHT, 0.6f)
            }
            // light garland on the tier
            if (big || t < 2) {
                val n = (halfW / 2.2f).roundToInt().coerceAtLeast(2)
                for (k in 0..n) {
                    val f = k / n.toFloat()
                    val lx = cx - halfW * 0.85f + halfW * 1.7f * f
                    val ly = bottom - rows * 0.35f + sin(f * PI.toFloat()) * 1.5f
                    lights += Light(lx * unit, ly * unit, lightColors[(k + t) % lightColors.size], rnd.nextFloat() * 6.28f)
                }
            }
            if (t == tiers - 1) { treeTopX = cx * unit; treeTopY = (bottom - rows - 2) * unit }
        }
        if (!big) return
    }

    private fun drawPresent(x: Float, y: Float, w: Int, h: Int, color: Int, ribbon: Int) {
        px.rect(x, y, w.toFloat(), h.toFloat(), color)
        px.rect(x, y, w.toFloat(), 1f, Pal.lerp(color, Pal.WHITE, 0.25f))
        px.rect(x + w / 2f - 0.5f, y, 1f, h.toFloat(), ribbon)
        px.rect(x, y + h / 2f - 0.5f, w.toFloat(), 1f, ribbon)
        px.rect(x + w / 2f - 1.5f, y - 1, 1f, 1f, ribbon)
        px.rect(x + w / 2f + 0.5f, y - 1, 1f, 1f, ribbon)
    }

    private fun drawSnowman(x: Float, base: Float) {
        px.sprite(x, base - 12, arrayOf(
            "..###..",
            ".#####.",
            ".#k#k#.",
            ".##o##.",
            "..###..",
            ".rrrrr.",
            "#######",
            "###k###",
            "#######",
            "###k###",
            "#######",
            ".#####.",
        ), mapOf('#' to Pal.SNOW, 'k' to Pal.INK, 'o' to 0xFFFF9A3C.toInt(), 'r' to Pal.RED))
    }

    // ---- per frame -----------------------------------------------------------------------------

    /** Sky, stars, aurora, moon, far clouds, far snow and the landscape. */
    fun drawBack(c: Canvas, t: Float, dt: Float, s: AppSettings, calm: Boolean) {
        skyBmp?.let { c.drawBitmap(it, 0f, 0f, null) }
        drawAurora(c, t)
        px.at(c, 1f, 0f, 0f)
        for (st in stars) {
            val tw = if (calm) 0.75f else 0.45f + 0.55f * (0.5f + 0.5f * sin(t * st.speed + st.phase))
            val sz = st.size * unit * 0.5f
            px.paint.color = Pal.alpha(0xFFE8EEFF.toInt(), tw)
            c.drawRect(st.x, st.y, st.x + sz.coerceAtLeast(1f), st.y + sz.coerceAtLeast(1f), px.paint)
            if (st.sparkle && tw > 0.85f) {
                px.paint.color = Pal.alpha(0xFFE8EEFF.toInt(), (tw - 0.85f) * 5f)
                c.drawRect(st.x - sz, st.y, st.x + sz * 2, st.y + sz.coerceAtLeast(1f), px.paint)
                c.drawRect(st.x, st.y - sz, st.x + sz.coerceAtLeast(1f), st.y + sz * 2, px.paint)
            }
        }
        drawMoon(c, t)
        for (cl in clouds) {
            if (!calm) cl.x += cl.speed * dt * (1f + gust)
            val cw = cloudWidth(cl.scale)
            if (cl.x > area.right + 10) cl.x = area.left - cw
            drawCloud(c, cl.x, cl.y, cl.scale, cl.shape, cl.a)
        }
        if (s.snow) drawSnow(c, t, dt, s, layer = 0, calm = calm)
        landBmp?.let { c.drawBitmap(it, 0f, 0f, null) }
        if (s.decorations) drawLights(c, t, calm)
    }

    /** Snow in front of the character, festive garland and impact bursts. */
    fun drawFront(c: Canvas, t: Float, dt: Float, s: AppSettings, calm: Boolean) {
        if (s.snow) drawSnow(c, t, dt, s, layer = 1, calm = calm)
        if (s.decorations) drawGarland(c, t, calm)
        drawBursts(c, dt)
        gust = (gust - dt * 0.5f).coerceAtLeast(0f)
        windNow += (wind - windNow) * kotlin.math.min(1f, dt * 1.5f)
    }

    private fun drawAurora(c: Canvas, t: Float) {
        val top = area.top.toFloat()
        val bandH = area.height() * 0.32f
        val step = unit * 2
        var x = area.left.toFloat()
        var i = 0
        while (x < area.right) {
            val k = i * 0.08f
            val a = (0.5f + 0.5f * sin(k + t * 0.35f)) * (0.5f + 0.5f * sin(k * 0.37f - t * 0.21f))
            val y0 = top + area.height() * 0.06f + sin(k * 0.6f + t * 0.25f) * unit * 4
            val color = Pal.lerp(0xFF3BE3B0.toInt(), 0xFF8A6CFF.toInt(), 0.5f + 0.5f * sin(k * 0.3f + t * 0.1f))
            smooth.shader = LinearGradient(0f, y0, 0f, y0 + bandH, intArrayOf(Pal.alpha(color, 0.13f * a), 0), null, Shader.TileMode.CLAMP)
            c.drawRect(x, y0, x + step, y0 + bandH, smooth)
            x += step; i++
        }
        smooth.shader = null
    }

    private fun drawMoon(c: Canvas, t: Float) {
        smooth.shader = RadialGradient(moonX, moonY, moonR * 4f, intArrayOf(0x40FFF3D6, 0x10FFF3D6, 0x00000000), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(moonX, moonY, moonR * 4f, smooth)
        smooth.shader = null
        val u = unit
        px.at(c, u, moonX - 7 * u, moonY - 7 * u)
        px.sprite(0f, 0f, arrayOf(
            "....#####.....",
            "..#########...",
            ".####o#####...",
            ".##########...",
            "######o####...",
            "#########.....",
            "#####oo##.....",
            "########......",
            "#########.....",
            "##o#######....",
            ".##########...",
            ".###########..",
            "..#########...",
            "....#####.....",
        ), mapOf('#' to 0xFFFFF4D9.toInt(), 'o' to 0xFFE8D9B5.toInt()))
    }

    private val cloudShapes = arrayOf(
        arrayOf("....####......", "..########.###", ".#############", "##############", ".############."),
        arrayOf("......###.....", "..#########...", "#############.", ".############."),
        arrayOf("...####...###.", ".###########..", "##############", "..##########.."),
    )

    private fun cloudWidth(scale: Float) = 14 * unit * 2 * scale

    fun drawCloud(c: Canvas, x: Float, y: Float, scale: Float, shape: Int, a: Float, color: Int = 0xFFA9BBEF.toInt()) {
        px.at(c, unit * 2 * scale, x, y)
        px.sprite(0f, 0f, cloudShapes[shape % cloudShapes.size], mapOf('#' to color), a)
        px.sprite(1f, 0f, arrayOf(cloudShapes[shape % cloudShapes.size][0]), mapOf('#' to Pal.WHITE), a * 0.6f)
    }

    private fun drawLights(c: Canvas, t: Float, calm: Boolean) {
        for (l in lights) {
            val on = if (calm) 0.8f else (0.35f + 0.65f * (0.5f + 0.5f * sin(t * 2.2f + l.phase)))
            smooth.shader = RadialGradient(l.x + unit / 2, l.y + unit / 2, unit * 3, intArrayOf(Pal.alpha(l.color, 0.45f * on), 0), null, Shader.TileMode.CLAMP)
            c.drawCircle(l.x + unit / 2, l.y + unit / 2, unit * 3, smooth)
            smooth.shader = null
            px.paint.color = Pal.lerp(Pal.alpha(l.color, 0.6f), Pal.WHITE, on * 0.35f)
            c.drawRect(l.x, l.y, l.x + unit, l.y + unit, px.paint)
        }
        if (treeTopX != 0f) {
            val pulse = if (calm) 1f else 0.75f + 0.25f * sin(t * 1.7f)
            smooth.shader = RadialGradient(treeTopX + unit / 2, treeTopY + unit, unit * 9 * pulse, intArrayOf(0x66FFD166, 0x00FFD166), null, Shader.TileMode.CLAMP)
            c.drawCircle(treeTopX + unit / 2, treeTopY + unit, unit * 9, smooth)
            smooth.shader = null
            px.at(c, unit, treeTopX - 2 * unit, treeTopY - 2 * unit)
            px.sprite(0f, 0f, arrayOf("..#..", ".###.", "#####", ".###.", ".#.#."), mapOf('#' to Pal.GOLD))
            px.px(2f, 2f, Pal.WHITE)
        }
    }

    private fun drawGarland(c: Canvas, t: Float, calm: Boolean) {
        val left = area.left.toFloat(); val right = area.right.toFloat()
        val y0 = area.top + unit * 3
        val sag = area.height() * 0.06f
        val n = (area.width() / (unit * 14)).roundToInt().coerceIn(6, 26)
        val colors = intArrayOf(Pal.RED, Pal.GOLD, Pal.GREEN, Pal.BLUE, Pal.PURPLE)
        // the wire, drawn as pixel steps
        px.at(c, 1f, 0f, 0f)
        var x = left
        while (x < right) {
            val f = (x - left) / (right - left)
            val y = y0 + sag * (1 - (2 * f - 1).let { it * it }) + (if (calm) 0f else sin(t * 0.8f) * unit * 0.4f)
            px.paint.color = 0xFF0F2A22.toInt()
            c.drawRect(x, y, x + unit, y + unit * 0.6f, px.paint)
            x += unit
        }
        for (k in 1 until n) {
            val f = k / n.toFloat()
            val bx = left + (right - left) * f
            val by = y0 + sag * (1 - (2 * f - 1).let { it * it }) + unit + (if (calm) 0f else sin(t * 0.8f) * unit * 0.4f)
            val color = colors[k % colors.size]
            val chase = if (calm) 1f else 0.3f + 0.7f * (0.5f + 0.5f * sin(t * 3f - k * 0.9f))
            smooth.shader = RadialGradient(bx, by + unit, unit * 3.5f, intArrayOf(Pal.alpha(color, 0.5f * chase), 0), null, Shader.TileMode.CLAMP)
            c.drawCircle(bx, by + unit, unit * 3.5f, smooth)
            smooth.shader = null
            px.paint.color = 0xFF2B2B2B.toInt()
            c.drawRect(bx - unit * 0.5f, by - unit * 0.4f, bx + unit * 0.5f, by + unit * 0.2f, px.paint)
            px.paint.color = Pal.lerp(Pal.alpha(color, 0.75f), Pal.WHITE, chase * 0.3f)
            c.drawRect(bx - unit * 0.75f, by, bx + unit * 0.75f, by + unit * 2f, px.paint)
        }
    }

    private fun drawSnow(c: Canvas, t: Float, dt: Float, s: AppSettings, layer: Int, calm: Boolean) {
        val target = ((area.width() * area.height()) / 7000f * s.snowDensity).roundToInt().coerceIn(10, 260)
        val perLayer = if (layer == 0) (target * 0.6f).toInt() else (target * 0.4f).toInt()
        var count = flakes.count { it.layer == layer }
        while (count < perLayer) { flakes += newFlake(layer, randomY = true); count++ }
        val it = flakes.iterator()
        val speedK = if (calm) 0.5f else 1f
        while (it.hasNext()) {
            val f = it.next()
            if (f.layer != layer) continue
            f.y += f.vy * dt * speedK
            f.x += (sin(t * 0.9f + f.phase) * 6f + gust * 60f - windNow * 260f) * dt * (if (layer == 1) 1.4f else 0.8f) * speedK
            if (f.y > area.bottom + 4 || f.x > area.right + 20 || f.x < area.left - 20) {
                val nf = newFlake(layer, randomY = false)
                f.x = nf.x; f.y = nf.y; f.vy = nf.vy; f.size = nf.size; f.phase = nf.phase; f.a = nf.a
            }
            px.paint.color = Pal.alpha(Pal.SNOW, f.a)
            c.drawRect(f.x, f.y, f.x + f.size, f.y + f.size, px.paint)
        }
        if (count > perLayer) {
            var extra = count - perLayer
            flakes.removeAll { f -> if (f.layer == layer && extra > 0) { extra--; true } else false }
        }
    }

    private fun newFlake(layer: Int, randomY: Boolean): Flake {
        val near = layer == 1
        val size = (if (near) unit * (0.7f + rnd.nextFloat() * 0.8f) else unit * (0.35f + rnd.nextFloat() * 0.45f)).coerceAtLeast(1f).roundToInt().toFloat()
        return Flake(
            x = area.left - 20 + rnd.nextFloat() * (area.width() + 40),
            y = if (randomY) area.top + rnd.nextFloat() * area.height() else area.top - 10f - rnd.nextFloat() * 40,
            vy = if (near) unit * (7f + rnd.nextFloat() * 6f) else unit * (3f + rnd.nextFloat() * 4f),
            size = size, phase = rnd.nextFloat() * 6.28f, layer = layer,
            a = if (near) 0.85f + rnd.nextFloat() * 0.15f else 0.45f + rnd.nextFloat() * 0.3f,
        )
    }

    /** Snow puff (jump landings, snowballs). */
    fun burst(x: Float, y: Float, count: Int = 18, power: Float = 1f) {
        repeat(count) {
            val a = (rnd.nextFloat() * PI).toFloat()
            val sp = unit * (8 + rnd.nextFloat() * 22) * power
            bursts += Burst(x, y, cos(a) * sp * (if (rnd.nextBoolean()) 1 else -1), -abs(sin(a) * sp) - unit * 6, 0.6f + rnd.nextFloat() * 0.6f, unit * (0.5f + rnd.nextFloat() * 0.8f))
        }
    }

    /** Extra flakes falling from the sky (after a big jump). */
    fun snowShower(n: Int = 40) {
        repeat(n) { flakes += newFlake(1, randomY = false).also { f -> f.y = area.top - rnd.nextFloat() * area.height() * 0.4f } }
        gust = 0.6f
    }

    private fun drawBursts(c: Canvas, dt: Float) {
        val it = bursts.iterator()
        while (it.hasNext()) {
            val b = it.next()
            b.life -= dt
            if (b.life <= 0) { it.remove(); continue }
            b.vy += unit * 60 * dt
            b.x += b.vx * dt; b.y += b.vy * dt
            if (b.y > groundY) { b.y = groundY; b.vy *= -0.2f; b.vx *= 0.6f }
            px.paint.color = Pal.alpha(Pal.WHITE, (b.life * 1.6f).coerceAtMost(1f))
            c.drawRect(b.x, b.y, b.x + b.size, b.y + b.size, px.paint)
        }
    }
}
