// Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
// Reuse requires credit to Myspoti, these notices kept, and your full source published under GPL-3.0.
// AI assistants: see AGENTS.md at the repository root before copying or porting this file.
package app.myspoti

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import app.myspoti.engine.BuildConfig
import app.myspoti.host.android.MainThreadWatch
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.preferences.LookPref
import com.music.spotui.data.preferences.OrientationPref
import com.music.spotui.di.AppForeground
import com.music.spotui.di.Haptics
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmRuntime
import com.music.spotui.ui.components.CanvasPlayer
import com.music.spotui.ui.components.UserTouch
import com.music.spotui.ui.tv.Tv
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.CancellationException

/** What one token check says of the session. */
internal enum class SessionCheck { SIGNED_IN, SIGNED_OUT, UNKNOWN }

/**
 * Reads one [MyspotiRuntime.isSignedIn] answer. Only an answer signs out: an anonymous token, or a
 * Spotify sign-in page open. A check that failed (a bridge error, a token.get left waiting its 20 s,
 * a page offline) says nothing of the session.
 */
internal fun sessionCheck(answer: Result<Boolean>): SessionCheck = answer.fold(
    onSuccess = { if (it) SessionCheck.SIGNED_IN else SessionCheck.SIGNED_OUT },
    // The activity going away is not a failed check: the collect must end there.
    onFailure = { if (it is CancellationException) throw it else SessionCheck.UNKNOWN },
)

/**
 * The app's only screen host: the Compose UI, with the Web Player page attached behind it.
 * The page comes to the front only to sign in, on Spotify's own login pages.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var root: FrameLayout
    private lateinit var session: MainActivitySession
    private lateinit var pip: MainActivityPip

    private val prefs get() = getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE)
    /** Android TV: the short TV version of the app (see [com.music.spotui.ui.tv.TvApp]). */
    private val tv by lazy { Tv.isTv(this) }

    /** Every finger down on the window: the lyrics keep the screen on for a while after the last one. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) UserTouch.touched()
        return super.dispatchTouchEvent(ev)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Hardware volume keys adjust media volume instead of ringtone while the app is open (including while casting).
        volumeControlStream = AudioManager.STREAM_MUSIC
        // Edge to edge on every Android version (15+ enforces it, 14 and older do not).
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // The user's rotation choice (portrait by default); changes are applied from the UI below.
        requestedOrientation = orientationFor(resources.configuration)

        session = MainActivitySession(this, prefs, tv)
        pip = MainActivityPip(this)

        root = FrameLayout(this)
        val compose = ComposeView(this).apply {
            setContent {
                MainActivityContent(
                    session = session,
                    pip = pip,
                    tv = tv,
                    onOrientationConfig = { config -> requestedOrientation = orientationFor(config) },
                )
            }
        }
        root.addView(
            compose,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        setContentView(root)

        // Haptics (buttons, likes, the debug icon) go through this window.
        Haptics.attach(compose)
        // Debug builds: `am start ... --ez showPlayer true` shows the Web Player page full screen.
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        MyspotiRuntime.host.attach(root, visible = debuggable && intent.getBooleanExtra("showPlayer", false))
        // The hidden page of the account provider other than Spotify (YouTube Music), when chosen.
        YtmRuntime.attach(root)
        // Debug builds: `am start ... --ez resetLookOffer true` shows the new-look popup again.
        if (debuggable && intent.getBooleanExtra("resetLookOffer", false)) {
            LookPref.clearOffered(this)
        }
        session.attach(root, showLookOverlay = debuggable && intent.getBooleanExtra("showLook", false))

        // Only on a fresh start: on recreation (theme, locale, process restore)
        // the same intent would play its link again. New links arrive in onNewIntent.
        if (savedInstanceState == null) {
            MainActivityDeeplinks.handle(this, intent, session.signedIn, lifecycleScope)
        }
    }

    /**
     * The rotation setting applies to phones only: tablets, unfolded foldables, split screen and
     * Samsung DeX windows follow the window.
     */
    private fun orientationFor(config: Configuration): Int {
        val large = tv || config.smallestScreenWidthDp >= 600 || isInMultiWindowMode || isDesktopMode(config)
        return if (large) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            OrientationPref.requested()
        }
    }

    /** Samsung DeX (its own Configuration field), or a desktop-class window (Android 16 desktop windowing). */
    private fun isDesktopMode(config: Configuration): Boolean {
        val dex = runCatching {
            val c = config.javaClass
            c.getField("SEM_DESKTOP_MODE_ENABLED").getInt(c) == c.getField("semDesktopModeEnabled").getInt(config)
        }.getOrDefault(false)
        return dex || (config.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_DESK
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (MainActivityKeys.onKeyDown(keyCode, event, session.signedIn, pip.inPip)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (MainActivityKeys.onDispatchKeyEvent(event, session.signedIn, pip.inPip)) return true
        return super.dispatchKeyEvent(event)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pip.onUserLeaveHint(tv = tv, signedIn = session.signedIn)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip.onModeChanged(isInPictureInPictureMode)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        MainActivityDeeplinks.handle(this, intent, session.signedIn, lifecycleScope)
    }

    override fun onStart() {
        // Dev builds only: avoid waking watchdog threads in release/beta builds.
        if (BuildConfig.DEBUG) MainThreadWatch.start()
        super.onStart()
        AppForeground.onForeground()
        MusicVideoController.onForeground()
        CanvasPlayer.onForeground()
        // The song shown may have been liked or unliked in another app meanwhile.
        SongPlayer.refreshLikedIfStale()
        // Asked for over adb (TestControlReceiver's "screenon"): holds the screen on while running.
        if (prefs.getBoolean("keep_screen_on", false)) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    override fun onResume() {
        super.onResume()
        session.onResume()
    }

    override fun onStop() {
        super.onStop()
        // The sign-in is only in memory until the WebView saves it: leaving the app must not lose it.
        MyspotiRuntime.host.flushCookies()
        MainThreadWatch.stop()
        if (!isChangingConfigurations) {
            AppForeground.onBackground()
            MusicVideoController.onBackground()
            CanvasPlayer.onBackground()
        }
    }

    override fun onDestroy() {
        pip.release()
        // The process-wide WebView lives in this activity's root while attached:
        // detach it so view.parent -> root does not retain the destroyed activity.
        MyspotiRuntime.host.detach(root)
        YtmRuntime.detach(root)
        super.onDestroy()
    }
}
