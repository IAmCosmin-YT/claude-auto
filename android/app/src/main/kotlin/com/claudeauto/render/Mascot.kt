package com.claudeauto.render

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import com.claudeauto.core.Activity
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
 * The pixel Claude: a terracotta block with four legs, two arms and square eyes.
 * Body 16×12 art pixels, legs 2×5, arms 4×4 (proportions measured from the reference mascot).
 *
 * Every frame a [Pose] is composed from: the activity's base animation, a transition "pop" when
 * the activity changes, and at most one random event (santa hat, jump, dance, slip on ice...).
 */
class Mascot(private val backdrop: Backdrop) {

    enum class Eyes { NORMAL, WIDE, BLINK, HAPPY, FOCUS, CONFUSED, SLEEPY }
    enum class Mouth { NONE, SMILE, OPEN, O, WAVY, FROWN }
    enum class Arm { SIDE, UP, WAVE, TYPE, HOLD, EAR, CHIN, POINT, FLAIL }

    private class Pose {
        var x = 0f; var y = 0f // body offset in art pixels
        var sx = 1f; var sy = 1f; var tilt = 0f
        val legLift = FloatArray(4); var tuck = 0f
        var armL = Arm.SIDE; var armR = Arm.SIDE; var armPhase = 0f
        var eyes = Eyes.NORMAL; var ex = 0f; var ey = 0f
        var mouth = Mouth.NONE; var mouthOpen = 0f
        var blush = false
        fun reset() {
            x = 0f; y = 0f; sx = 1f; sy = 1f; tilt = 0f; legLift.fill(0f); tuck = 0f
            armL = Arm.SIDE; armR = Arm.SIDE; armPhase = 0f
            eyes = Eyes.NORMAL; ex = 0f; ey = 0f; mouth = Mouth.NONE; mouthOpen = 0f; blush = false
        }
    }

    enum class EventKind(val duration: Float, val weight: Int) {
        SANTA_HAT(1.7f, 3), JUMP_SNOW(1.5f, 4), CLOUD_BOUNCE(5.5f, 3), CATCH_FLAKE(3.8f, 4),
        SUNGLASSES(8f, 3), DANCE(5.2f, 3), WAVE(2.6f, 5), SLIP(3.0f, 3), HOP(0.7f, 4),
        // Driving reactions (weight 0: never random, triggered by the car's speed)
        BRAKE(0.9f, 0), HARD_BRAKE(1.5f, 0), PARKED(3.4f, 0), DEPART(1.3f, 0),
    }

    /** How the car is moving, from its speed. Null when the car does not report speed. */
    enum class DriveTier(val label: String) { PARKED("Parked"), STOPPED("Stopped"), CITY("City"), ROAD("Road"), HIGHWAY("Highway"), FAST("Fast") }

    private class Event(val kind: EventKind, val start: Float) {
        fun p(t: Float) = ((t - start) / kind.duration).coerceIn(0f, 1f)
        fun done(t: Float) = t - start >= kind.duration
    }

    private class Particle(
        var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, val maxLife: Float,
        val kind: Int, val color: Int, val glyph: String = "", val gravity: Float = 0f, val size: Float = 1f,
    )

    private val px = Pixels()
    private val glow = Paint().apply { isAntiAlias = false }
    private val rnd = Random(42)
    private val pose = Pose()

    var activity = Activity.IDLE; private set
    private var prevActivity = Activity.IDLE
    private var activitySince = 0f
    private var event: Event? = null
    private var nextEventAt = 6f
    private var nextBlinkAt = 2f
    private var blinkUntil = 0f
    private var lookX = 0f; private var lookY = 0f; private var lookTx = 0f; private var lookTy = 0f; private var nextLookAt = 1f
    private var hatOnUntil = 0f
    private var hatLandedAt = -10f
    private var shadesUntil = 0f
    private var codingShadesUntil = 0f
    private var nextCodingShadesAt = 8f
    private val particles = mutableListOf<Particle>()
    private var lastGlyphAt = 0f
    private var lastFlashAt = 0f
    private var flash = 0f
    private val litKeys = IntArray(6) { -1 }
    private var lastKeyAt = 0f
    private var cursorX = 0f; private var cursorY = 0f; private var cursorTx = 0f; private var cursorTy = 0f; private var nextCursorAt = 0f; private var clickAt = -9f
    private var tapAt = -9f

    /** Screen-space bounds of the character, for tap detection and speech bubbles. */
    val bounds = RectF()
    /** The same bounds on the art grid (1 unit = 1 art pixel) used while drawing. */
    private val artBounds = RectF()

    // ---- true pixel rendering ---------------------------------------------------------------
    // The whole character (props and particles included) is drawn on a small bitmap where one
    // bitmap pixel is one art pixel, then scaled up without filtering. Squash, tilt, bobbing and
    // particles therefore all snap to the pixel grid, like a real sprite.
    /** Sprite pixels per art pixel: 2 keeps half-pixel prop details while staying chunky. */
    private val sub = 2f
    private val artW = 400
    private val artH = 240
    private val artCx = 200f
    private val artGround = 192f
    private val art: android.graphics.Bitmap = android.graphics.Bitmap.createBitmap(artW, artH, android.graphics.Bitmap.Config.ARGB_8888)
    private val artCanvas = Canvas(art)
    private val nearest = Paint().apply { isAntiAlias = false; isFilterBitmap = false; isDither = false }
    private val artDst = RectF()
    private var screenLeft = 0f
    private var screenTop = 0f
    private var screenU = 1f
    private fun sx(x: Float) = screenLeft + x * screenU
    private fun sy(y: Float) = screenTop + y * screenU
    var unit = 6f; private set

    // ---- driving input (set every frame by the renderer) ----
    /** Car speed in km/h; NaN when unknown (phone preview, or the car does not report it). */
    var speedKmh = Float.NaN
    /** Acceleration in m/s²; negative while braking. */
    var accel = 0f
    var driveTier: DriveTier? = null; private set
    private var stillSince = -1f
    private var hasMoved = false
    private var lastBrakeAt = -10f
    private var parkedAt = -100f
    private var nextZAt = 0f

    var mouthLevel = 0f   // 0..1 from text-to-speech
    var micLevel = 0f     // 0..1 while listening
    var detail = ""

    fun setActivity(a: Activity, t: Float) {
        if (a == activity) return
        prevActivity = activity
        activity = a
        activitySince = t
        if (a == Activity.DONE) celebrate(t)
        if (a != Activity.IDLE) event?.let { if (it.kind !in setOf(EventKind.SANTA_HAT, EventKind.CLOUD_BOUNCE)) event = null }
    }

    fun onTap(t: Float) { tapAt = t }

    private fun celebrate(t: Float) {
        repeat(46) { spawnConfetti() }
    }

    // ---- frame ------------------------------------------------------------------------------

    fun draw(c: Canvas, t: Float, dt: Float, cx: Float, groundY: Float, u: Float, s: AppSettings, calm: Boolean) {
        // size of one sprite pixel on screen (whole pixels only, so every sprite pixel is equal)
        screenU = kotlin.math.max(1f, kotlin.math.floor(u / sub))
        screenLeft = kotlin.math.round(cx - artCx * screenU)
        screenTop = kotlin.math.round(groundY - artGround * screenU)
        art.eraseColor(0)
        drawArt(artCanvas, t, dt, artCx, artGround, sub, s, calm)
        artDst.set(screenLeft, screenTop, screenLeft + artW * screenU, screenTop + artH * screenU)
        c.drawBitmap(art, null, artDst, nearest)
        bounds.set(sx(artBounds.left), sy(artBounds.top), sx(artBounds.right), sy(artBounds.bottom))
        if (flash > 0f) {
            glow.shader = null
            glow.color = Pal.alpha(Pal.WHITE, flash * 0.55f)
            c.drawRect(0f, 0f, c.width.toFloat(), c.height.toFloat(), glow)
            flash = (flash - dt * 3.5f).coerceAtLeast(0f)
        }
    }

    private fun drawArt(c: Canvas, t: Float, dt: Float, cx: Float, groundY: Float, u: Float, s: AppSettings, calm: Boolean) {
        unit = u
        pose.reset()
        val since = t - activitySince
        basePose(t, since, calm, s)
        if (s.driveReactions) { updateDrive(t); applyDrive(t, calm) } else driveTier = null
        val ev = event
        if (ev != null) {
            if (ev.done(t)) finishEvent(ev, t) else applyEvent(ev, t)
        } else if (!calm && s.randomEvents && t > nextEventAt && (driveTier ?: DriveTier.PARKED) <= DriveTier.CITY) {
            startRandomEvent(t, s)
        }
        // transition pop
        if (since < 0.35f) {
            val k = sin((since / 0.35f) * PI.toFloat())
            pose.sy *= 1f - 0.12f * k; pose.sx *= 1f + 0.08f * k
        }
        if (t - tapAt < 0.4f) { val k = sin(((t - tapAt) / 0.4f) * PI.toFloat()); pose.sy *= 1f - 0.15f * k; pose.sx *= 1f + 0.1f * k }
        blinkAndLook(t, calm)

        val ox = cx - 8 * u + pose.x * u
        val oy = groundY - 17 * u
        artBounds.set(cx - 10 * u, oy - 6 * u, cx + 10 * u, groundY + u)

        // shadow
        val jumpH = max(0f, -pose.y)
        glow.shader = null
        glow.color = Pal.alpha(0xFF0A1433.toInt(), (0.35f - jumpH * 0.02f).coerceAtLeast(0.1f))
        val shW = (11f - jumpH * 0.4f).coerceAtLeast(5f) * u
        c.drawOval(cx + pose.x * u - shW, groundY - u * 0.8f, cx + pose.x * u + shW, groundY + u * 1.2f, glow)

        drawBackProps(c, t, ox, oy, u)

        c.save()
        // tilt and squash around the feet
        val pivotX = ox + 8 * u; val pivotY = groundY
        c.rotate(pose.tilt, pivotX, pivotY)
        c.translate(0f, (pose.y * u).roundToInt().toFloat())
        drawLegs(c, ox, oy, u)
        c.save()
        c.scale(pose.sx, pose.sy, ox + 8 * u, oy + 12 * u)
        px.at(c, u, ox, oy)
        drawBody()
        drawArms(t)
        drawFace(t)
        drawAccessories(c, t, ox, oy, u, s)
        c.restore()
        c.restore()

        drawFrontProps(c, t, dt, ox, oy, u, groundY, s, calm)
        drawParticles(c, dt, u)
    }

    // ---- base animation per activity --------------------------------------------------------

    private fun basePose(t: Float, since: Float, calm: Boolean, s: AppSettings) {
        val breath = sin(t * 2f * PI.toFloat() / 3.4f)
        pose.y = breath * 0.25f
        pose.sy = 1f + breath * 0.012f
        when (activity) {
            Activity.IDLE -> {
                pose.mouth = Mouth.NONE
            }
            Activity.LISTENING -> {
                pose.eyes = Eyes.WIDE
                pose.armR = Arm.EAR
                pose.tilt = -3f
                pose.y = 0.4f - micLevel * 1.2f + sin(t * 9f) * micLevel * 0.4f
                pose.sy = 1f + micLevel * 0.05f
                pose.mouth = Mouth.O.takeIf { micLevel > 0.55f } ?: Mouth.NONE
            }
            Activity.THINKING -> {
                pose.armR = Arm.CHIN
                pose.ex = 1f; pose.ey = -1f
                val tiltCycle = (t % 5f)
                if (tiltCycle in 3.2f..4.4f) pose.tilt = 5f * sin(((tiltCycle - 3.2f) / 1.2f) * PI.toFloat())
                if (((t / 2.3f).toInt() % 3) == 2) pose.ex = -1f
            }
            Activity.CODING -> {
                pose.armL = Arm.TYPE; pose.armR = Arm.TYPE
                pose.armPhase = if (calm) 0f else (t * 11f)
                pose.eyes = Eyes.FOCUS
                pose.ey = 1f
                pose.y = if (calm) 0f else abs(sin(t * 11f)) * -0.15f
                if (s.sunglassesWhileCoding && !calm && t > nextCodingShadesAt) {
                    codingShadesUntil = t + 7f + rnd.nextFloat() * 5f
                    nextCodingShadesAt = codingShadesUntil + 12f + rnd.nextFloat() * 14f
                }
            }
            Activity.READING -> { pose.armL = Arm.HOLD; pose.armR = Arm.HOLD; pose.ey = 1f; pose.ex = sin(t * 2.4f) * 1.2f }
            Activity.SEARCHING -> { pose.armR = Arm.HOLD; pose.ex = sin(t * 1.6f) * 1.5f; pose.eyes = Eyes.WIDE }
            Activity.TERMINAL -> { pose.armL = Arm.TYPE; pose.armR = Arm.TYPE; pose.armPhase = t * 7f; pose.ex = -1f; pose.ey = -0.5f }
            Activity.BROWSING -> { pose.armR = Arm.UP; pose.ex = 1f; pose.ey = -1f; pose.mouth = Mouth.O.takeIf { (t % 4f) < 0.6f } ?: Mouth.NONE }
            Activity.MCP -> { pose.armR = Arm.POINT; pose.ex = 1f; pose.mouth = Mouth.SMILE }
            Activity.SCREENSHOT -> { pose.armL = Arm.HOLD; pose.armR = Arm.HOLD; pose.eyes = if ((t - lastFlashAt) < 0.25f) Eyes.BLINK else Eyes.NORMAL }
            Activity.RECORDING -> { pose.armL = Arm.HOLD; pose.armR = Arm.HOLD; pose.ex = 0.5f }
            Activity.COMPUTER -> {
                pose.armR = Arm.POINT
                pose.ex = ((cursorX - 8f) / 8f).coerceIn(-1.5f, 1.5f); pose.ey = ((cursorY - 4f) / 8f).coerceIn(-1f, 1f)
            }
            Activity.AGENTS -> {
                val side = ((t / 1.6f).toInt() % 2) == 0
                if (side) pose.armR = Arm.POINT else pose.armL = Arm.POINT
                pose.ex = if (side) 1.5f else -1.5f
                pose.mouth = Mouth.O.takeIf { (t % 1.6f) < 0.3f } ?: Mouth.SMILE
            }
            Activity.PLANNING -> { pose.armL = Arm.HOLD; pose.armR = Arm.HOLD; pose.ey = 1f }
            Activity.MEDIA -> { pose.armL = Arm.UP; pose.armR = Arm.UP; pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE; pose.y = -abs(sin(t * 5f)) * 0.8f }
            Activity.WAITING -> {
                pose.armR = Arm.UP; pose.eyes = Eyes.WIDE
                pose.y = -abs(sin(t * 3f)) * 0.5f
            }
            Activity.SPEAKING -> {
                pose.mouth = Mouth.OPEN; pose.mouthOpen = mouthLevel
                val g = (t * 1.3f).toInt() % 4
                pose.armL = if (g == 1) Arm.UP else Arm.SIDE
                pose.armR = if (g == 3) Arm.UP else Arm.SIDE
                pose.y = -mouthLevel * 0.4f
            }
            Activity.DONE -> {
                pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE; pose.blush = true
                if (since < 2.4f && !calm) {
                    // two happy jumps
                    val ph = (since % 1.2f) / 1.2f
                    val air = if (ph in 0.15f..0.75f) sin(((ph - 0.15f) / 0.6f) * PI.toFloat()) else 0f
                    pose.y = -air * 6f
                    pose.tuck = air
                    pose.armL = Arm.UP; pose.armR = Arm.UP
                    if (ph < 0.15f) { pose.sy = 0.86f; pose.sx = 1.08f }
                    if (ph > 0.75f && ph < 0.85f) { pose.sy = 0.88f; pose.sx = 1.06f }
                } else {
                    pose.armR = if (since < 4.5f) Arm.WAVE else Arm.SIDE
                    pose.armPhase = t * 8f
                }
            }
            Activity.ERROR -> {
                pose.eyes = Eyes.CONFUSED; pose.mouth = Mouth.WAVY
                if (since < 1.4f) pose.x = sin(since * 26f) * 0.8f * (1f - since / 1.4f)
                pose.tilt = 4f * sin(t * 0.9f)
                pose.armR = Arm.CHIN
            }
        }
        if (activity == Activity.SPEAKING || (mouthLevel > 0.05f && activity in setOf(Activity.IDLE, Activity.DONE, Activity.ERROR))) {
            pose.mouth = Mouth.OPEN; pose.mouthOpen = mouthLevel
        }
    }

    private fun blinkAndLook(t: Float, calm: Boolean) {
        if (t > nextBlinkAt) {
            blinkUntil = t + 0.12f
            nextBlinkAt = t + if (rnd.nextFloat() < 0.15f) 0.25f else 2f + rnd.nextFloat() * 4.5f
        }
        if (t < blinkUntil && pose.eyes in setOf(Eyes.NORMAL, Eyes.WIDE, Eyes.FOCUS)) pose.eyes = Eyes.BLINK
        if (activity == Activity.IDLE && event == null) {
            if (t > nextLookAt) {
                val r = rnd.nextFloat()
                lookTx = if (r < 0.4f) 0f else (rnd.nextFloat() * 2f - 1f) * 1.5f
                lookTy = if (rnd.nextFloat() < 0.6f) 0f else (rnd.nextFloat() * 2f - 1f)
                nextLookAt = t + 1.2f + rnd.nextFloat() * 3f
            }
        } else { lookTx = pose.ex; lookTy = pose.ey }
        val k = if (calm) 1f else 0.18f
        lookX += (lookTx - lookX) * k
        lookY += (lookTy - lookY) * k
        if (activity == Activity.IDLE && event == null) { pose.ex = lookX; pose.ey = lookY }
    }

    // ---- driving --------------------------------------------------------------------------------

    private fun startDriveEvent(kind: EventKind, t: Float) {
        event?.let { if (it.kind == EventKind.SANTA_HAT) finishEvent(it, t) }
        particles.removeAll { it.kind in 93..95 }
        event = Event(kind, t)
    }

    /** Works out the driving situation from speed and acceleration and fires brake/park/depart reactions. */
    private fun updateDrive(t: Float) {
        val v = speedKmh
        if (v.isNaN()) { driveTier = null; return }
        val prev = driveTier
        val moving = v > 3f
        if (moving) {
            stillSince = -1f
            if (prev == DriveTier.PARKED && hasMoved && v > 5f) startDriveEvent(EventKind.DEPART, t)
            if (prev == DriveTier.PARKED && !hasMoved) startDriveEvent(EventKind.DEPART, t)
            hasMoved = true
            driveTier = when { v < 40f -> DriveTier.CITY; v < 80f -> DriveTier.ROAD; v < 120f -> DriveTier.HIGHWAY; else -> DriveTier.FAST }
            val cur = event?.kind
            if (accel < -5.5f && cur == EventKind.BRAKE) {
                startDriveEvent(EventKind.HARD_BRAKE, t) // a normal stop that turned into an emergency stop
            } else if (accel < -2.8f && v > 6f && t - lastBrakeAt > 2.5f) {
                lastBrakeAt = t
                startDriveEvent(if (accel < -5.5f) EventKind.HARD_BRAKE else EventKind.BRAKE, t)
            }
        } else {
            if (stillSince < 0f) stillSince = t
            val still = t - stillSince
            val next = if (still > 4f || !hasMoved) DriveTier.PARKED else DriveTier.STOPPED
            if (next == DriveTier.PARKED && prev != DriveTier.PARKED && prev != null && hasMoved) {
                parkedAt = t
                startDriveEvent(EventKind.PARKED, t)
            }
            if (prev == null && next == DriveTier.PARKED) parkedAt = t - 100f
            driveTier = next
        }
    }

    /** Continuous driving poses: running in place faster with speed, leaning into the wind, dozing when parked a while. */
    private fun applyDrive(t: Float, calm: Boolean) {
        val tier = driveTier ?: return
        val runner = activity in setOf(Activity.IDLE, Activity.DONE, Activity.SPEAKING)
        when (tier) {
            DriveTier.PARKED -> {
                // Parked for a while and nothing happening: Claude dozes off (tap wakes him).
                if (runner && activity == Activity.IDLE && t - parkedAt > 90f && t - tapAt > 20f) {
                    pose.eyes = Eyes.SLEEPY; pose.y += 0.4f; pose.sy *= 0.98f
                    if (!calm && t > nextZAt) {
                        nextZAt = t + 2.6f
                        particles += Particle(artBounds.centerX() + 6 * unit, artBounds.top, unit * 1.5f, -unit * 3f, 2.4f, 2.4f, 2, 0xFFB8C6E8.toInt(), "Z")
                    }
                }
            }
            DriveTier.STOPPED -> {
                // Waiting at a light: tapping a foot, glancing around.
                if (runner && !calm) {
                    pose.legLift[3] = max(0f, sin(t * 7f)) * 0.7f
                    pose.ex = if (((t / 1.8f).toInt() % 2) == 0) -1f else 1f
                }
            }
            else -> {
                val (lean, hz, amp) = when (tier) {
                    DriveTier.CITY -> Triple(1.5f, 2.6f, 0.6f)
                    DriveTier.ROAD -> Triple(3f, 4.5f, 1.1f)
                    DriveTier.HIGHWAY -> Triple(4.5f, 6.5f, 1.5f)
                    else -> Triple(6f, 8.5f, 1.9f)
                }
                pose.tilt += lean
                if (accel > 2.2f) { pose.tilt -= 5f; if (runner) pose.eyes = Eyes.WIDE }
                if (runner) {
                    if (!calm) {
                        val w = t * hz * 2f * PI.toFloat()
                        for (i in 0 until 4) pose.legLift[i] = max(0f, sin(w + if (i % 2 == 0) 0f else PI.toFloat())) * amp
                        pose.y -= abs(sin(w)) * 0.35f * amp
                    }
                    when (tier) {
                        DriveTier.CITY -> pose.mouth = Mouth.SMILE
                        DriveTier.ROAD -> { pose.mouth = Mouth.SMILE; pose.eyes = Eyes.HAPPY.takeIf { ((t / 3f).toInt() % 4) == 0 } ?: pose.eyes }
                        DriveTier.HIGHWAY -> { pose.eyes = Eyes.FOCUS; pose.mouth = Mouth.SMILE }
                        else -> { pose.eyes = Eyes.FOCUS; pose.mouth = Mouth.WAVY; shadesUntil = max(shadesUntil, t + 1.5f); pose.sx *= 1.03f; pose.sy *= 0.97f }
                    }
                }
                // Wind streaks rushing past, more and faster with speed.
                if (!calm) {
                    val rate = when (tier) { DriveTier.CITY -> 1.5f; DriveTier.ROAD -> 5f; DriveTier.HIGHWAY -> 10f; else -> 18f }
                    if (rnd.nextFloat() < rate / 60f) {
                        val y = artBounds.top + rnd.nextFloat() * (artBounds.height() + 4 * unit) - 2 * unit
                        particles += Particle(artBounds.right + (6 + rnd.nextFloat() * 14) * unit, y, -unit * (40f + speedKmh * 0.5f), 0f, 0.7f, 0.7f, 5, Pal.WHITE, size = 1f + rnd.nextFloat())
                    }
                }
            }
        }
        backdrop.wind = when (tier) { DriveTier.CITY -> 0.25f; DriveTier.ROAD -> 0.55f; DriveTier.HIGHWAY -> 0.85f; DriveTier.FAST -> 1.2f; else -> 0f }
    }

    // ---- random events ------------------------------------------------------------------------

    private fun startRandomEvent(t: Float, s: AppSettings) {
        val allowed = EventKind.entries.filter { k -> k.weight > 0 &&
            when (activity) {
                Activity.IDLE -> k != EventKind.SANTA_HAT || (s.santaHat && t > hatOnUntil)
                Activity.DONE -> k in setOf(EventKind.WAVE, EventKind.CATCH_FLAKE, EventKind.HOP) && t - activitySince > 3f
                Activity.ERROR, Activity.LISTENING, Activity.WAITING, Activity.SPEAKING -> false
                else -> k == EventKind.CLOUD_BOUNCE || (k == EventKind.SANTA_HAT && s.santaHat && t > hatOnUntil)
            }
        }
        val freq = s.eventFrequency.coerceIn(0.25f, 2f)
        nextEventAt = t + (7f + rnd.nextFloat() * 10f) / freq
        if (allowed.isEmpty()) return
        val total = allowed.sumOf { it.weight }
        var pick = rnd.nextInt(total)
        val kind = allowed.first { pick -= it.weight; pick < 0 }
        event = Event(kind, t)
        when (kind) {
            EventKind.SUNGLASSES -> shadesUntil = t + kind.duration
            else -> Unit
        }
    }

    private fun finishEvent(ev: Event, t: Float) {
        if (ev.kind == EventKind.SANTA_HAT) hatOnUntil = t + 40f + rnd.nextFloat() * 50f
        event = null
    }

    private fun applyEvent(ev: Event, t: Float) {
        val p = ev.p(t)
        when (ev.kind) {
            EventKind.BRAKE, EventKind.HARD_BRAKE -> {
                // Thrown forward by the braking car, then settles back.
                val hard = ev.kind == EventKind.HARD_BRAKE
                val k = if (p < 0.3f) Ease.outCubic(p / 0.3f) else 1f - Ease.inOut((p - 0.3f) / 0.7f)
                pose.tilt = (if (hard) 17f else 9f) * k
                pose.x = (if (hard) 3.5f else 1.8f) * k
                pose.legLift.fill(0f); pose.legLift[2] = 0.8f * k; pose.legLift[3] = 0.8f * k
                pose.eyes = Eyes.WIDE; pose.mouth = Mouth.O
                if (hard) { pose.armL = Arm.FLAIL; pose.armR = Arm.FLAIL } else { pose.armL = Arm.UP; pose.armR = Arm.SIDE }
                if (particles.none { it.kind == 95 }) {
                    particles += Particle(0f, 0f, 0f, 0f, ev.kind.duration, ev.kind.duration, 95, 0)
                    repeat(if (hard) 14 else 6) {
                        particles += Particle(artBounds.centerX() + (rnd.nextFloat() * 10 - 2) * unit, artBounds.bottom - unit, unit * (2 + rnd.nextFloat() * 6), -unit * (1 + rnd.nextFloat() * 3), 0.8f, 0.8f, 4, 0xFFD8E2F2.toInt(), size = 1.2f)
                    }
                    if (hard) {
                        particles += Particle(artBounds.centerX() + 7 * unit, artBounds.top - unit, 0f, -unit * 4, 1.2f, 1.2f, 2, Pal.GOLD, "!")
                        backdrop.burst(sx(artBounds.centerX() + 6 * unit), sy(artBounds.bottom - unit), 12, 0.7f)
                    }
                }
            }
            EventKind.PARKED -> {
                // Arrived: little hop, a "P" sign, a big stretch.
                when {
                    p < 0.3f -> {
                        val a = p / 0.3f
                        pose.y -= sin(a * PI.toFloat()) * 5f; pose.tuck = sin(a * PI.toFloat()) * 0.7f
                        pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE
                        if (particles.none { it.kind == 94 }) {
                            particles += Particle(0f, 0f, 0f, 0f, ev.kind.duration, ev.kind.duration, 94, 0)
                            particles += Particle(artBounds.centerX() - 2 * unit, artBounds.top - 4 * unit, 0f, -unit * 2.5f, 2.2f, 2.2f, 2, Pal.GOLD, "P")
                            spawnSparkle(artBounds.centerX() - 8 * unit, artBounds.top, Pal.GOLD)
                            spawnSparkle(artBounds.centerX() + 9 * unit, artBounds.top + 2 * unit)
                        }
                    }
                    p < 0.8f -> {
                        val a = (p - 0.3f) / 0.5f
                        val st = sin(a * PI.toFloat())
                        pose.armL = Arm.UP; pose.armR = Arm.UP
                        pose.sy *= 1f + 0.08f * st; pose.sx *= 1f - 0.05f * st
                        pose.eyes = Eyes.HAPPY; pose.mouth = if (a in 0.3f..0.7f) Mouth.O else Mouth.SMILE
                    }
                    else -> { pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE; pose.blush = true }
                }
            }
            EventKind.DEPART -> {
                // Pushed back into the seat as the car pulls away, then leans into the drive.
                val back = sin(min(1f, p / 0.45f) * PI.toFloat())
                pose.tilt = if (p < 0.45f) -7f * back else 4f * Ease.outCubic((p - 0.45f) / 0.55f)
                pose.eyes = if (p < 0.45f) Eyes.WIDE else Eyes.FOCUS
                pose.mouth = Mouth.SMILE
                if (particles.none { it.kind == 93 }) {
                    particles += Particle(0f, 0f, 0f, 0f, ev.kind.duration, ev.kind.duration, 93, 0)
                    repeat(5) { particles += Particle(artBounds.left + unit, artBounds.bottom - unit, -unit * (2 + rnd.nextFloat() * 4), -unit * rnd.nextFloat() * 2, 0.7f, 0.7f, 4, 0xFFD8E2F2.toInt(), size = 1f) }
                }
            }
            EventKind.HOP -> {
                val air = sin(p * PI.toFloat())
                pose.y -= air * 2.5f; pose.tuck = air * 0.6f
                if (p < 0.12f) pose.sy *= 0.92f
            }
            EventKind.JUMP_SNOW -> {
                when {
                    p < 0.15f -> { pose.sy *= 0.82f; pose.sx *= 1.1f; pose.eyes = Eyes.FOCUS }
                    p < 0.72f -> {
                        val a = (p - 0.15f) / 0.57f
                        pose.y -= sin(a * PI.toFloat()) * 11f
                        pose.sy *= 1.08f; pose.sx *= 0.94f
                        pose.tuck = sin(a * PI.toFloat())
                        pose.armL = Arm.UP; pose.armR = Arm.UP
                        pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE
                    }
                    else -> {
                        val a = (p - 0.72f) / 0.28f
                        if (a < 0.08f && particles.none { it.kind == 99 }) {
                            backdrop.burst(sx(artBounds.centerX()), sy(artBounds.bottom - unit), 26, 1.2f)
                            backdrop.snowShower(50)
                            particles += Particle(0f, 0f, 0f, 0f, 0.5f, 0.5f, 99, 0) // landing marker
                        }
                        pose.sy *= 1f - 0.18f * sin(a * PI.toFloat()); pose.sx *= 1f + 0.1f * sin(a * PI.toFloat())
                        pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE
                    }
                }
            }
            EventKind.CLOUD_BOUNCE -> {
                // the cloud itself is drawn in drawFrontProps; Claude follows it with his eyes
                val cloudX = -26f + p * 52f
                pose.ex = (cloudX / 10f).coerceIn(-1.6f, 1.6f); pose.ey = -1f
                if (abs(cloudX) < 2.5f) { val k = 1f - abs(cloudX) / 2.5f; pose.sy *= 1f - 0.12f * k; pose.sx *= 1f + 0.07f * k; pose.eyes = Eyes.BLINK }
                if (abs(cloudX) < 6f) pose.mouth = Mouth.O
            }
            EventKind.CATCH_FLAKE -> {
                pose.ey = -1f; pose.ex = 1f
                if (p > 0.35f) pose.armR = Arm.UP
                if (p > 0.7f) {
                    pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE; pose.blush = true
                    if (particles.none { it.kind == 98 }) {
                        repeat(12) { spawnSparkle(artBounds.centerX() + 9 * unit, artBounds.top + 2 * unit) }
                        particles += Particle(0f, 0f, 0f, 0f, ev.kind.duration, ev.kind.duration, 98, 0)
                    }
                    pose.y -= abs(sin((p - 0.7f) * 20f)) * 0.8f
                }
            }
            EventKind.SUNGLASSES -> {
                pose.y += sin(t * 6f) * 0.3f
                pose.mouth = Mouth.SMILE
            }
            EventKind.DANCE -> {
                val beat = t * PI.toFloat() * 2.5f
                pose.x = sin(beat / 2f) * 1.5f
                pose.tilt = sin(beat / 2f) * 7f
                pose.y -= abs(sin(beat)) * 1.2f
                val alt = sin(beat / 2f) > 0
                pose.armL = if (alt) Arm.UP else Arm.SIDE
                pose.armR = if (alt) Arm.SIDE else Arm.UP
                pose.legLift[0] = if (alt) 1f else 0f; pose.legLift[2] = if (alt) 1f else 0f
                pose.legLift[1] = if (alt) 0f else 1f; pose.legLift[3] = if (alt) 0f else 1f
                pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE
                if (t - lastGlyphAt > 0.55f) {
                    lastGlyphAt = t
                    particles += Particle(artBounds.centerX() + (rnd.nextFloat() - 0.5f) * 20 * unit, artBounds.top + 4 * unit, (rnd.nextFloat() - 0.5f) * unit * 6, -unit * 9, 1.6f, 1.6f, 2, listOf(Pal.GOLD, Pal.WHITE, Pal.CLAUDE_LIGHT).random(rnd), "♪")
                }
            }
            EventKind.WAVE -> {
                pose.armR = Arm.WAVE; pose.armPhase = t * 9f
                pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE; pose.blush = true
                pose.y -= abs(sin(t * 4.5f)) * 0.4f
            }
            EventKind.SLIP -> {
                when {
                    p < 0.22f -> {
                        val a = p / 0.22f
                        pose.x = Ease.outCubic(a) * 5f
                        pose.tilt = -26f * Ease.outCubic(a)
                        pose.legLift[2] = 1.5f * a; pose.legLift[3] = 1.5f * a
                        pose.eyes = Eyes.WIDE; pose.mouth = Mouth.O
                        if (a > 0.5f && particles.none { it.kind == 97 }) {
                            particles += Particle(artBounds.centerX() + 8 * unit, artBounds.top - unit, 0f, -unit * 4, 1.1f, 1.1f, 2, Pal.GOLD, "!")
                            particles += Particle(0f, 0f, 0f, 0f, 3f, 3f, 97, 0)
                            backdrop.burst(sx(artBounds.centerX() + 6 * unit), sy(artBounds.bottom - unit), 10, 0.6f)
                        }
                    }
                    p < 0.55f -> {
                        val a = (p - 0.22f) / 0.33f
                        pose.x = 5f - a * 1f
                        pose.tilt = -26f + sin(a * 18f) * 6f
                        pose.armL = Arm.FLAIL; pose.armR = Arm.FLAIL; pose.armPhase = t * 16f
                        pose.eyes = Eyes.WIDE; pose.mouth = Mouth.O
                    }
                    p < 0.85f -> {
                        val a = (p - 0.55f) / 0.3f
                        pose.x = 4f * (1f - Ease.outCubic(a))
                        pose.tilt = -26f * (1f - Ease.outBack(a))
                        pose.eyes = Eyes.BLINK.takeIf { a > 0.8f } ?: Eyes.NORMAL
                        if (a > 0.6f && particles.none { it.kind == 96 }) {
                            particles += Particle(artBounds.centerX() + 6 * unit, artBounds.top + unit, unit, unit * 3, 1f, 1f, 3, 0xFF8FD3FF.toInt())
                            particles += Particle(0f, 0f, 0f, 0f, 2f, 2f, 96, 0)
                        }
                    }
                    else -> {
                        val a = (p - 0.85f) / 0.15f
                        pose.x = sin(a * 30f) * 0.4f
                        pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE
                    }
                }
            }
            EventKind.SANTA_HAT -> {
                pose.ey = -1f
                if (p > 0.72f) { val a = (p - 0.72f) / 0.28f; pose.sy *= 1f - 0.14f * sin(a * PI.toFloat()); pose.eyes = Eyes.HAPPY; pose.mouth = Mouth.SMILE }
                if (p > 0.72f && hatLandedAt < ev.start) { hatLandedAt = t; repeat(8) { spawnSparkle(artBounds.centerX(), artBounds.top + 3 * unit) } }
            }
        }
    }

    // ---- character parts ----------------------------------------------------------------------

    private fun drawLegs(c: Canvas, ox: Float, oy: Float, u: Float) {
        px.at(c, u, ox, oy)
        val xs = intArrayOf(0, 4, 10, 14)
        for (i in 0..3) {
            val lift = pose.legLift[i] + pose.tuck * 2f
            val h = (5f - lift).coerceAtLeast(2f)
            px.rect(xs[i].toFloat(), 12f, 2f, h, Pal.CLAUDE)
            px.rect(xs[i] + 1f, 12f, 1f, h, Pal.CLAUDE_DARK, 0.55f)
        }
    }

    private fun drawBody() {
        px.rect(0, 0, 16, 12, Pal.CLAUDE)
        px.rect(0, 0, 16, 1, Pal.CLAUDE_LIGHT)
        px.rect(0, 0, 1, 11, Pal.CLAUDE_LIGHT, 0.5f)
        px.rect(15, 1, 1, 11, Pal.CLAUDE_DARK, 0.7f)
        px.rect(0, 11, 16, 1, Pal.CLAUDE_DARK)
        // pixel-art shading: a highlight cluster top-left, dithered shade on the right and bottom
        px.rect(1, 1, 2, 1, Pal.WHITE, 0.35f); px.rect(1, 2, 1, 1, Pal.WHITE, 0.25f)
        for (y in 2 until 11) if (y % 2 == 0) px.rect(14, y, 1, 1, Pal.CLAUDE_DARK, 0.45f)
        for (x in 1 until 15) if (x % 2 == 1) px.rect(x, 10, 1, 1, Pal.CLAUDE_DARK, 0.4f)
    }

    private fun armRect(side: Int, x: Float, y: Float, w: Float, h: Float, color: Int = Pal.CLAUDE) {
        // side 0 = left (x as given), 1 = right (mirrored around the body)
        val rx = if (side == 0) x else 16f - x - w
        px.rect(rx, y, w, h, color)
    }

    private fun drawArms(t: Float) {
        drawArm(0, pose.armL, t, pose.armPhase)
        drawArm(1, pose.armR, t, pose.armPhase + PI.toFloat())
    }

    private fun drawArm(side: Int, arm: Arm, t: Float, phase: Float) {
        when (arm) {
            Arm.SIDE -> { armRect(side, -4f, 7f, 4f, 4f); armRect(side, -4f, 10f, 4f, 1f, Pal.CLAUDE_DARK) }
            Arm.UP -> { armRect(side, -3f, 1f, 3f, 7f); armRect(side, -3f, 1f, 3f, 1f, Pal.CLAUDE_LIGHT) }
            Arm.WAVE -> {
                val wob = if (sin(phase) > 0) 1f else 0f
                armRect(side, -3f, 4f, 3f, 4f)
                armRect(side, -4f + wob, 0f, 3f, 4f)
                armRect(side, -4f + wob, 0f, 3f, 1f, Pal.CLAUDE_LIGHT)
            }
            Arm.TYPE -> {
                val down = if (sin(phase) > 0) 1f else 0f
                armRect(side, -2f, 8f, 3f, 3f)
                armRect(side, 1f, 10f + down, 3f, 2f)
                armRect(side, 1f, 11f + down, 3f, 1f, Pal.CLAUDE_DARK)
            }
            Arm.HOLD -> { armRect(side, -2f, 7f, 3f, 3f); armRect(side, 1f, 8f, 3f, 2f) }
            Arm.EAR -> { armRect(side, -3f, 2f, 3f, 6f); armRect(side, -1f, 1f, 2f, 2f) }
            Arm.CHIN -> { armRect(side, -2f, 7f, 3f, 3f); armRect(side, 0f, 6f, 3f, 2f, Pal.CLAUDE_DARK) }
            Arm.POINT -> { armRect(side, -8f, 6f, 8f, 3f); armRect(side, -9f, 6f, 1f, 2f); armRect(side, -8f, 8f, 8f, 1f, Pal.CLAUDE_DARK) }
            Arm.FLAIL -> {
                val up = sin(phase) > 0
                if (up) { armRect(side, -3f, 0f, 3f, 7f) } else { armRect(side, -5f, 5f, 5f, 3f) }
            }
        }
    }

    private fun drawFace(t: Float) {
        val dx = pose.ex.roundToInt().toFloat().coerceIn(-2f, 2f)
        val dy = pose.ey.roundToInt().toFloat().coerceIn(-1f, 1f)
        val lx = 3f + dx; val rx = 11f + dx; val y = 3f + dy
        when (pose.eyes) {
            Eyes.NORMAL -> { px.rect(lx, y, 2f, 2f, Pal.INK); px.rect(rx, y, 2f, 2f, Pal.INK) }
            Eyes.WIDE -> {
                px.rect(lx, y - 1, 2f, 3f, Pal.INK); px.rect(rx, y - 1, 2f, 3f, Pal.INK)
                px.rect(lx, y - 1, 1f, 1f, Pal.WHITE, 0.9f); px.rect(rx, y - 1, 1f, 1f, Pal.WHITE, 0.9f)
            }
            Eyes.BLINK -> { px.rect(lx - 0.5f, y + 1, 3f, 1f, Pal.INK); px.rect(rx - 0.5f, y + 1, 3f, 1f, Pal.INK) }
            Eyes.HAPPY -> {
                for (ex in floatArrayOf(lx - 0.5f, rx - 0.5f)) {
                    px.rect(ex, y + 1, 1f, 1f, Pal.INK); px.rect(ex + 1, y, 1f, 1f, Pal.INK); px.rect(ex + 2, y + 1, 1f, 1f, Pal.INK)
                }
            }
            Eyes.FOCUS -> { px.rect(lx - 0.5f, y + 0.5f, 3f, 1.5f, Pal.INK); px.rect(rx - 0.5f, y + 0.5f, 3f, 1.5f, Pal.INK) }
            Eyes.CONFUSED -> {
                // one × eye, one small dot, a tilted brow
                px.rect(lx - 0.5f, y - 0.5f, 1f, 1f, Pal.INK); px.rect(lx + 1.5f, y - 0.5f, 1f, 1f, Pal.INK)
                px.rect(lx + 0.5f, y + 0.5f, 1f, 1f, Pal.INK)
                px.rect(lx - 0.5f, y + 1.5f, 1f, 1f, Pal.INK); px.rect(lx + 1.5f, y + 1.5f, 1f, 1f, Pal.INK)
                px.rect(rx + 0.5f, y + 0.5f, 1f, 1f, Pal.INK)
                px.rect(rx - 0.5f, y - 2f, 3f, 1f, Pal.CLAUDE_DEEP)
            }
            Eyes.SLEEPY -> { px.rect(lx, y + 1, 2f, 1f, Pal.INK); px.rect(rx, y + 1, 2f, 1f, Pal.INK) }
        }
        if (pose.blush) { px.rect(1f, 6f, 2f, 1f, 0xFFFF9C9C.toInt(), 0.7f); px.rect(13f, 6f, 2f, 1f, 0xFFFF9C9C.toInt(), 0.7f) }
        when (pose.mouth) {
            Mouth.NONE -> Unit
            Mouth.SMILE -> { px.rect(6f, 7f, 1f, 1f, Pal.INK); px.rect(9f, 7f, 1f, 1f, Pal.INK); px.rect(7f, 8f, 2f, 1f, Pal.INK) }
            Mouth.OPEN -> {
                val h = (pose.mouthOpen * 3f).roundToInt().toFloat()
                if (h <= 0.5f) px.rect(7f, 8f, 2f, 1f, Pal.INK)
                else { px.rect(6.5f, 7f, 3f, h + 0.5f, Pal.INK); if (h >= 2f) px.rect(7f, 7f + h - 0.5f, 2f, 1f, 0xFFE0606A.toInt()) }
            }
            Mouth.O -> px.rect(7f, 7f, 2f, 2f, Pal.INK)
            Mouth.WAVY -> { px.rect(5f, 8f, 1f, 1f, Pal.INK); px.rect(6f, 7f, 1f, 1f, Pal.INK); px.rect(7f, 8f, 1f, 1f, Pal.INK); px.rect(8f, 7f, 1f, 1f, Pal.INK); px.rect(9f, 8f, 1f, 1f, Pal.INK); px.rect(10f, 7f, 1f, 1f, Pal.INK) }
            Mouth.FROWN -> { px.rect(7f, 7f, 2f, 1f, Pal.INK); px.rect(6f, 8f, 1f, 1f, Pal.INK); px.rect(9f, 8f, 1f, 1f, Pal.INK) }
        }
    }

    private fun drawAccessories(c: Canvas, t: Float, ox: Float, oy: Float, u: Float, s: AppSettings) {
        // Santa hat: falls during the event, then worn until hatOnUntil.
        val ev = event
        val hatFalling = ev?.kind == EventKind.SANTA_HAT
        if (hatFalling || t < hatOnUntil) {
            var dy = 0f
            if (hatFalling) {
                val p = ev!!.p(t)
                dy = if (p < 0.72f) -40f * (1f - Ease.outBounce(p / 0.72f)) else 0f
            }
            val fadeOut = if (!hatFalling && hatOnUntil - t < 1f) (hatOnUntil - t).coerceIn(0f, 1f) else 1f
            val flop = if (sin(t * 2f) > 0.6f) 1f else 0f
            px.sprite(-1f, -6f + dy, arrayOf(
                "...........ww.....",
                ".........rrrww....",
                ".......rrrrrr.....",
                ".....rrrrrrrrr....",
                "...rrrrrrrrrrrr...",
                "wwwwwwwwwwwwwwwwww",
            ), mapOf('r' to 0xFFD8343A.toInt(), 'w' to Pal.WHITE), fadeOut)
            px.rect(-1f, -1f + dy, 18f, 1f, 0xFFDDE6FF.toInt(), fadeOut)
            if (flop > 0f) px.rect(12f, -6f + dy, 2f, 1f, Pal.WHITE, fadeOut * 0.6f)
        }
        // Sunglasses: event or coding cool-down.
        val shadesOn = t < shadesUntil || (activity == Activity.CODING && t < codingShadesUntil)
        if (shadesOn) {
            val until = if (t < shadesUntil) shadesUntil else codingShadesUntil
            val start = until - (if (t < shadesUntil) EventKind.SUNGLASSES.duration else 7f)
            val inP = ((t - start) / 0.5f).coerceIn(0f, 1f)
            val outP = ((until - t) / 0.4f).coerceIn(0f, 1f)
            val dy = -14f * (1f - Ease.outBounce(inP)) - 10f * (1f - outP)
            // Follow the eyes (they shift when Claude looks down at the keyboard).
            val y = 2f + pose.ey.roundToInt().toFloat().coerceIn(-1f, 1f) + dy
            px.rect(1f, y, 14f, 1f, Pal.INK)
            px.rect(2f, y, 5f, 3f, Pal.INK); px.rect(9f, y, 5f, 3f, Pal.INK)
            px.rect(3f, y + 2, 3f, 1f, Pal.INK); px.rect(10f, y + 2, 3f, 1f, Pal.INK)
            px.rect(3f, y + 0.5f, 1f, 1f, Pal.WHITE, 0.9f); px.rect(10f, y + 0.5f, 1f, 1f, Pal.WHITE, 0.9f)
            px.rect(4f, y + 1.5f, 1f, 0.5f, Pal.WHITE, 0.6f); px.rect(11f, y + 1.5f, 1f, 0.5f, Pal.WHITE, 0.6f)
        }
        // Checkered flag after a finished task.
        if (activity == Activity.DONE && t - activitySince < 12f) {
            val rise = Ease.outBack(((t - activitySince) / 0.5f).coerceIn(0f, 1f))
            val top = -9f * rise
            px.rect(13f, top, 1f, -top + 1f, Pal.INK)
            for (fx in 0 until 6) for (fy in 0 until 4) {
                val wave = (sin(t * 7f + fx * 0.9f) * 0.6f).roundToInt()
                if ((fx + fy) % 2 == 0) px.rect(14f + fx, top + fy + wave, 1f, 1f, Pal.INK) else px.rect(14f + fx, top + fy + wave, 1f, 1f, Pal.WHITE)
            }
        }
    }

    // ---- props --------------------------------------------------------------------------------

    private fun propAlpha(t: Float) = Ease.outCubic(((t - activitySince) / 0.3f).coerceIn(0f, 1f))

    private fun drawBackProps(c: Canvas, t: Float, ox: Float, oy: Float, u: Float) {
        val a = propAlpha(t)
        px.at(c, u, ox, oy, a)
        when (activity) {
            Activity.TERMINAL -> drawTerminal(t, -24f, -8f)
            Activity.RECORDING -> {
                // viewfinder brackets around the character
                val blink = sin(t * 5f) > 0
                for ((bx, by) in listOf(-8f to -8f, 22f to -8f, -8f to 18f, 22f to 18f)) {
                    val sxn = if (bx < 0) 1f else -1f; val syn = if (by < 0) 1f else -1f
                    px.rect(bx, by, 3f * sxn, 1f, Pal.WHITE, 0.8f); px.rect(bx, by, 1f * sxn, 3f * syn, Pal.WHITE, 0.8f)
                }
                if (blink) px.rect(-6f, -6f, 2f, 2f, Pal.RED)
                PixelFont.draw(px, -3f, -6.5f, "REC", Pal.WHITE)
            }
            Activity.AGENTS -> {
                // two mini helpers trotting around Claude
                for (k in 0..1) {
                    val dir = if (k == 0) 1f else -1f
                    val hx = 8f + dir * (14f + sin(t * 1.3f + k * 2f) * 6f)
                    drawMini(c, ox + hx * u, oy + 17 * u, u * 0.45f, t + k)
                }
                px.at(c, u, ox, oy, a)
            }
            else -> Unit
        }
    }

    private fun drawFrontProps(c: Canvas, t: Float, dt: Float, ox: Float, oy: Float, u: Float, groundY: Float, s: AppSettings, calm: Boolean) {
        val a = propAlpha(t)
        val yOff = (pose.y * u).roundToInt().toFloat()
        px.at(c, u, ox, oy + yOff, a)
        when (activity) {
            Activity.CODING -> {
                // glow under the keyboard
                glow.shader = RadialGradient(ox + 8 * u, oy + 13.5f * u, 14 * u, intArrayOf(Pal.alpha(0xFFFFB27A.toInt(), 0.35f * a), 0), null, Shader.TileMode.CLAMP)
                c.drawCircle(ox + 8 * u, oy + 13.5f * u, 14 * u, glow)
                glow.shader = null
                px.at(c, u, ox, oy, a)
                px.rect(-5f, 12f, 26f, 4f, Pal.KEYBOARD)
                px.rect(-5f, 12f, 26f, 1f, 0xFF3A4152.toInt())
                if (!calm && t - lastKeyAt > 0.07f) { lastKeyAt = t; litKeys[rnd.nextInt(litKeys.size)] = rnd.nextInt(36) }
                for (row in 0..2) for (k in 0 until 12) {
                    val idx = row * 12 + k
                    val lit = idx in litKeys
                    val kx = -4f + k * 2f + (if (row == 1) 0.5f else 0f)
                    if (row == 2 && k in 3..8) { if (k == 3) px.rect(2f, 15f, 11f, 0.7f, if (litKeys.any { it in 27..32 }) Pal.GOLD else Pal.KEY); continue }
                    px.rect(kx, 13f + row, 1.4f, 0.7f, if (lit) Pal.GOLD else Pal.KEY)
                }
                if (!calm && t - lastGlyphAt > 0.38f) {
                    lastGlyphAt = t
                    val g = listOf("</>", "{}", "()", "=", ";", "+").random(rnd)
                    particles += Particle(ox + (rnd.nextFloat() * 24 - 4) * u, oy + 11 * u, (rnd.nextFloat() - 0.5f) * u * 4, -u * (8 + rnd.nextFloat() * 6), 1.4f, 1.4f, 2, listOf(Pal.WHITE, Pal.CLAUDE_LIGHT, Pal.SCREEN_GREEN, Pal.GOLD).random(rnd), g)
                }
            }
            Activity.READING -> {
                val flip = ((t % 3f) > 2.6f)
                px.rect(1f, 7f, 14f, 6f, 0xFF7A4B2E.toInt())
                px.rect(2f, 7f, 5.5f, 5f, Pal.WHITE); px.rect(8.5f, 7f, 5.5f, 5f, Pal.WHITE)
                for (l in 0..3) { px.rect(2.5f, 8f + l, 4.5f, 0.5f, 0xFF9AA4BD.toInt()); px.rect(9f, 8f + l, if (l == 3) 2.5f else 4.5f, 0.5f, 0xFF9AA4BD.toInt()) }
                if (flip) px.rect(8f, 6f, 3f, 5f, 0xFFF0F0F0.toInt())
                px.rect(7.5f, 7f, 1f, 6f, 0xFF5A3420.toInt())
            }
            Activity.SEARCHING -> {
                val gx = 8f + sin(t * 1.6f) * 10f
                val gy = 6f + cos(t * 2.1f) * 2f
                px.rect(gx + 3, gy + 4, 1f, 1f, 0xFF6B4B32.toInt()); px.rect(gx + 4, gy + 5, 1f, 1f, 0xFF6B4B32.toInt()); px.rect(gx + 5, gy + 6, 1.5f, 1.5f, 0xFF6B4B32.toInt())
                px.sprite(gx - 1, gy - 1, arrayOf(".###.", "#ooo#", "#ooo#", "#ooo#", ".###."), mapOf('#' to 0xFFB9C2D6.toInt(), 'o' to 0xFF9FD8FF.toInt()), 1f)
                px.rect(gx, gy, 1f, 1f, Pal.WHITE)
            }
            Activity.BROWSING -> {
                val gx = 19f; val gy = -6f
                px.sprite(gx, gy, arrayOf("..###..", ".#####.", "#######", "#######", "#######", ".#####.", "..###.."), mapOf('#' to 0xFF3D7BD9.toInt()))
                val shift = (t * 3f).toInt() % 7
                for ((lx, ly) in listOf(1 to 1, 2 to 1, 1 to 2, 4 to 3, 5 to 3, 4 to 4, 2 to 5)) {
                    val xx = (lx + shift) % 7
                    if ((xx == 0 || xx == 6) && (ly == 1 || ly == 5)) continue
                    px.rect(gx + xx, gy + ly, 1f, 1f, Pal.GREEN)
                }
                px.rect(gx - 1f, gy + 3f, 9f, 0.6f, Pal.GOLD, 0.8f)
            }
            Activity.MCP -> {
                // cable + plug in Claude's hand, with sparks
                for (i in 0..14) px.rect(24f + i * 1f, 8f + sin(i * 0.5f + t * 2f) * 0.6f, 1f, 1f, 0xFF3A3F4F.toInt())
                px.rect(-1f + 26f - 2, 6.5f, 3f, 3f, 0xFF9AA3B8.toInt())
                px.rect(-1f + 26f - 3.5f, 7f, 1.5f, 0.6f, Pal.GOLD); px.rect(-1f + 26f - 3.5f, 8.5f, 1.5f, 0.6f, Pal.GOLD)
                if (!calm && rnd.nextFloat() < 0.25f) spawnSparkle(ox + 21.5f * u, oy + 8 * u + yOff, Pal.GOLD)
            }
            Activity.SCREENSHOT -> {
                px.rect(3f, 6f, 10f, 7f, 0xFF2A2E3A.toInt()); px.rect(5f, 5f, 3f, 1f, 0xFF2A2E3A.toInt())
                px.sprite(5.5f, 7f, arrayOf(".###.", "#ooo#", "#ooo#", ".###."), mapOf('#' to 0xFF6E7891.toInt(), 'o' to 0xFF7FC8FF.toInt()))
                px.rect(11f, 7f, 1f, 1f, Pal.RED)
                if (!calm && t - lastFlashAt > 2.4f) { lastFlashAt = t; flash = 1f; repeat(6) { spawnSparkle(ox + 8 * u, oy + 8 * u) } }
            }
            Activity.RECORDING -> {
                px.rect(2f, 6f, 10f, 6f, 0xFF2A2E3A.toInt())
                px.rect(12f, 7f, 3f, 4f, 0xFF3C4254.toInt())
                px.sprite(3f, 2f, arrayOf(".##..##.", "#oo##oo#", ".##..##."), mapOf('#' to 0xFF3C4254.toInt(), 'o' to 0xFF6E7891.toInt()))
                if (sin(t * 5f) > 0) px.rect(3f, 7f, 1.5f, 1.5f, Pal.RED)
            }
            Activity.COMPUTER -> {
                if (t > nextCursorAt) { cursorTx = -8f + rnd.nextFloat() * 32f; cursorTy = -6f + rnd.nextFloat() * 14f; nextCursorAt = t + 0.9f + rnd.nextFloat() * 0.8f }
                cursorX += (cursorTx - cursorX) * 0.12f; cursorY += (cursorTy - cursorY) * 0.12f
                if (abs(cursorTx - cursorX) < 0.3f && t - clickAt > 1f) { clickAt = t }
                val ca = t - clickAt
                if (ca < 0.5f) {
                    glow.shader = null; glow.style = Paint.Style.STROKE; glow.strokeWidth = u * 0.5f
                    glow.color = Pal.alpha(Pal.WHITE, 1f - ca * 2f)
                    c.drawCircle(ox + cursorX * u, oy + cursorY * u, u * (1 + ca * 8), glow)
                    glow.style = Paint.Style.FILL
                }
                px.at(c, u * 0.8f, ox + cursorX * u, oy + cursorY * u, a)
                px.sprite(0f, 0f, arrayOf("#.......", "##......", "#o#.....", "#oo#....", "#ooo#...", "#oooo#..", "#ooooo#.", "#oo####.", "#o#.....", "##......", "#......."), mapOf('#' to Pal.INK, 'o' to Pal.WHITE))
            }
            Activity.PLANNING -> {
                px.rect(3f, 5f, 10f, 9f, 0xFF8A5A36.toInt()); px.rect(4f, 6f, 8f, 7.5f, Pal.WHITE)
                px.rect(6.5f, 4.5f, 3f, 1.5f, 0xFF9AA3B8.toInt())
                val done = ((t * 1.2f).toInt() % 5)
                for (l in 0..3) {
                    px.rect(7f, 7f + l * 1.6f, 4.5f, 0.6f, 0xFF9AA4BD.toInt())
                    if (l < done) { px.rect(4.6f, 7.2f + l * 1.6f, 0.7f, 0.7f, Pal.GREEN); px.rect(5.3f, 6.6f + l * 1.6f, 0.7f, 0.7f, Pal.GREEN) }
                    else px.rect(4.7f, 6.8f + l * 1.6f, 1.2f, 1.2f, 0xFFCAD2E3.toInt())
                }
            }
            Activity.MEDIA -> {
                px.rect(3f, -9f, 10f, 8f, Pal.GOLD)
                px.rect(4f, -8f, 8f, 6f, 0xFF203A7A.toInt())
                px.rect(4f, -4f, 8f, 2f, Pal.SNOW)
                px.rect(9f, -7f, 2f, 2f, 0xFFFFF4D9.toInt())
                if (!calm && rnd.nextFloat() < 0.15f) spawnSparkle(ox + 8 * u, oy - 5 * u + yOff, Pal.GOLD)
            }
            Activity.THINKING -> {
                val bx = 18f; val by = -9f
                px.sprite(bx - 2f, by + 6f, arrayOf("##"), mapOf('#' to Pal.WHITE), 0.85f)
                px.sprite(bx + 0f, by + 3.5f, arrayOf(".##.", "####", ".##."), mapOf('#' to Pal.WHITE), 0.9f)
                px.sprite(bx + 2f, by - 5f, arrayOf("..######..", ".########.", "##########", "##########", ".########.", "..######.."), mapOf('#' to Pal.WHITE), 0.95f)
                for (d in 0..2) {
                    val bob = if (calm) 0f else (sin(t * 6f - d * 0.9f).coerceAtLeast(0f))
                    px.rect(bx + 4f + d * 2.2f, by - 2.5f - bob, 1.4f, 1.4f, 0xFF4A5576.toInt())
                }
            }
            Activity.WAITING -> {
                val pulse = 1f + (if (calm) 0f else sin(t * 4f) * 0.12f)
                px.at(c, u * pulse, ox + 6 * u, oy - 10 * u + yOff, a)
                px.sprite(0f, 0f, arrayOf(".######.", "##....##", "......##", "....###.", "...##...", "........", "...##...", "...##..."), mapOf('#' to Pal.GOLD))
            }
            Activity.ERROR -> {
                val k = (t * 2f) % 1f
                px.at(c, u, ox, oy + yOff, a)
                PixelFont.draw(px, 14f, -6f - k * 3f, "?", Pal.GOLD, 1f - k, 1.3f)
                PixelFont.draw(px, -2f, -4f - ((k + 0.5f) % 1f) * 3f, "?", Pal.WHITE, 1f - (k + 0.5f) % 1f)
                if (!calm && rnd.nextFloat() < 0.08f) particles += Particle(ox + (6 + rnd.nextFloat() * 4) * u, oy - u, (rnd.nextFloat() - 0.5f) * u * 2, -u * 4, 1.2f, 1.2f, 4, 0xFFB0B8CC.toInt(), size = 2f)
            }
            Activity.LISTENING -> {
                // sound arcs into Claude's ear
                for (k in 0..2) {
                    val ph = ((t * 1.6f + k / 3f) % 1f)
                    val r = 2f + ph * 5f
                    val aa = (1f - ph) * (0.3f + micLevel)
                    px.rect(-8f - r, 2f - r * 0.4f, 1f, r * 0.8f + 1f, Pal.WHITE, aa.coerceAtMost(1f))
                }
            }
            else -> Unit
        }

        // Event props in front of the scene
        val ev = event
        if (ev?.kind == EventKind.CLOUD_BOUNCE) {
            val p = ev.p(t)
            val cxArt = -26f + p * 52f
            val hop = abs(sin(p * PI.toFloat() * 5f))
            val cyArt = -7f - hop * 7f
            backdrop.drawCloud(c, ox + (cxArt + 2f) * u, oy + cyArt * u, 0.42f / screenU, 1, 0.95f, 0xFFE9EEFF.toInt())
        }
        if (ev?.kind == EventKind.CATCH_FLAKE) {
            val p = ev.p(t)
            if (p < 0.75f) {
                val fx = 19f + sin(p * 9f) * 2f * (1f - p)
                val fy = -30f + p / 0.72f * 29f
                px.at(c, u, ox, oy + yOff, 1f)
                px.sprite(fx - 2f, fy - 2f, arrayOf("#.#.#", ".###.", "##o##", ".###.", "#.#.#"), mapOf('#' to Pal.WHITE, 'o' to 0xFFBFE6FF.toInt()))
            }
        }
    }

    private fun drawTerminal(t: Float, x: Float, y: Float) {
        px.rect(x, y, 18f, 12f, 0xFF3A3F4F.toInt())
        px.rect(x, y, 18f, 2f, 0xFF525A70.toInt())
        px.rect(x + 1, y + 0.5f, 1f, 1f, Pal.RED); px.rect(x + 2.5f, y + 0.5f, 1f, 1f, Pal.GOLD); px.rect(x + 4f, y + 0.5f, 1f, 1f, Pal.GREEN)
        px.rect(x + 0.5f, y + 2f, 17f, 9.5f, 0xFF0B0F16.toInt())
        val lines = ((t * 2.5f).toInt() % 9)
        for (l in 0 until min(lines, 4)) {
            val w = 3f + ((l * 7 + (t * 2.5f).toInt() / 9 * 3) % 10)
            px.rect(x + 1.5f, y + 3f + l * 2f, 1f, 1f, Pal.SCREEN_GREEN)
            px.rect(x + 3f, y + 3f + l * 2f, w.coerceAtMost(13f), 1f, Pal.alpha(Pal.SCREEN_GREEN, 0.7f))
        }
        if (sin(t * 8f) > 0) px.rect(x + 1.5f + (lines % 4) * 0f, y + 3f + min(lines, 4) * 2f, 1f, 1f, Pal.WHITE)
    }

    private fun drawMini(c: Canvas, footX: Float, footY: Float, u: Float, t: Float) {
        val hop = abs(sin(t * 8f)) * 1.5f
        val p2 = Pixels().at(c, u, footX - 8 * u, footY - 17 * u - hop * u)
        p2.rect(0, 0, 16, 12, Pal.CLAUDE)
        p2.rect(0, 11, 16, 1, Pal.CLAUDE_DARK)
        p2.rect(-3, 7, 3, 3, Pal.CLAUDE); p2.rect(16, 7, 3, 3, Pal.CLAUDE)
        val step = if (sin(t * 16f) > 0) 1 else 0
        for ((i, lx) in intArrayOf(0, 4, 10, 14).withIndex()) p2.rect(lx, 12, 2, 5 - (if (i % 2 == step) 1 else 0), Pal.CLAUDE)
        p2.rect(3, 3, 2, 2, Pal.INK); p2.rect(11, 3, 2, 2, Pal.INK)
    }

    // ---- particles ----------------------------------------------------------------------------

    private fun spawnSparkle(x: Float, y: Float, color: Int = Pal.WHITE) {
        val a = rnd.nextFloat() * 6.28f
        val sp = unit * (4 + rnd.nextFloat() * 10)
        particles += Particle(x, y, cos(a) * sp, sin(a) * sp, 0.7f, 0.7f, 1, color)
    }

    private fun spawnConfetti() {
        val colors = intArrayOf(Pal.RED, Pal.GOLD, Pal.GREEN, Pal.BLUE, Pal.PURPLE, Pal.WHITE, Pal.CLAUDE_LIGHT)
        val x = artBounds.centerX().takeIf { it > 0 } ?: artCx
        val y = artBounds.top.takeIf { it > 0 } ?: (artGround - 14f)
        val a = (-PI / 2 + (rnd.nextFloat() - 0.5f) * 2.2f).toFloat()
        val sp = unit * (18 + rnd.nextFloat() * 22)
        particles += Particle(x, y, cos(a) * sp, sin(a) * sp, 2.2f, 2.2f, 0, colors[rnd.nextInt(colors.size)], gravity = unit * 30, size = 0.7f + rnd.nextFloat() * 0.6f)
    }

    private fun drawParticles(c: Canvas, dt: Float, u: Float) {
        val it = particles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.life -= dt
            if (p.life <= 0f) { it.remove(); continue }
            if (p.kind >= 90) continue
            p.vy += p.gravity * dt
            if (p.kind == 0) p.vx *= (1f - dt * 1.2f)
            p.x += p.vx * dt; p.y += p.vy * dt
            val a = (p.life / p.maxLife).coerceIn(0f, 1f)
            when (p.kind) {
                0 -> { // confetti
                    glow.shader = null
                    glow.color = Pal.alpha(p.color, min(1f, a * 2f))
                    val w = u * p.size * (0.6f + 0.4f * abs(sin(p.life * 9f)))
                    c.drawRect(p.x, p.y, p.x + w, p.y + u * p.size, glow)
                }
                1 -> { glow.shader = null; glow.color = Pal.alpha(p.color, a); c.drawRect(p.x, p.y, p.x + u * 0.8f, p.y + u * 0.8f, glow) }
                2 -> { px.at(c, kotlin.math.max(1f, u * 0.7f), p.x, p.y, a); PixelFont.draw(px, 0f, 0f, p.glyph, p.color) }
                3 -> { px.at(c, u, p.x, p.y, a); px.sprite(0f, 0f, arrayOf(".#.", "###", "###", ".#."), mapOf('#' to p.color)) }
                4 -> { glow.shader = null; glow.color = Pal.alpha(p.color, a * 0.6f); c.drawCircle(p.x, p.y, u * p.size * (1.5f - a * 0.5f), glow) }
                5 -> { glow.shader = null; glow.color = Pal.alpha(p.color, min(1f, a * 1.5f) * 0.7f); c.drawRect(p.x, p.y, p.x + u * p.size * 4f, p.y + u * 0.5f, glow) } // wind streak
            }
        }
    }
}
