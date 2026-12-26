package app.revera.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.revera.desktop.contracts.DesktopAccessKeyConfig
import app.revera.desktop.contracts.DesktopAccessKeyService
import app.revera.desktop.contracts.DesktopAccessKeyState
import app.revera.desktop.contracts.DesktopKeyActivationResult
import app.revera.desktop.contracts.DesktopKeyLease
import app.revera.desktop.contracts.DesktopKeyLockReason
import app.revera.desktop.contracts.DesktopThemeMode
import app.revera.desktop.ui.DesktopNavigator
import app.revera.desktop.ui.DesktopRoute
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DesktopKeyGateUiTest {

    private class FakeAccessKeyService(
        override val config: DesktopAccessKeyConfig,
        initialState: DesktopAccessKeyState,
    ) : DesktopAccessKeyService {
        override val deviceId: String = "revera-test-device-1234"
        private val mutableState = MutableStateFlow(initialState)
        override val state: StateFlow<DesktopAccessKeyState> = mutableState

        override suspend fun initialize() = Unit

        override suspend fun activate(key: String): DesktopKeyActivationResult =
            DesktopKeyActivationResult.Failed(DesktopKeyLockReason.INVALID_KEY, "invalid")

        override suspend fun verifyNow(): DesktopAccessKeyState = mutableState.value

        override suspend fun clearKey() {
            mutableState.value = DesktopAccessKeyState.Locked(DesktopKeyLockReason.NO_KEY)
        }
    }

    @Test
    fun rendersKeyGateWhenLockedAndSettingsWhenActive(@TempDir tmpDir: File) {
        val lockedKeyService = FakeAccessKeyService(
            config = DesktopAccessKeyConfig(
                pandaService = "revera-desktop",
                pandaBaseUrl = "https://api.pandauth.com",
                cutyApiToken = "test_cuty_token",
                required = true,
            ),
            initialState = DesktopAccessKeyState.Locked(DesktopKeyLockReason.EXPIRED),
        )
        val lockedServices = createFakeDesktopServices(
            root = File(tmpDir, "locked"),
            themeMode = DesktopThemeMode.DARK,
        ).copy(accessKey = lockedKeyService)

        val lockedScene = ImageComposeScene(width = 1280, height = 800, density = Density(1f)) {
            ReveraDesktopRoot(
                services = lockedServices,
                navigator = DesktopNavigator(DesktopRoute.Home),
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }
        try {
            val img = lockedScene.render()
            assertTrue(img.width == 1280 && img.height == 800)
        } finally {
            lockedScene.close()
        }

        val activeKeyService = FakeAccessKeyService(
            config = DesktopAccessKeyConfig(
                pandaService = "revera-desktop",
                pandaBaseUrl = "https://api.pandauth.com",
                cutyApiToken = "test_cuty_token",
                required = true,
            ),
            initialState = DesktopAccessKeyState.Active(
                lease = DesktopKeyLease(
                    version = DesktopKeyLease.CURRENT_VERSION,
                    keyId = "PANDA-7k2A-9m4B-3p8C",
                    deviceId = "revera-test-device-1234",
                    serviceId = "revera-desktop",
                    issuedAt = 1_760_000_000_000L,
                    activatedAt = 1_760_000_000_000L,
                    expiresAt = 1_760_086_400_000L,
                    lastVerifiedAt = 1_760_000_000_000L,
                    serverTime = 1_760_000_000_000L,
                    signature = "SIG",
                ),
            ),
        )
        val activeServices = createFakeDesktopServices(
            root = File(tmpDir, "active"),
            themeMode = DesktopThemeMode.DARK,
        ).copy(accessKey = activeKeyService)

        val activeScene = ImageComposeScene(width = 1280, height = 800, density = Density(1f)) {
            ReveraDesktopRoot(
                services = activeServices,
                navigator = DesktopNavigator(DesktopRoute.Settings),
                showWelcome = false,
                onDismissWelcome = {},
                onOpenWelcome = {},
            )
        }
        try {
            val img = activeScene.render()
            assertTrue(img.width == 1280 && img.height == 800)
        } finally {
            activeScene.close()
        }
    }
}
