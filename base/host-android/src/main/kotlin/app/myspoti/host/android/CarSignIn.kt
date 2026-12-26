package app.myspoti.host.android

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media.utils.MediaConstants

/**
 * A car with no account in place: its media app shows a message and a button to the sign-in screen
 * ([screen], null when no sign-in is needed), which the car opens only while parked.
 */
internal class CarSignIn(
    private val context: Context,
    private val session: MediaSessionCompat,
    private val screen: () -> Intent?,
) {
    /** The session shows the message. */
    private var shown = false

    /** Shows the message when the sign-in is needed; true then. */
    fun ask(): Boolean {
        val target = screen() ?: return false
        shown = true
        val open = PendingIntent.getActivity(context, 1, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session.isActive = true
        session.setPlaybackState(PlaybackStateCompat.Builder()
            .setState(PlaybackStateCompat.STATE_ERROR, 0L, 0f)
            .setErrorMessage(PlaybackStateCompat.ERROR_CODE_AUTHENTICATION_EXPIRED, context.getString(R.string.msp_car_sign_in_needed))
            .setExtras(Bundle().apply {
                putString(MediaConstants.PLAYBACK_STATE_EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL, context.getString(R.string.msp_car_sign_in))
                putParcelable(MediaConstants.PLAYBACK_STATE_EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT, open)
            })
            .build())
        return true
    }

    /** The account came or went: the message again, or [idle] in its place. */
    fun changed(idle: PlaybackStateCompat) {
        if (ask() || !shown) return
        shown = false
        session.isActive = true
        session.setPlaybackState(idle)
    }
}
