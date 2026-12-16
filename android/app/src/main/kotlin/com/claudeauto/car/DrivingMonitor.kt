package com.claudeauto.car

import android.content.pm.PackageManager
import androidx.car.app.CarContext
import com.claudeauto.core.CarDiag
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
        val raw = speed.rawSpeedMetersPerSecond
        val v = raw.takeIf { it.status == CarValue.STATUS_SUCCESS }?.value
        speedKnown = v != null
        CarDiag.speedState(if (v != null) "receiving speed" else "car reports speed as ${statusName(raw.status)}")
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
        if (carContext.carAppApiLevel < CarAppApiLevels.LEVEL_3) { CarDiag.speedState("car API ${carContext.carAppApiLevel} has no speed data"); return }
        if (ContextCompat.checkSelfPermission(carContext, CAR_SPEED) == PackageManager.PERMISSION_GRANTED) { register(); return }
        CarDiag.speedState("waiting for the car speed permission")
        // Shows Android Auto's own prompt (it may ask you to confirm on the phone).
        runCatching {
            carContext.requestPermissions(listOf(CAR_SPEED)) { granted, _ ->
                if (CAR_SPEED in granted) register() else CarDiag.speedState("car speed permission refused")
            }
        }.onFailure { CarDiag.speedState("could not ask for the speed permission: ${it.message}") }
    }

    private fun register() {
        if (carInfo != null) return
        try {
            val info = carContext.getCarService(CarHardwareManager::class.java).carInfo
            info.addSpeedListener(ContextCompat.getMainExecutor(carContext), listener)
            carInfo = info
            CarDiag.speedState("listening for speed")
        } catch (e: SecurityException) {
            CarDiag.speedState("speed permission missing (${e.message})")
        } catch (e: Exception) {
            CarDiag.speedState("no speed sensor on this host: ${e.message}")
        }
    }

    private fun statusName(status: Int) = when (status) {
        CarValue.STATUS_UNAVAILABLE -> "unavailable"
        CarValue.STATUS_UNIMPLEMENTED -> "not supported"
        CarValue.STATUS_UNKNOWN -> "unknown"
        else -> "status $status"
    }

    override fun onDestroy(owner: LifecycleOwner) {
        carInfo?.removeSpeedListener(listener)
        carInfo = null
    }

    private companion object {
        const val MOVING_MPS = 0.5f
        const val CAR_SPEED = "com.google.android.gms.permission.CAR_SPEED"
    }
}
