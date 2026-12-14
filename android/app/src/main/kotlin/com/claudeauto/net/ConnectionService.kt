package com.claudeauto.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.claudeauto.R
import com.claudeauto.graph
import com.claudeauto.ui.MainActivity
import kotlinx.coroutines.launch

/**
 * Optional "stay connected" mode for phone-side monitoring with the screen off. Android Auto does
 * not need it: the car session keeps the process alive while the car is connected.
 */
class ConnectionService : LifecycleService() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, ID, build(getString(R.string.notif_waiting)),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        graph.connection.acquire()
        lifecycleScope.launch {
            graph.connection.status.collect { s ->
                val text = if (s.state == ConnState.CONNECTED) getString(R.string.notif_connected, graph.settings.value.serverName.ifEmpty { s.host }) else getString(R.string.notif_waiting)
                nm.notify(ID, build(text))
            }
        }
    }

    private fun build(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_chat)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()

    override fun onDestroy() {
        graph.connection.release()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "connection"
        private const val ID = 7
        fun start(c: Context) = c.startForegroundService(Intent(c, ConnectionService::class.java))
        fun stop(c: Context) = c.stopService(Intent(c, ConnectionService::class.java))
    }
}
