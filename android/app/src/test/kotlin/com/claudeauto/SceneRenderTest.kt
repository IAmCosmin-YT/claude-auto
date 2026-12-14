package com.claudeauto

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import com.claudeauto.core.Activity
import com.claudeauto.core.ChatMessage
import com.claudeauto.core.Role
import com.claudeauto.render.SceneRenderer
import com.claudeauto.render.DrivePreview
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the real car scene (the exact code the head unit runs) into bitmaps for every
 * activity, at a full-screen and a side-panel size, and writes PNGs to build/renders for review.
 * Also checks each frame is not blank and that the mascot actually moves between frames.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ClaudeAutoApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SceneRenderTest {
    private val out = File("build/renders").apply { mkdirs() }

    private fun render(r: SceneRenderer, w: Int, h: Int, visible: Rect, frames: Int, start: Long): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        for (i in 0 until frames) r.draw(c, w, h, visible, start + i * 33L)
        return bmp
    }

    private fun distinctColors(b: Bitmap): Int {
        val set = HashSet<Int>()
        for (y in 0 until b.height step 7) for (x in 0 until b.width step 7) set.add(b.getPixel(x, y))
        return set.size
    }

    private fun diff(a: Bitmap, b: Bitmap): Int {
        var n = 0
        for (y in 0 until a.height step 4) for (x in 0 until a.width step 4) if (a.getPixel(x, y) != b.getPixel(x, y)) n++
        return n
    }

    @Test
    fun rendersEveryActivity() {
        val app = ApplicationProvider.getApplicationContext<ClaudeAutoApp>()
        val g = app.graph
        val sizes = listOf(Triple("wide", 1280, 720), Triple("panel", 800, 480))
        for ((name, w, h) in sizes) {
            for (a in Activity.entries) {
                val r = SceneRenderer(app, g, 1.5f)
                g.chat.setLocalActivity(a, if (a == Activity.CODING) "Editing src/player.js" else "")
                val f1 = render(r, w, h, Rect(0, 0, w, h), 45, 1_000_000L)
                val copy = f1.copy(Bitmap.Config.ARGB_8888, false)
                val f2 = render(r, w, h, Rect(0, 0, w, h), 8, 1_000_000L + 45 * 33L)
                out.resolve("${name}_${a.wire}.png").outputStream().use { f1.compress(Bitmap.CompressFormat.PNG, 100, it) }
                assertTrue("$a frame is blank", distinctColors(copy) > 40)
                assertTrue("$a doesn't animate", diff(copy, f2) > 20)
            }
        }
    }

    @Test
    fun codingSequence() {
        val app = ApplicationProvider.getApplicationContext<ClaudeAutoApp>()
        val g = app.graph
        g.chat.setLocalActivity(Activity.CODING, "Editing src/player.js")
        val r = SceneRenderer(app, g, 1.5f)
        val bmp = Bitmap.createBitmap(800, 480, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        var now = 3_000_000L
        for (i in 0 until 16) {
            repeat(30) { r.draw(c, 800, 480, Rect(0, 0, 800, 480), now); now += 33 }
            out.resolve("seq_coding_%02d.png".format(i)).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun rendersChatPanel() {
        val app = ApplicationProvider.getApplicationContext<ClaudeAutoApp>()
        val g = app.graph
        val field = g.chat.javaClass.getDeclaredField("_messages").apply { isAccessible = true }
        (field.get(g.chat) as MutableStateFlow<List<ChatMessage>>).value = listOf(
            ChatMessage("1", Role.USER, "Add a double jump to the player and make the snow particles bigger"),
            ChatMessage("2", Role.TOOL, "Edit src/player.js", toolName = "Edit", activity = Activity.CODING),
            ChatMessage("3", Role.ASSISTANT, "Done! The player can now double jump.\n```js\nif (jumps < 2) { vy = -JUMP; jumps++ }\n```\nI also doubled the snowflake size."),
        )
        g.chat.setLocalActivity(Activity.DONE)
        val r = SceneRenderer(app, g, 1.5f)
        r.openChat()
        val bmp = render(r, 1280, 720, Rect(0, 0, 1280, 720), 40, 2_000_000L)
        out.resolve("wide_chat.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(distinctColors(bmp) > 40)
    }

    @Test
    fun drivingReactions() {
        val app = ApplicationProvider.getApplicationContext<ClaudeAutoApp>()
        val g = app.graph
        g.chat.setLocalActivity(Activity.IDLE)
        val r = SceneRenderer(app, g, 1.5f).apply { allowDrivePreview = true }
        val start = 5_000_000L
        g.drivePreviewAt.value = start
        val bmp = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val shots = mapOf(9.0f to "city", 16.5f to "road", 23f to "highway", 30.5f to "fast", 32.45f to "hard_brake", 41.5f to "stopped", 45.5f to "parked")
        var i = 0
        val total = (DrivePreview.durationS * 30).toInt()
        val taken = mutableSetOf<String>()
        while (i < total) {
            val now = start + i * 33L
            r.draw(c, 1280, 720, android.graphics.Rect(0, 0, 1280, 720), now)
            val sec = i * 0.033f
            shots.forEach { (at, name) ->
                if (name !in taken && sec >= at) {
                    taken += name
                    out.resolve("drive_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            i++
        }
        assertTrue(taken.size == shots.size)
    }
}
