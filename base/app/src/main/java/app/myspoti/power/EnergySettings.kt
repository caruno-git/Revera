package app.myspoti.power

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Application-owned preferences (the app's saver is independent of Android's); no polling or playback commands. */
object EnergySettings {
    private const val PREFS_NAME = "energy_settings"
    private const val KEY_SMOOTH_DISPLAY = "smooth_display"
    private const val KEY_THERMAL_GUARD = "thermal_guard"
    private const val KEY_MANUAL_SAVER = "manual_saver"
    private const val KEY_BLACK_BACKGROUND = "black_background"
    private const val KEY_CANVAS = "canvas"
    private const val RELEASE_DELAY_MS = 60_000L

    private val mutableState = MutableStateFlow(EnergyState())
    val state = mutableState.asStateFlow()
    var oledBlack by mutableStateOf(false)
        private set

    @Volatile private var app: Application? = null
    @Volatile private var preferences: SharedPreferences? = null
    @Volatile private var hot = false
    @Volatile private var latestThermal = 0
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val release = Runnable {
        if (latestThermal < PowerManager.THERMAL_STATUS_MODERATE) { hot = false; refresh() }
    }

    @Synchronized
    fun init(context: Context) {
        if (app != null) return
        val application = context.applicationContext as? Application ?: return
        app = application
        val prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        preferences = prefs
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        watchHeat(application)
        refresh()
    }

    private fun watchHeat(application: Application) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = application.getSystemService(PowerManager::class.java) ?: return
        runCatching {
            pm.addThermalStatusListener(application.mainExecutor) { status ->
                latestThermal = status
                handler.removeCallbacks(release)
                if (status >= PowerManager.THERMAL_STATUS_MODERATE) {
                    if (!hot) { hot = true; refresh() }
                } else if (hot) {
                    handler.postDelayed(release, RELEASE_DELAY_MS)
                }
            }
        }
    }

    fun setSmoothDisplay(enabled: Boolean) = updatePref(KEY_SMOOTH_DISPLAY, enabled, default = true)
    fun setThermalGuard(enabled: Boolean) = updatePref(KEY_THERMAL_GUARD, enabled, default = true)
    fun setSaver(enabled: Boolean) = updatePref(KEY_MANUAL_SAVER, enabled, default = false)
    fun setBlackBackground(enabled: Boolean) = updatePref(KEY_BLACK_BACKGROUND, enabled, default = false)
    fun setCanvasEnabled(enabled: Boolean) = updatePref(KEY_CANVAS, enabled, default = true)

    private fun updatePref(key: String, enabled: Boolean, default: Boolean) {
        val prefs = preferences ?: return
        if (prefs.getBoolean(key, default) == enabled) return
        prefs.edit { putBoolean(key, enabled) }
        refresh()
    }

    private fun refresh() {
        val prefs = preferences ?: return
        if (app == null) return
        val next = EnergyState(
            manualSaver = prefs.getBoolean(KEY_MANUAL_SAVER, false),
            blackPreference = prefs.getBoolean(KEY_BLACK_BACKGROUND, false),
            canvasEnabled = prefs.getBoolean(KEY_CANVAS, true),
            smoothDisplay = prefs.getBoolean(KEY_SMOOTH_DISPLAY, true),
            thermalGuard = prefs.getBoolean(KEY_THERMAL_GUARD, true),
            thermalHot = hot,
        )
        if (mutableState.value == next) return
        mutableState.value = next
        if (oledBlack != next.blackPreference) oledBlack = next.blackPreference
    }
}
