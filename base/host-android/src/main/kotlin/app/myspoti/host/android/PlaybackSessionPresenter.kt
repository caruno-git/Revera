package app.myspoti.host.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.Uri
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.media.VolumeProviderCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver

/**
 * Formats and publishes [MediaSessionCompat] metadata, playback state, queue items,
 * remote volume routing, and MediaStyle notifications for [PlaybackService].
 */
internal class PlaybackSessionPresenter(
    private val context: Context,
    private val session: MediaSessionCompat,
    private val covers: PlaybackCoverLoader,
) {
    private var metadataOf: NowPlayingInfo? = null
    private var metadataArt: Bitmap? = null
    private var notified: NowPlayingInfo? = null
    private var notifiedCover: Bitmap? = null

    fun initializeSession() {
        session.setSessionActivity(launchIntent())
        // Android Auto binds on a cold start before state arrives: publish paused + full actions so play works.
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(ACTIONS)
                .setState(PlaybackStateCompat.STATE_PAUSED, 0L, 0f)
                .build(),
        )
        session.isActive = true
    }

    fun createChannel() {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.msp_channel_playback),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { setShowBadge(false) },
            )
        }
    }

    fun applyMetadataAndState(
        raw: NowPlayingInfo,
        queue: List<QueueEntry>,
        activeQueueId: Long,
        onCoverLoaded: () -> Unit,
    ) {
        val info = raw.coverUrl?.let { raw.copy(coverUrl = Covers.large(it)) } ?: raw
        covers.ensureLoaded(info.coverUrl, onCoverLoaded)
        val buildMetadata = fun(withArt: Boolean) = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, info.id)
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, info.title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, info.artist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, info.album)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, info.coverUrl)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, info.durationMs)
            .apply {
                val art = covers.currentCover.takeIf {
                    withArt && info.coverUrl == covers.currentCoverUrl && it?.isRecycled == false
                }
                putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, art)
                putBitmap(MediaMetadataCompat.METADATA_KEY_ART, art)
            }
            .build()
        val art = covers.currentCover
        if (metadataOf?.sameMetadata(info) != true || metadataArt !== art) {
            metadataOf = info
            metadataArt = art
            runCatching { session.setMetadata(buildMetadata(true)) }.onFailure {
                Log.w("Myspoti", "session art rejected, metadata without it: $it")
                session.setMetadata(buildMetadata(false))
            }
        }
        applyPlaybackState(info, queue, activeQueueId)
    }

    fun applyPlaybackState(info: NowPlayingInfo, queue: List<QueueEntry>, activeQueueId: Long) {
        val state = when {
            info.buffering && info.playing -> PlaybackStateCompat.STATE_BUFFERING
            info.playing -> PlaybackStateCompat.STATE_PLAYING
            else -> PlaybackStateCompat.STATE_PAUSED
        }
        session.setShuffleMode(
            if (info.shuffle) PlaybackStateCompat.SHUFFLE_MODE_ALL else PlaybackStateCompat.SHUFFLE_MODE_NONE,
        )
        session.setRepeatMode(
            when (info.repeat) {
                1 -> PlaybackStateCompat.REPEAT_MODE_ALL
                2, 3 -> PlaybackStateCompat.REPEAT_MODE_ONE
                else -> PlaybackStateCompat.REPEAT_MODE_NONE
            },
        )
        val repeatLabel = when (info.repeat) {
            1 -> R.string.msp_repeat_all
            2, 3 -> R.string.msp_repeat_one
            else -> R.string.msp_repeat_off
        }
        val repeatIcon = when (info.repeat) {
            1 -> R.drawable.msp_ic_repeat_on
            2, 3 -> R.drawable.msp_ic_repeat_one
            else -> R.drawable.msp_ic_repeat
        }
        val pb = PlaybackStateCompat.Builder()
            .setActions(if (info.episode) ACTIONS or SKIP_ACTIONS else ACTIONS)
            .addCustomAction(
                ACTION_LIKE,
                context.getString(if (info.liked) R.string.msp_unlike else R.string.msp_like),
                if (info.liked) R.drawable.msp_ic_liked else R.drawable.msp_ic_like,
            )
            .addCustomAction(
                ACTION_SHUFFLE,
                context.getString(if (info.shuffle) R.string.msp_shuffle_off else R.string.msp_shuffle_on),
                if (info.shuffle) R.drawable.msp_ic_shuffle_on else R.drawable.msp_ic_shuffle,
            )
        if (!info.episode && info.id.startsWith("spotify:track:")) {
            pb.addCustomAction(
                ACTION_RADIO,
                context.getString(R.string.msp_start_radio),
                if (info.radio) R.drawable.msp_ic_radio_on else R.drawable.msp_ic_radio,
            )
        }
        pb.addCustomAction(ACTION_REPEAT, context.getString(repeatLabel), repeatIcon)
        session.setPlaybackState(
            pb.setState(state, info.positionMs, if (info.playing && !info.buffering) info.speed else 0f)
                .setActiveQueueItemId(QueueSync.activeRow(queue, activeQueueId, info.title, info.artist))
                .build(),
        )
    }

    fun applyQueue(queueTitle: String?, queue: List<QueueEntry>, activeQueueId: Long, current: NowPlayingInfo?) {
        session.setQueueTitle(queueTitle)
        session.setQueue(
            queue.map { e ->
                MediaSessionCompat.QueueItem(
                    MediaDescriptionCompat.Builder()
                        .setTitle(e.title)
                        .setSubtitle(e.artist)
                        .setIconUri(e.iconUri?.let(Uri::parse))
                        .build(),
                    e.id,
                )
            }.takeIf { it.isNotEmpty() },
        )
        val state = session.controller.playbackState ?: return
        val active = QueueSync.activeRow(queue, activeQueueId, current?.title, current?.artist)
        if (state.activeQueueItemId != active) {
            session.setPlaybackState(PlaybackStateCompat.Builder(state).setActiveQueueItemId(active).build())
        }
    }

    fun buildNotificationIfChanged(
        info: NowPlayingInfo,
        foreground: Boolean,
        onCoverLoaded: () -> Unit,
    ): Notification? {
        if (covers.clearIfRecycled()) {
            covers.loadCover(info.coverUrl?.let(Covers::large), onCoverLoaded)
        }
        val art = covers.currentCover
        val renotify = notified?.sameNotification(info) != true || notifiedCover !== art || !foreground
        if (!renotify) return null
        val notification = buildNotification(info)
        notified = info
        notifiedCover = art
        return notification
    }

    fun buildNotification(info: NowPlayingInfo?): Notification {
        val playing = info?.playing == true
        val liked = info?.liked == true
        val episode = info?.episode == true
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.msp_ic_notification)
            .setContentTitle(info?.title ?: "")
            .setContentText(info?.artist ?: "")
            .setSubText(info?.album)
            .setLargeIcon(covers.currentCover?.takeIf { !it.isRecycled })
            .setContentIntent(launchIntent())
            .setDeleteIntent(MediaButtonReceiver.buildMediaButtonPendingIntent(context, PlaybackStateCompat.ACTION_STOP))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(
                if (liked) R.drawable.msp_ic_liked else R.drawable.msp_ic_like,
                context.getString(if (liked) R.string.msp_unlike else R.string.msp_like),
                likeIntent(),
            )
            .addAction(
                if (episode) R.drawable.msp_ic_replay_15 else R.drawable.msp_ic_previous,
                context.getString(if (episode) R.string.msp_back_15 else R.string.msp_previous),
                MediaButtonReceiver.buildMediaButtonPendingIntent(
                    context,
                    if (episode) PlaybackStateCompat.ACTION_REWIND else PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS,
                ),
            )
            .addAction(
                if (playing) R.drawable.msp_ic_pause else R.drawable.msp_ic_play,
                context.getString(if (playing) R.string.msp_pause else R.string.msp_play),
                MediaButtonReceiver.buildMediaButtonPendingIntent(context, PlaybackStateCompat.ACTION_PLAY_PAUSE),
            )
            .addAction(
                if (episode) R.drawable.msp_ic_forward_15 else R.drawable.msp_ic_next,
                context.getString(if (episode) R.string.msp_forward_15 else R.string.msp_next),
                MediaButtonReceiver.buildMediaButtonPendingIntent(
                    context,
                    if (episode) PlaybackStateCompat.ACTION_FAST_FORWARD else PlaybackStateCompat.ACTION_SKIP_TO_NEXT,
                ),
            )
            .setStyle(MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(1, 2, 3))
            .build()
    }

    fun setPlaybackRouting(remote: Boolean, volume: Int, onVolumeChange: (Int) -> Unit) {
        if (!remote) {
            session.setPlaybackToLocal(AudioManager.STREAM_MUSIC)
            return
        }
        session.setPlaybackToRemote(object : VolumeProviderCompat(VOLUME_CONTROL_ABSOLUTE, 100, volume) {
            override fun onSetVolumeTo(volume: Int) {
                currentVolume = volume
                onVolumeChange(volume)
            }

            override fun onAdjustVolume(direction: Int) {
                val v = (currentVolume + direction * 5).coerceIn(0, 100)
                currentVolume = v
                onVolumeChange(v)
            }
        })
    }

    private fun likeIntent(): PendingIntent = PendingIntent.getForegroundService(
        context,
        1,
        Intent(context, PlaybackService::class.java).setAction(INTENT_ACTION_LIKE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun launchIntent(): PendingIntent? {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    companion object {
        const val CHANNEL_ID = "playback"
        const val NOTIFICATION_ID = 1
        const val ACTION_LIKE = "like"
        const val INTENT_ACTION_LIKE = "app.myspoti.host.android.ACTION_LIKE"
        const val ACTION_SHUFFLE = "shuffle"
        const val ACTION_RADIO = "radio"
        const val ACTION_REPEAT = "repeat"
        private val ACTIONS = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH or
            PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM or PlaybackStateCompat.ACTION_SET_SHUFFLE_MODE or
            PlaybackStateCompat.ACTION_SET_REPEAT_MODE
        private val SKIP_ACTIONS = PlaybackStateCompat.ACTION_FAST_FORWARD or PlaybackStateCompat.ACTION_REWIND
    }
}
