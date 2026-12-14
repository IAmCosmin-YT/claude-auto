package com.claudeauto.car

import androidx.car.app.CarContext
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.Speed
import androidx.car.app.versioning.CarAppApiLevels
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.claudeauto.BuildConfig
import kotlin.math.abs

/**
 * Tracks whether the vehicle is moving. While moving the car UI switches to its glanceable layout
 * and video stays paused. If the host does not report speed, release builds assume the car is
 * moving (fail safe); debug builds assume parked so everything can be tested on the DHU.
 */
class DrivingMonitor(private val carContext: CarContext) : DefaultLifecycleObserver {
    private val unknownMeansMoving = !BuildConfig.DEBUG

    @Volatile var isMoving: Boolean = unknownMeansMoving
        private set
    @Volatile var speedKnown = false
        private set
    var onChange: ((Boolean) -> Unit)? = null
    /** Current speed in km/h, NaN when the car does not report it. Drives Claude's driving reactions. */
    @Volatile var speedKmh: Float = Float.NaN
        private set
    /** Smoothed acceleration in m/s² (negative = slowing down / braking). */
    @Volatile var accel: Float = 0f
        private set
    private var lastMps = Float.NaN
    private var lastAt = 0L

    private var carInfo: CarInfo? = null

    private val listener = OnCarDataAvailableListener<Speed> { speed ->
        val v = speed.rawSpeedMetersPerSecond.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value
        speedKnown = v != null
        if (v != null) {
            val now = android.os.SystemClock.elapsedRealtime()
            val mps = abs(v)
            if (!lastMps.isNaN() && now > lastAt) {
                val dt = ((now - lastAt) / 1000f).coerceIn(0.05f, 2f)
                val a = (mps - lastMps) / dt
                accel += (a - accel) * 0.5f
            }
            lastMps = mps; lastAt = now
            speedKmh = mps * 3.6f
        }
        val moving = v?.let { abs(it) > MOVING_MPS } ?: unknownMeansMoving
        if (moving != isMoving) { isMoving = moving; onChange?.invoke(moving) }
    }

    override fun onCreate(owner: LifecycleOwner) {
        if (carContext.carAppApiLevel < CarAppApiLevels.LEVEL_3) return
        try {
            val info = carContext.getCarService(CarHardwareManager::class.java).carInfo
            info.addSpeedListener(ContextCompat.getMainExecutor(carContext), listener)
            carInfo = info
        } catch (e: SecurityException) {
            // CAR_SPEED not granted by the host: keep the fail-safe default.
        } catch (e: IllegalStateException) {
            // No hardware manager on this host.
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        carInfo?.removeSpeedListener(listener)
        carInfo = null
    }

    private companion object { const val MOVING_MPS = 0.5f }
}
