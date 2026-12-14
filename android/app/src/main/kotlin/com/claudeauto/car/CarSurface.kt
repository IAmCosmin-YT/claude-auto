package com.claudeauto.car

import android.graphics.Rect
import android.util.Log
import android.view.Choreographer
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.claudeauto.render.SceneRenderer

/**
 * Android Auto drawing surface: a VSync frame loop that draws the shared [SceneRenderer] with a
 * hardware canvas, and forwards taps and scrolls from the car's touchscreen / controller.
 */
class CarSurface(
    private val carContext: CarContext,
    private val renderer: () -> SceneRenderer?,
    private val onSurface: (density: Float) -> Unit,
    private val onTap: (Float, Float) -> Unit,
    private val calm: () -> Boolean,
) : DefaultLifecycleObserver {
    private var surface: Surface? = null
    private var width = 0
    private var height = 0
    private var visible = Rect()
    private val choreographer = Choreographer.getInstance()
    private var running = false
    private var frame = 0L
    var lastError: String = ""
        private set

    private val callback = object : SurfaceCallback {
        override fun onSurfaceAvailable(container: SurfaceContainer) {
            surface = container.surface
            width = container.width; height = container.height
            if (visible.isEmpty) visible = Rect(0, 0, width, height)
            onSurface(container.dpi / 160f)
            start()
        }
        override fun onVisibleAreaChanged(area: Rect) { visible = Rect(area) }
        override fun onStableAreaChanged(area: Rect) = Unit
        override fun onSurfaceDestroyed(container: SurfaceContainer) { stop(); surface = null }
        override fun onScroll(distanceX: Float, distanceY: Float) { renderer()?.scroll(-distanceY) }
        override fun onFling(velocityX: Float, velocityY: Float) { renderer()?.scroll(-velocityY * 0.15f) }
        override fun onClick(x: Float, y: Float) { onTap(x, y) }
    }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(callback)
    }

    override fun onDestroy(owner: LifecycleOwner) { stop() }

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            render()
            choreographer.postFrameCallback(this)
        }
    }

    private fun start() { if (!running) { running = true; choreographer.postFrameCallback(frameCallback) } }
    private fun stop() { running = false; choreographer.removeFrameCallback(frameCallback) }

    private fun render() {
        val s = surface?.takeIf { it.isValid } ?: return
        val r = renderer() ?: return
        frame++
        // Calm mode (moving, animations reduced): 20 fps is plenty.
        if (calm() && frame % 3L != 0L) return
        val canvas = try { s.lockHardwareCanvas() } catch (e: RuntimeException) { Log.w(TAG, "surface not drawable", e); return }
        try {
            r.draw(canvas, width, height, visible)
        } catch (e: RuntimeException) {
            if (lastError.isEmpty()) { lastError = e.toString(); Log.e(TAG, "draw failed", e) }
        } finally {
            s.unlockCanvasAndPost(canvas)
        }
    }

    private companion object { const val TAG = "CarSurface" }
}
