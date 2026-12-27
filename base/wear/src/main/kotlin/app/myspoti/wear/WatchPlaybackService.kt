package app.myspoti.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo

/** Keeps the process and the sound going while the watch plays (a media playback foreground service). */
class WatchPlaybackService : Service() {
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE) {
            WatchEngine.pause()
            WatchLocal.pause()
            return START_NOT_STICKY
        }
        if (!channelCreated) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.wear_playing_channel), NotificationManager.IMPORTANCE_LOW),
            )
            channelCreated = true
        }
        val local = WatchLocal.now.value
        val engine = WatchEngine.now.value
        val open = PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(local?.name ?: engine?.name ?: getString(R.string.app_name))
            .setContentText(local?.artists ?: engine?.artists.orEmpty())
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        lastTitle = null
        lastArtists = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "playback"
        const val ACTION_PAUSE = "app.myspoti.wear.PAUSE"
        @Volatile private var channelCreated = false
        @Volatile private var running = false
        @Volatile private var lastTitle: String? = null
        @Volatile private var lastArtists: String? = null

        /** Foreground while [playing]; gone a moment after it stops, with the engine's device. */
        fun follow(context: Context, playing: Boolean) {
            val local = WatchLocal.now.value
            val engine = WatchEngine.now.value
            // Either player playing keeps it: the extensions' one or the account's.
            val any = playing || local?.playing == true || engine?.playing == true
            if (any) {
                val title = local?.name ?: engine?.name
                val artists = local?.artists ?: engine?.artists.orEmpty()
                if (running && title == lastTitle && artists == lastArtists) return
                running = true
                lastTitle = title
                lastArtists = artists
                val intent = Intent(context, WatchPlaybackService::class.java)
                if (runCatching { context.startForegroundService(intent) }.isFailure) {
                    running = false
                    lastTitle = null
                    lastArtists = null
                }
            } else {
                if (!running) return
                running = false
                lastTitle = null
                lastArtists = null
                context.stopService(Intent(context, WatchPlaybackService::class.java))
            }
        }
    }
}
