package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopAccessKeyConfig
import java.io.IOException
import java.util.Properties

object DesktopAccessKeyConfigLoader {
    private const val CONFIG_RESOURCE = "revera-keys.properties"

    fun load(
        classLoader: ClassLoader = DesktopAccessKeyConfigLoader::class.java.classLoader,
        sysProp: (String) -> String? = { System.getProperty(it) },
        envVar: (String) -> String? = { System.getenv(it) },
    ): DesktopAccessKeyConfig {
        val props = Properties()
        val stream = classLoader.getResourceAsStream(CONFIG_RESOURCE)
        if (stream != null) {
            try {
                stream.use { props.load(it) }
            } catch (_: IOException) {
                // Fall back to empty bundled properties when resource stream is unreadable.
            }
        }

        val bundledPandaService = props.getProperty("pandaService").orEmpty().trim()
        val bundledPandaBaseUrl = firstNonBlank(
            props.getProperty("pandaBaseUrl"),
            props.getProperty("serverUrl"),
        )
        val bundledPandaGetKeyBaseUrl = props.getProperty("pandaGetKeyBaseUrl").orEmpty().trim()
        val bundledCutyApiToken = props.getProperty("cutyApiToken").orEmpty().trim()
        val bundledCutyQuickLinkBase = props.getProperty("cutyQuickLinkBase").orEmpty().trim()
        val bundledGetKeyUrl = firstNonBlank(
            props.getProperty("getKeyUrl"),
            props.getProperty("yotoLinkUrl"),
        )
        val bundledRequired = parseBoolean(props.getProperty("required"))

        if (bundledRequired == true) {
            val resolvedBase = bundledPandaBaseUrl.ifBlank { DesktopAccessKeyConfig.DEFAULT_PANDA_BASE_URL }
            val resolvedGetKeyBase = bundledPandaGetKeyBaseUrl.ifBlank {
                DesktopAccessKeyConfig.DEFAULT_PANDA_GET_KEY_BASE_URL
            }
            val resolvedCutyBase = bundledCutyQuickLinkBase.ifBlank {
                DesktopAccessKeyConfig.DEFAULT_CUTY_QUICK_LINK_BASE
            }
            return DesktopAccessKeyConfig(
                pandaService = bundledPandaService,
                pandaBaseUrl = resolvedBase,
                pandaGetKeyBaseUrl = resolvedGetKeyBase,
                cutyApiToken = bundledCutyApiToken,
                cutyQuickLinkBase = resolvedCutyBase,
                getKeyUrl = bundledGetKeyUrl,
                required = true,
                serverUrl = resolvedBase,
                yotoLinkUrl = bundledGetKeyUrl,
            )
        }

        val runtimePandaService = firstNonBlank(
            sysProp("revera.key.pandaService"),
            envVar("REVERA_PANDA_SERVICE"),
            bundledPandaService,
        )
        val runtimePandaBaseUrl = firstNonBlank(
            sysProp("revera.key.pandaBaseUrl"),
            envVar("REVERA_PANDA_BASE_URL"),
            sysProp("revera.key.serverUrl"),
            envVar("REVERA_KEY_SERVER_URL"),
            bundledPandaBaseUrl,
            DesktopAccessKeyConfig.DEFAULT_PANDA_BASE_URL,
        )
        val runtimePandaGetKeyBaseUrl = firstNonBlank(
            sysProp("revera.key.pandaGetKeyBaseUrl"),
            envVar("REVERA_PANDA_GET_KEY_BASE_URL"),
            bundledPandaGetKeyBaseUrl,
            DesktopAccessKeyConfig.DEFAULT_PANDA_GET_KEY_BASE_URL,
        )
        val runtimeCutyApiToken = firstNonBlank(
            sysProp("revera.key.cutyApiToken"),
            envVar("REVERA_CUTY_API_TOKEN"),
            bundledCutyApiToken,
        )
        val runtimeCutyQuickLinkBase = firstNonBlank(
            sysProp("revera.key.cutyQuickLinkBase"),
            envVar("REVERA_CUTY_QUICK_LINK_BASE"),
            bundledCutyQuickLinkBase,
            DesktopAccessKeyConfig.DEFAULT_CUTY_QUICK_LINK_BASE,
        )
        val runtimeGetKeyUrl = firstNonBlank(
            sysProp("revera.key.getKeyUrl"),
            envVar("REVERA_GET_KEY_URL"),
            sysProp("revera.key.yotoLinkUrl"),
            envVar("REVERA_YOTO_LINK_URL"),
            bundledGetKeyUrl,
        )
        val runtimeRequired = parseBoolean(sysProp("revera.key.required"))
            ?: parseBoolean(envVar("REVERA_KEY_REQUIRED"))
            ?: bundledRequired
            ?: runtimePandaService.isNotBlank()

        return DesktopAccessKeyConfig(
            pandaService = runtimePandaService,
            pandaBaseUrl = runtimePandaBaseUrl,
            pandaGetKeyBaseUrl = runtimePandaGetKeyBaseUrl,
            cutyApiToken = runtimeCutyApiToken,
            cutyQuickLinkBase = runtimeCutyQuickLinkBase,
            getKeyUrl = runtimeGetKeyUrl,
            required = runtimeRequired,
            serverUrl = runtimePandaBaseUrl,
            yotoLinkUrl = runtimeGetKeyUrl,
        )
    }

    private fun firstNonBlank(vararg values: String?): String =
        values.firstOrNull { !it.isNullOrBlank() }?.trim().orEmpty()

    private fun parseBoolean(raw: String?): Boolean? = when (raw?.trim()?.lowercase()) {
        "true", "1", "yes", "on" -> true
        "false", "0", "no", "off" -> false
        else -> null
    }
}
