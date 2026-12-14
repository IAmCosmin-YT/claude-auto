package com.claudeauto.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.claudeauto.graph
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Remote control of the Windows desktop (phone only; the server refuses rc_* from the car).
 * Screen frames are JPEGs pushed over a dedicated authenticated socket; input is sent as
 * normalized coordinates and Windows virtual-key codes.
 */
class RemoteSession(private val context: Context) {
    var view: DesktopView? = null
    var onState: (String) -> Unit = {}
    /** Name of an administrator app Windows is blocking our input to ("" when none). */
    var onBlocked: (String) -> Unit = {}
    var onNotice: (String) -> Unit = {}
    private var ws: WebSocket? = null
    private val decoding = AtomicBoolean(false)
    private val decoder = Executors.newSingleThreadExecutor()
    @Volatile var quality = Quality.MEDIUM

    enum class Quality(val label: String, val fps: Int, val width: Int, val q: Int) {
        LOW("Data saver", 8, 960, 11), MEDIUM("Balanced", 12, 1280, 7), HIGH("Sharp", 20, 1600, 4)
    }

    fun start() {
        stop()
        onState("Connecting…")
        ws = context.graph.connection.openPhoneSocket(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                sendStart(webSocket)
                onState("")
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (o.optString("type")) {
                    "rc_error" -> onState(o.optString("message"))
                    "rc_blocked" -> onBlocked(o.optString("app"))
                    "rc_notice" -> onNotice(o.optString("message"))
                    "rc_screen" -> o.optJSONObject("screen")?.let { s -> onState(""); view?.post { view?.screenInfo = "${s.optInt("w")}×${s.optInt("h")}" } }
                }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!decoding.compareAndSet(false, true)) return // drop frames while one is decoding
                val data = bytes.toByteArray()
                decoder.execute {
                    try {
                        BitmapFactory.decodeByteArray(data, 0, data.size)?.let { bmp -> view?.post { view?.setFrame(bmp) } }
                    } finally { decoding.set(false) }
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { onState("Disconnected: ${t.message ?: "network error"}") }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { onState("Closed") }
        })
        if (ws == null) onState("Not paired")
    }

    private fun sendStart(w: WebSocket) {
        val q = quality
        w.send(JSONObject().put("type", "rc_start").put("fps", q.fps).put("width", q.width).put("quality", q.q).toString())
    }

    fun changeQuality(q: Quality) { quality = q; ws?.let { sendStart(it) } }

    fun input(o: JSONObject) { ws?.send(o.put("type", "rc_input").toString()) }
    fun move(x: Float, y: Float) = input(JSONObject().put("op", "move").put("x", x.toDouble()).put("y", y.toDouble()))
    fun click(x: Float, y: Float, button: String = "left", count: Int = 1) = input(JSONObject().put("op", "click").put("button", button).put("count", count).put("x", x.toDouble()).put("y", y.toDouble()))
    fun button(down: Boolean, x: Float, y: Float, button: String = "left") = input(JSONObject().put("op", if (down) "down" else "up").put("button", button).put("x", x.toDouble()).put("y", y.toDouble()))
    /** Relative mouse movement, for games (camera/aim). */
    fun rel(dx: Int, dy: Int) = input(JSONObject().put("op", "rel").put("dx", dx).put("dy", dy))
    /** Click wherever the cursor already is (game mode). */
    fun clickHere(button: String = "left") = input(JSONObject().put("op", "click").put("button", button).put("count", 1))
    fun key(vk: Int, down: Boolean) = input(JSONObject().put("op", "key").put("vk", vk).put("down", down))
    fun wheel(dy: Int, dx: Int = 0) = input(JSONObject().put("op", "wheel").put("dy", dy).put("dx", dx))
    fun tap(vk: Int, vararg mods: Int) = input(JSONObject().put("op", "tap").put("vk", vk).put("mods", JSONArray(mods.toList())))
    fun text(t: String) = input(JSONObject().put("op", "text").put("text", t))

    fun stop() {
        ws?.let { it.send(JSONObject().put("type", "rc_stop").toString()); it.close(1000, "bye") }
        ws = null
    }

    fun release() { stop(); decoder.shutdown() }
}

/** Draws the desktop and turns touches into mouse input (touchpad or direct-touch mode). */
@SuppressLint("ViewConstructor")
class DesktopView(context: Context, private val session: RemoteSession) : View(context) {
    var touchpad = true
    /** Game mode: drags send relative mouse movement and taps click in place (cursor stays where the game puts it). */
    var game = false
    private var relAccX = 0f
    private var relAccY = 0f
    var dragLock = false
        set(v) { field = v; session.button(v, cx, cy) }
    var screenInfo = ""
    private var frame: Bitmap? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD97757.toInt(); style = Paint.Style.STROKE; strokeWidth = 4f }
    private val dst = RectF()
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    /** Cursor position in normalized desktop coordinates (touchpad mode). */
    private var cx = 0.5f
    private var cy = 0.5f

    fun setFrame(b: Bitmap) { frame?.takeIf { it != b }?.recycle(); frame = b; invalidate() }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF000814.toInt())
        val b = frame ?: return
        val s = minOf(width / b.width.toFloat(), height / b.height.toFloat()) * zoom
        val w = b.width * s; val h = b.height * s
        dst.set((width - w) / 2 + panX, (height - h) / 2 + panY, 0f, 0f); dst.right = dst.left + w; dst.bottom = dst.top + h
        canvas.drawBitmap(b, null, dst, paint)
        if (touchpad && !game) canvas.drawCircle(dst.left + cx * w, dst.top + cy * h, 14f, cursorPaint)
    }

    private fun norm(x: Float, y: Float): Pair<Float, Float>? {
        if (dst.width() <= 0) return null
        return ((x - dst.left) / dst.width()).coerceIn(0f, 1f) to ((y - dst.top) / dst.height()).coerceIn(0f, 1f)
    }

    private var twoFinger = false
    private var lastMidY = 0f
    private var lastMidX = 0f

    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (touchpad) return false
            zoom = (zoom * d.scaleFactor).coerceIn(1f, 5f)
            if (zoom == 1f) { panX = 0f; panY = 0f }
            invalidate(); return true
        }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (game) { session.clickHere(); return true }
            if (touchpad) session.click(cx, cy) else norm(e.x, e.y)?.let { (x, y) -> session.click(x, y) }
            return true
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (game) { session.clickHere(); return true }
            if (touchpad) session.click(cx, cy, count = 2) else norm(e.x, e.y)?.let { (x, y) -> session.click(x, y, count = 2) }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            if (game) { session.clickHere("right"); return }
            if (touchpad) session.click(cx, cy, "right") else norm(e.x, e.y)?.let { (x, y) -> session.click(x, y, "right") }
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (twoFinger) return true
            if (game) {
                // Phone pixels → mouse counts; accumulate fractions so slow drags still turn the camera.
                relAccX -= dx * 1.8f; relAccY -= dy * 1.8f
                val ix = relAccX.toInt(); val iy = relAccY.toInt()
                if (ix != 0 || iy != 0) { session.rel(ix, iy); relAccX -= ix; relAccY -= iy }
                return true
            }
            if (touchpad) {
                val sens = 1.6f / maxOf(1f, dst.width())
                cx = (cx - dx * sens).coerceIn(0f, 1f); cy = (cy - dy * sens * dst.width() / maxOf(1f, dst.height())).coerceIn(0f, 1f)
                session.move(cx, cy); invalidate()
            } else if (zoom > 1f) {
                panX -= dx; panY -= dy; invalidate()
            } else norm(e2.x, e2.y)?.let { (x, y) -> session.move(x, y) }
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) { twoFinger = true; lastMidY = (e.getY(0) + e.getY(1)) / 2; lastMidX = (e.getX(0) + e.getX(1)) / 2 }
            MotionEvent.ACTION_MOVE -> if (twoFinger && e.pointerCount >= 2 && touchpad) {
                val my = (e.getY(0) + e.getY(1)) / 2; val mx = (e.getX(0) + e.getX(1)) / 2
                val dy = ((my - lastMidY) * 4).toInt(); val dx = ((mx - lastMidX) * 4).toInt()
                if (kotlin.math.abs(dy) >= 30 || kotlin.math.abs(dx) >= 30) { session.wheel(dy, -dx); lastMidY = my; lastMidX = mx }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> twoFinger = false
        }
        if (!twoFinger) gestures.onTouchEvent(e)
        return true
    }
}

private object VK {
    const val BACK = 0x08; const val TAB = 0x09; const val ENTER = 0x0D; const val SHIFT = 0x10; const val CTRL = 0x11; const val ALT = 0x12
    const val ESC = 0x1B; const val LEFT = 0x25; const val UP = 0x26; const val RIGHT = 0x27; const val DOWN = 0x28; const val DEL = 0x2E
    const val WIN = 0x5B; const val F5 = 0x74; const val SPACE = 0x20
    fun letter(c: Char) = c.uppercaseChar().code
}

/** A key that stays pressed while the finger is down (game controls). */
@Composable
private fun HoldKey(label: String, vk: Int, session: RemoteSession, modifier: Modifier = Modifier) {
    var pressed by remember { mutableStateOf(false) }
    Box(
        modifier
            .size(52.dp)
            .background(if (pressed) C.Claude.copy(alpha = 0.85f) else Color(0x99101A3A), RoundedCornerShape(12.dp))
            .border(1.dp, C.Snow.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
            .pointerInput(vk) {
                detectTapGestures(onPress = {
                    pressed = true; session.key(vk, true)
                    try { tryAwaitRelease() } finally { session.key(vk, false); pressed = false }
                })
            },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = C.Snow, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun OverlayButton(label: String, active: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier
            .background(if (active) C.Claude.copy(alpha = 0.9f) else Color(0xB3101A3A), RoundedCornerShape(50))
            .border(1.dp, C.Snow.copy(alpha = 0.2f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(label, color = C.Snow, fontSize = 13.sp, fontWeight = FontWeight.Medium) }
}

private fun keyList(session: RemoteSession): List<Pair<String, () -> Unit>> = listOf(
    "Esc" to { session.tap(VK.ESC) }, "Tab" to { session.tap(VK.TAB) }, "Enter" to { session.tap(VK.ENTER) },
    "⌫" to { session.tap(VK.BACK) }, "Del" to { session.tap(VK.DEL) }, "Space" to { session.tap(VK.SPACE) },
    "←" to { session.tap(VK.LEFT) }, "↑" to { session.tap(VK.UP) }, "↓" to { session.tap(VK.DOWN) }, "→" to { session.tap(VK.RIGHT) },
    "Win" to { session.tap(VK.WIN) }, "Alt+Tab" to { session.tap(VK.TAB, VK.ALT) }, "Alt+Enter" to { session.tap(VK.ENTER, VK.ALT) },
    "F5" to { session.tap(VK.F5) }, "F11" to { session.tap(0x7A) },
    "Ctrl+C" to { session.tap(VK.letter('c'), VK.CTRL) }, "Ctrl+V" to { session.tap(VK.letter('v'), VK.CTRL) },
    "Ctrl+Z" to { session.tap(VK.letter('z'), VK.CTRL) }, "Ctrl+S" to { session.tap(VK.letter('s'), VK.CTRL) },
    "Ctrl+A" to { session.tap(VK.letter('a'), VK.CTRL) }, "Win+D" to { session.tap(VK.letter('d'), VK.WIN) },
    "Ctrl+Shift+Esc" to { session.tap(VK.ESC, VK.CTRL, VK.SHIFT) },
    "Scroll ↑" to { session.wheel(240) }, "Scroll ↓" to { session.wheel(-240) },
)

@Composable
fun RemoteDesktopScreen() {
    val context = LocalContext.current
    val act = context as? android.app.Activity
    val session = remember { RemoteSession(context) }
    var state by remember { mutableStateOf("Connecting…") }
    var touchpad by remember { mutableStateOf(true) }
    var game by remember { mutableStateOf(false) }
    var hold by remember { mutableStateOf(false) }
    var quality by remember { mutableStateOf(RemoteSession.Quality.MEDIUM) }
    var typed by remember { mutableStateOf("") }
    var blocked by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var panel by remember { mutableStateOf(false) }
    val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var locked by remember { mutableStateOf(act?.requestedOrientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) }

    DisposableEffect(Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        session.onState = { s -> main.post { state = s } }
        session.onBlocked = { a -> main.post { blocked = a } }
        session.onNotice = { n -> main.post { notice = n } }
        session.start()
        onDispose {
            session.release()
            act?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    // Landscape = immersive: the PC screen gets the whole display, system bars swipe in on demand.
    DisposableEffect(landscape) {
        val win = act?.window
        val ctl = win?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        if (landscape) {
            ctl?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctl?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else ctl?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        onDispose { ctl?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars()) }
    }
    LaunchedEffect(notice) { if (notice.isNotEmpty()) { kotlinx.coroutines.delay(6000); notice = "" } }

    val toggleLock = {
        locked = !locked
        act?.requestedOrientation = if (locked) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }

    @Composable
    fun ModeChips() {
        FilterChip(touchpad && !game, { touchpad = true; game = false }, { Text("Touchpad") })
        FilterChip(!touchpad && !game, { touchpad = false; game = false }, { Text("Direct") })
        FilterChip(game, { game = !game; if (game) touchpad = true }, { Text("Game") })
        FilterChip(hold, { hold = !hold; session.view?.dragLock = hold }, { Text(if (hold) "Release" else "Hold click") })
        RemoteSession.Quality.entries.forEach { q -> FilterChip(quality == q, { quality = q; session.changeQuality(q) }, { Text(q.label) }) }
    }

    @Composable
    fun KeyRow() {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            keyList(session).forEach { (label, a) ->
                AssistChip(onClick = a, label = { Text(label) }, colors = AssistChipDefaults.assistChipColors(containerColor = C.CardHi, labelColor = C.Snow))
            }
        }
    }

    @Composable
    fun TypeRow() {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(typed, { typed = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Type on the PC…") })
            Button(onClick = { if (typed.isNotEmpty()) { session.text(typed); typed = "" } }, modifier = Modifier.padding(start = 8.dp)) { Text("Send") }
        }
    }

    @Composable
    fun Desktop(modifier: Modifier) {
        Box(modifier) {
            AndroidView(
                factory = { DesktopView(it, session).also { v -> session.view = v } },
                update = { it.touchpad = touchpad; it.game = game; it.invalidate() },
                modifier = Modifier.fillMaxSize(),
            )
            if (state.isNotEmpty()) {
                Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(state, color = C.Snow, fontSize = 15.sp)
                    Button(onClick = { session.start() }, modifier = Modifier.padding(top = 10.dp)) { Text("Retry") }
                }
            }
            val banner = when {
                blocked.isNotEmpty() -> "$blocked runs as administrator, so Windows blocks remote input to it. Start Claude Auto as administrator to control it."
                else -> notice
            }
            if (banner.isNotEmpty()) {
                Text(
                    banner, color = C.Snow, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp, start = 60.dp, end = 60.dp)
                        .background(Color(0xE6B3261E), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
    }

    if (landscape) {
        Box(Modifier.fillMaxSize().background(Color(0xFF000814))) {
            Desktop(Modifier.fillMaxSize())
            // Floating controls on the right edge; they take no space from the PC screen.
            Column(Modifier.align(Alignment.TopEnd).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End) {
                OverlayButton(if (panel) "Close ✕" else "Tools ☰", panel) { panel = !panel }
                OverlayButton("Game 🎮", game) { game = !game; if (game) touchpad = true }
                OverlayButton(if (locked) "Unlock ⟳" else "Lock ⟳", locked) { toggleLock() }
            }
            if (game && !panel) {
                // Hold-down movement keys for games (W A S D on the left, actions on the right).
                Column(Modifier.align(Alignment.BottomStart).padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    HoldKey("W", 0x57, session)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                        HoldKey("A", 0x41, session); HoldKey("S", 0x53, session); HoldKey("D", 0x44, session)
                    }
                }
                Row(Modifier.align(Alignment.BottomEnd).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HoldKey("Shift", VK.SHIFT, session); HoldKey("E", 0x45, session); HoldKey("Esc", VK.ESC, session); HoldKey("Jump", VK.SPACE, session, Modifier.size(64.dp))
                }
            }
            if (panel) {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().imePadding()
                        .background(Color(0xE6081030), RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)).padding(vertical = 6.dp),
                ) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { ModeChips() }
                    KeyRow()
                    TypeRow()
                }
            }
        }
    } else {
        Column(Modifier.fillMaxSize().imePadding()) {
            Desktop(Modifier.weight(1f).fillMaxWidth())
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(locked, { toggleLock() }, { Text("Landscape") })
                ModeChips()
            }
            KeyRow()
            TypeRow()
            Text(
                when { game -> "Game: drag to turn the camera · tap to click · long-press right-click"; touchpad -> "Drag to move · tap to click · double-tap · long-press right-click · two fingers scroll"; else -> "Tap where you want to click · pinch to zoom · long-press right-click" },
                color = C.Muted, fontSize = 11.sp, modifier = Modifier.padding(start = 12.dp, bottom = 6.dp),
            )
        }
    }
}
