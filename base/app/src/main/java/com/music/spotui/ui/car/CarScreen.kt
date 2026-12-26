/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.car

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import app.myspoti.host.android.Car

/** The app's own screens in a car (Android Automotive OS). Nothing here applies to any other device. */
internal object CarScreen {
    /** A car's screen is read at arm's length: everything of the app is drawn this much larger. */
    private const val SCALE = 1.4f

    /** The larger density for the app's activity in a car, or null anywhere else. */
    fun configuration(base: Context): Configuration? {
        if (!Car.isCar(base)) return null
        return Configuration().apply { densityDpi = (base.resources.configuration.densityDpi * SCALE).toInt() }
    }
}

/** True in a car that runs Android itself (Android Automotive OS). */
@Composable
fun inCar(): Boolean {
    val context = LocalContext.current
    return remember(context) { Car.isCar(context) }
}
