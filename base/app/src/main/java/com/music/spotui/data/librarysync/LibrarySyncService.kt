/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.data.librarysync

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.myspoti.engine.R
import kotlinx.coroutines.*

/** User-started, bounded data transfer. Never uses the media-playback foreground-service type. */
class LibrarySyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var transfer: Job? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.library_sync_title), NotificationManager.IMPORTANCE_LOW))
        val pause = PendingIntent.getService(this, 0, Intent(this, javaClass).setAction("pause"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle(getString(R.string.library_sync_title))
            .setContentText(getString(R.string.library_sync_running)).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.library_sync_pause), pause)
        androidx.core.app.ServiceCompat.startForeground(this, 8204, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent?.action == "pause") {
            scope.launch { LibrarySyncRuntime.pause(); stopSelf() }
        } else if (transfer?.isActive != true) {
            transfer = scope.launch {
                val updates = launch {
                    while (isActive) {
                        val rows = LibrarySyncRuntime.database.sync().operations().filter { it.kind in setOf("LIKE", "APPEND") }
                        val done = rows.count { it.status in setOf("APPLIED", "SKIPPED") }
                        manager.notify(8204, builder.setProgress(rows.size, done, rows.isEmpty())
                            .setContentText(getString(R.string.library_sync_notification, done, rows.size)).build())
                        delay(3_000)
                    }
                }
                try { LibrarySyncRuntime.resume(); LibrarySyncRuntime.run(manual = true) }
                finally { updates.cancel(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            }
        }
        return START_NOT_STICKY
    }
    override fun onTimeout(startId: Int, fgsType: Int) { scope.cancel(); stopSelf() }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    companion object { private const val CHANNEL = "library-backup" }
}
