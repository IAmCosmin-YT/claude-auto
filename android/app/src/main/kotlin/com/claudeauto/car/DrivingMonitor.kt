package com.claudeauto.car

import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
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
 *
 * Many cars don't share their speed with apps ("not supported"). Then the phone's GPS speed is
 * used instead. Location is only read here to get the speed: it is never stored or sent anywhere.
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
        if (v != null) {
            carSpeedAt = SystemClock.elapsedRealtime()
            if (gpsOn) stopGps()
            CarDiag.speedState("receiving speed from the car")
            update(abs(v))
        } else {
            if (!gpsOn) CarDiag.speedState("car reports speed as ${statusName(raw.status)}")
            startGps()
            if (!gpsOn) update(null)
        }
    }

    private var carSpeedAt = 0L
    @Volatile private var gpsOn = false
    private var lastFix: Location? = null
    private var gpsFixes = 0

    private val gpsListener = LocationListener { loc ->
        // The car's own speed wins whenever it has reported recently.
        if (SystemClock.elapsedRealtime() - carSpeedAt < 3000) return@LocationListener
        val prev = lastFix
        val mps = when {
            loc.hasSpeed() -> loc.speed
            prev != null && loc.elapsedRealtimeNanos > prev.elapsedRealtimeNanos ->
                prev.distanceTo(loc) / ((loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1e9f)
            else -> null
        }
        lastFix = loc
        if (gpsFixes++ == 0) CarDiag.speedState("receiving speed from the phone's GPS")
        update(mps)
    }

    /** One speed reading in m/s (null = unknown): speed, smoothed acceleration and moving state. */
    private fun update(mps: Float?) {
        speedKnown = mps != null
        if (mps != null) {
            val now = SystemClock.elapsedRealtime()
            if (!lastMps.isNaN() && now > lastAt) {
                val dt = ((now - lastAt) / 1000f).coerceIn(0.05f, 2f)
                val a = (mps - lastMps) / dt
                accel += (a - accel) * 0.5f
            }
            lastMps = mps; lastAt = now
            speedKmh = mps * 3.6f
        } else speedKmh = Float.NaN
        val moving = mps?.let { it > MOVING_MPS } ?: unknownMeansMoving
        if (moving != isMoving) { isMoving = moving; onChange?.invoke(moving) }
    }

    private fun startGps() {
        if (gpsOn) return
        if (ContextCompat.checkSelfPermission(carContext, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            if (!askedLocation) {
                askedLocation = true
                CarDiag.speedState("car has no speed; asking for location to use the phone's GPS")
                runCatching {
                    carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) { granted, _ ->
                        if (Manifest.permission.ACCESS_FINE_LOCATION in granted) startGps()
                        else CarDiag.speedState("car has no speed and location was refused")
                    }
                }.onFailure { CarDiag.speedState("could not ask for location: ${it.message}") }
            }
            return
        }
        try {
            val lm = carContext.getSystemService(LocationManager::class.java)
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) { CarDiag.speedState("car has no speed and the phone's location is off"); return }
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gpsListener, Looper.getMainLooper())
            gpsOn = true
            CarDiag.speedState("car has no speed; waiting for the phone's GPS")
        } catch (e: Exception) {
            CarDiag.speedState("could not start GPS: ${e.message}")
        }
    }

    private fun stopGps() {
        runCatching { carContext.getSystemService(LocationManager::class.java).removeUpdates(gpsListener) }
        gpsOn = false; lastFix = null; gpsFixes = 0
    }

    private var askedLocation = false

    override fun onCreate(owner: LifecycleOwner) {
        if (carContext.carAppApiLevel < CarAppApiLevels.LEVEL_3) { CarDiag.speedState("car API ${carContext.carAppApiLevel} has no speed data"); startGps(); return }
        if (ContextCompat.checkSelfPermission(carContext, CAR_SPEED) == PackageManager.PERMISSION_GRANTED) { register(); return }
        CarDiag.speedState("waiting for the car speed permission")
        // Shows Android Auto's own prompt (it may ask you to confirm on the phone).
        runCatching {
            carContext.requestPermissions(listOf(CAR_SPEED)) { granted, _ ->
                if (CAR_SPEED in granted) register() else { CarDiag.speedState("car speed permission refused"); startGps() }
            }
        }.onFailure { CarDiag.speedState("could not ask for the speed permission: ${it.message}"); startGps() }
    }

    private fun register() {
        if (carInfo != null) return
        try {
            val info = carContext.getCarService(CarHardwareManager::class.java).carInfo
            info.addSpeedListener(ContextCompat.getMainExecutor(carContext), listener)
            carInfo = info
            CarDiag.speedState("listening for speed")
        } catch (e: SecurityException) {
            CarDiag.speedState("speed permission missing (${e.message})"); startGps()
        } catch (e: Exception) {
            CarDiag.speedState("no speed sensor on this host: ${e.message}"); startGps()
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
        stopGps()
    }

    private companion object {
        const val MOVING_MPS = 0.5f
        const val CAR_SPEED = "com.google.android.gms.permission.CAR_SPEED"
    }
}
