/* SPDX-License-Identifier: GPL-3.0-only */
package com.music.spotui.ui.car

import android.content.pm.PackageManager
import app.myspoti.api.account.AccountProviders
import com.music.spotui.ui.screens.Onboarding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The app's own screens: drawn larger in a car, and nothing changed anywhere else. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class CarScreenTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun `a phone keeps its own density`() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, false)
        assertNull(CarScreen.configuration(app))
    }

    @Test
    @Config(sdk = [35], application = android.app.Application::class, qualifiers = "160dpi")
    fun `a car draws everything larger`() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_AUTOMOTIVE, true)
        assertEquals(224, CarScreen.configuration(app)?.densityDpi)
    }

    @Test fun `a car asks to sign in only while no account is in place`() {
        fun asks(signedIn: Boolean, chosen: Boolean, provider: String, car: Boolean = true) =
            Onboarding.carNeedsSignIn(car, signedIn, chosen, provider)
        assertTrue(asks(signedIn = false, chosen = false, provider = AccountProviders.SPOTIFY))
        assertTrue(asks(signedIn = false, chosen = true, provider = AccountProviders.SPOTIFY))
        assertFalse(asks(signedIn = true, chosen = false, provider = AccountProviders.SPOTIFY))
        // YouTube Music was chosen: the library opens with no Spotify session.
        assertFalse(asks(signedIn = false, chosen = true, provider = AccountProviders.YTMUSIC))
        // A phone or a TV keeps its own welcome screen.
        assertFalse(asks(signedIn = false, chosen = false, provider = AccountProviders.SPOTIFY, car = false))
    }
}
