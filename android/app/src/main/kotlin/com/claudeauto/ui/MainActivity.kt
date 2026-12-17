package com.claudeauto.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.claudeauto.graph
import com.claudeauto.net.ConnState
import kotlinx.coroutines.flow.MutableStateFlow

enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Claude", Icons.Filled.Home),
    CHAT("Chat", Icons.AutoMirrored.Filled.Chat),
    MEDIA("Media", Icons.Filled.PhotoLibrary),
    DESKTOP("Desktop", Icons.Filled.DesktopWindows),
    SETTINGS("Settings", Icons.Filled.Settings),
}

/** A pairing link (QR / deep link) waiting to be confirmed on the pairing screen. */
data class PairLink(val hosts: List<String>, val port: Int, val fingerprint: String, val secret: String, val name: String)

class MainActivity : ComponentActivity() {
    val pendingPair = MutableStateFlow<PairLink?>(null)

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIntent(intent)
        askPermissions()
        // The phone UI holds the connection open while it is visible.
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = graph.connection.acquire()
            override fun onStop(owner: LifecycleOwner) = graph.connection.release()
        })
        setContent { ClaudeAutoTheme { Root(this) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        parsePairUri(uri)?.let { pendingPair.value = it }
    }

    private fun askPermissions() {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(CAR_SPEED) // lets Android Auto share the car's speed (Claude's driving reactions)
            // GPS speed for cars that don't share theirs. Used only for the speed, never stored or sent.
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())
    }

    companion object {
        fun parsePairUri(uri: Uri): PairLink? {
            if (uri.scheme != "claudeauto" || uri.host != "pair") return null
            val hosts = uri.getQueryParameter("h")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: return null
            val port = uri.getQueryParameter("p")?.toIntOrNull() ?: return null
            val fp = uri.getQueryParameter("fp")?.lowercase()?.filter { it.isLetterOrDigit() } ?: return null
            val secret = uri.getQueryParameter("s") ?: return null
            if (hosts.isEmpty() || fp.length != 64) return null
            return PairLink(hosts, port, fp, secret, uri.getQueryParameter("n").orEmpty())
        }
    }
}

@Composable
private fun Root(activity: MainActivity) {
    val g = activity.graph
    val status by g.connection.status.collectAsState()
    val pending by activity.pendingPair.collectAsState()
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }

    if (status.state == ConnState.NOT_PAIRED || pending != null) {
        Box(Modifier.fillMaxSize().background(nightBrush)) {
            PairScreen(link = pending, onDone = { activity.pendingPair.value = null })
        }
        return
    }

    // Remote desktop in landscape is fullscreen: no tab bar under the PC screen.
    val desktopFull = tab == Tab.DESKTOP &&
        androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    Scaffold(
        containerColor = C.Night,
        bottomBar = {
            if (!desktopFull) NavigationBar(containerColor = Color(0xFF0A1333)) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t, onClick = { tab = t },
                        icon = { Icon(t.icon, contentDescription = t.label) }, label = { Text(t.label) },
                        colors = NavigationBarItemDefaults.colors(indicatorColor = C.Claude.copy(alpha = 0.3f), selectedIconColor = C.ClaudeLight, selectedTextColor = C.ClaudeLight, unselectedIconColor = C.Muted, unselectedTextColor = C.Muted),
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.fillMaxSize().background(nightBrush).padding(pad)) {
            when (tab) {
                Tab.HOME -> HomeScreen(onOpenTab = { tab = it })
                Tab.CHAT -> ChatScreen()
                Tab.MEDIA -> MediaScreen()
                Tab.DESKTOP -> RemoteDesktopScreen()
                Tab.SETTINGS -> SettingsScreen()
            }
        }
    }
}

private const val CAR_SPEED = "com.google.android.gms.permission.CAR_SPEED"
