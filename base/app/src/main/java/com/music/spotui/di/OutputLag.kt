package com.music.spotui.di

import android.os.SystemClock
import app.myspoti.host.android.AppLog
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.ui.components.AudioRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Estimates Bluetooth output latency (~200 ms) off the UI frame path so lyrics and video stay
 * aligned with what is heard.
 */
object OutputLag {
    private const val CHECK_MS = 3_000L
    private const val BLUETOOTH_MS = 200L

    @Volatile private var lag = 0L
    @Volatile private var askedAt = 0L
    private val asking = AtomicBoolean(false)

    fun ms(): Long {
        val now = SystemClock.elapsedRealtime()
        if (now - askedAt > CHECK_MS && asking.compareAndSet(false, true)) {
            askedAt = now
            MyspotiRuntime.scope.launch(Dispatchers.IO) {
                try {
                    val route = AudioRoute.current(Graph.app)
                    val l = if (route.kind == AudioRoute.Kind.BLUETOOTH) BLUETOOTH_MS else 0L
                    if (l != lag) AppLog.d("sound heard $l ms late (${route.kind.name.lowercase()}): clip and lyrics follow")
                    lag = l
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ex: Exception) {
                    AppLog.d("output lag check failed: ${ex.javaClass.simpleName}")
                } finally {
                    asking.set(false)
                }
            }
        }
        return lag
    }
}
