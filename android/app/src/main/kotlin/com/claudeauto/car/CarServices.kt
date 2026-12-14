package com.claudeauto.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SessionInfo
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.claudeauto.graph

/**
 * Registered under the NAVIGATION category: takes the navigation slot (full screen, replaces
 * Google Maps). Disabled by default; enabled from phone settings → Android Auto layout.
 */
open class ClaudeCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            // Lets the Desktop Head Unit connect to debug builds.
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(sessionInfo: SessionInfo): Session = ClaudeCarSession()
}

/**
 * The same app under the WEATHER category (default). Android Auto keeps Google Maps in the
 * navigation slot and shows Claude Auto beside it in the split-screen dashboard, still with a
 * full drawing surface.
 */
class ClaudeWeatherCarAppService : ClaudeCarAppService()

class ClaudeCarSession : Session() {
    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) { carContext.graph.connection.acquire() }
            override fun onDestroy(owner: LifecycleOwner) {
                val g = carContext.graph
                g.voice.cancel()
                g.playback.stop()
                g.connection.release()
            }
        })
    }

    override fun onCreateScreen(intent: Intent): Screen = MainCarScreen(carContext)
}
