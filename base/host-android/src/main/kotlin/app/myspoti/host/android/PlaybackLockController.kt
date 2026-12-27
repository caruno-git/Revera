package app.myspoti.host.android

import android.annotation.SuppressLint
import android.app.Notification
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat

/**
 * Manages foreground service promotion, pause-grace detachment, CPU wake locks,
 * and Wi-Fi high-performance locks for [PlaybackService].
 */
internal class PlaybackLockController(
    private val service: PlaybackService,
    private val handler: Handler,
    private val currentInfo: () -> NowPlayingInfo?,
) {
    var foreground = false
        private set
    var playingRemote = false
    @Volatile var pausedOnPurpose = false

    private var inPauseGrace = false
    private var cpuLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val locks = PlaybackLocks()
    private val debuggable by lazy { service.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 }

    private val locksRecheck = Runnable { updateLocks(currentInfo()) }

    private val leaveForeground = Runnable {
        inPauseGrace = false
        if (currentInfo()?.makesSound == true) return@Runnable
        releaseLocks()
        if (foreground) {
            ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_DETACH)
            foreground = false
        }
    }

    fun applyNotificationState(info: NowPlayingInfo, notification: Notification?) {
        if (info.makesSound) {
            inPauseGrace = false
            handler.removeCallbacks(leaveForeground)
            updateLocks(info)
            if (notification != null) startForegroundSafely(notification)
        } else {
            if (foreground) {
                if (notification != null) {
                    runCatching { NotificationManagerCompat.from(service).notify(PlaybackSessionPresenter.NOTIFICATION_ID, notification) }
                }
                if (!inPauseGrace) {
                    inPauseGrace = true
                    handler.removeCallbacks(leaveForeground)
                    handler.postDelayed(leaveForeground, PAUSE_GRACE_MS)
                }
                updateLocks(info)
            } else {
                releaseLocks()
                if (notification != null) {
                    runCatching { NotificationManagerCompat.from(service).notify(PlaybackSessionPresenter.NOTIFICATION_ID, notification) }
                }
            }
        }
    }

    fun startForegroundSafely(notification: Notification, always: Boolean = false) {
        if (foreground && !always) {
            runCatching { NotificationManagerCompat.from(service).notify(PlaybackSessionPresenter.NOTIFICATION_ID, notification) }
            return
        }
        runCatching {
            ServiceCompat.startForeground(
                service,
                PlaybackSessionPresenter.NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
            )
            foreground = true
        }.onFailure { AppLog.d("foreground not started: ${it.javaClass.simpleName} ${it.message?.take(80)}") }
    }

    fun stopAfterMediaDismiss() {
        handler.removeCallbacks(leaveForeground)
        inPauseGrace = false
        releaseLocks()
        ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    fun scheduleCloseStop(delayMs: Long) {
        handler.postDelayed({
            ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
            foreground = false
            service.stopSelf()
        }, delayMs)
    }

    fun stopForSignOut() {
        handler.removeCallbacksAndMessages(null)
        ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    fun markPausedOnPurpose() {
        pausedOnPurpose = true
        val info = currentInfo()
        if (info?.makesSound != true) updateLocks(info)
    }

    fun noteNetworkLoad() {
        locks.noteLoad(SystemClock.elapsedRealtime())
        updateLocks(currentInfo())
    }

    fun updateLocks(info: NowPlayingInfo?) {
        if (info?.makesSound == true) pausedOnPurpose = false
        val sounding = info?.makesSound == true || (inPauseGrace && foreground && !pausedOnPurpose)
        val held = locks.decide(info, sounding, playingRemote, SystemClock.elapsedRealtime())
        handler.removeCallbacks(locksRecheck)
        holdCpu(held.cpu)
        holdWifi(held.wifi)
        held.recheckInMs?.let { handler.postDelayed(locksRecheck, it) }
    }

    fun releaseLocks() {
        handler.removeCallbacks(locksRecheck)
        locks.decide(null, sounding = false, remote = false, now = SystemClock.elapsedRealtime())
        holdCpu(false)
        holdWifi(false)
    }

    fun statusSummary(): String {
        val state = if (foreground) "foreground" else "background"
        return "service $state, cpu lock held=${cpuLock?.isHeld}, wifi lock held=${wifiLock?.isHeld}"
    }

    @SuppressLint("WakelockTimeout")
    private fun holdCpu(on: Boolean) {
        runCatching {
            if (on) {
                val cpu = cpuLock ?: service.getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Myspoti:playback")
                    .apply { setReferenceCounted(false) }
                    .also { cpuLock = it }
                cpu.acquire(LOCK_TIMEOUT_MS)
                if (debuggable) ScreenWatch.start(service)
            } else {
                if (debuggable) ScreenWatch.stop(service)
                cpuLock?.takeIf { it.isHeld }?.release()
            }
        }
    }

    private fun holdWifi(on: Boolean) {
        runCatching {
            if (on) {
                val wifi = wifiLock ?: service.applicationContext.getSystemService(WifiManager::class.java)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Myspoti:playback")
                    .apply { setReferenceCounted(false) }
                    .also { wifiLock = it }
                if (!wifi.isHeld) wifi.acquire()
            } else {
                wifiLock?.takeIf { it.isHeld }?.release()
            }
        }
    }

    companion object {
        private const val LOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L
        private const val PAUSE_GRACE_MS = 60_000L
    }
}
