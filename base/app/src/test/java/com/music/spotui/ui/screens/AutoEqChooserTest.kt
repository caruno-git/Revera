package com.music.spotui.ui.screens

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation.compose.rememberNavController
import app.myspoti.engine.R
import com.music.spotui.data.preferences.EqualizerPref
import com.music.spotui.data.preferences.EqPreset
import com.music.spotui.data.preferences.AutoEqProfile
import com.music.spotui.data.preferences.Look
import com.music.spotui.di.Graph
import com.music.spotui.di.Equalizer
import com.music.spotui.ui.immersive.pages.ImmersiveEqualizerScreen
import com.music.spotui.ui.look.LocalLook
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AutoEqChooserTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before fun initializeThemePreferences() {
        Graph::class.java.getDeclaredField("app").apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
    }

    @Test fun classicChoosesHeadphoneWithoutDocumentPicker() = choose(Look.CLASSIC)
    @Test fun immersiveChoosesHeadphoneWithoutDocumentPicker() = choose(Look.IMMERSIVE)
    @Test fun classicDisablesAutoEqAndRestoresManualPreset() = disable(Look.CLASSIC)
    @Test fun immersiveDisablesAutoEqAndRestoresManualPreset() = disable(Look.IMMERSIVE)

    private fun disable(look: Look) {
        val app = RuntimeEnvironment.getApplication()
        EqualizerPref.setPreset(app, EqPreset.BASS_BOOST)
        EqualizerPref.setAutoEqProfile(app, AutoEqProfile("Test profile", FloatArray(10) { -3f }, -4f, fixedBands = true))
        rule.setContent {
            CompositionLocalProvider(LocalLook provides look) {
                MaterialTheme {
                    val nav = rememberNavController()
                    if (look == Look.CLASSIC) EqualizerScreen(nav) else ImmersiveEqualizerScreen(nav)
                }
            }
        }
        val toggle = rule.onNode(hasText(app.getString(R.string.equalizer_autoeq)) and hasClickAction())
        toggle.assertIsOn().performClick()
        toggle.assertIsOff()
        rule.runOnIdle {
            assertFalse(EqualizerPref.autoEqEnabled)
            assertEquals(EqPreset.BASS_BOOST, EqualizerPref.preset)
            assertEquals(-5f, checkNotNull(Equalizer.current).preampDb, 0f)
        }
    }

    private fun choose(look: Look) {
        var selected: AutoEqProfile? = null
        rule.setContent {
            CompositionLocalProvider(LocalLook provides look) {
                MaterialTheme { AutoEqChooser(onSelect = { selected = it }, close = {}) }
            }
        }
        rule.onNode(hasSetTextAction()).performTextInput("Sennheiser HD600 oratory1990")
        val model = hasText("Sennheiser HD 600") and hasClickAction()
        rule.waitUntil(15_000) { rule.onAllNodes(model).fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(model).performClick()
        rule.runOnIdle { assertTrue(selected?.fixedBands == true) }
    }
}
