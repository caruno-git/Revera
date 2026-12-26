package app.revera.desktop.keys

import app.revera.desktop.contracts.DesktopAccessKeyConfig
import java.io.IOException
import java.util.Properties

object DesktopAccessKeyConfigLoader {
    private const val CONFIG_RESOURCE = "revera-keys.properties"
    const val DEFAULT_PUBLIC_KEY_B64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEs1YWdnbmzDRHdGynsFzdYzSwCpGs8kCWKpFJ/ofmFJnkYI6wMCBZSySWzahreAs58AYiwn7brPttd79drGCyGg=="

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
            }
        }

        val bundledServerUrl = props.getProperty("serverUrl").orEmpty().trim()
        val bundledPublicKey = props.getProperty("publicKey").orEmpty().trim()
        val bundledYotoLink = props.getProperty("yotoLinkUrl").orEmpty().trim()
        val bundledRequired = parseBoolean(props.getProperty("required")) ?: false

        if (bundledRequired) {
            return DesktopAccessKeyConfig(
                serverUrl = bundledServerUrl,
                publicKeyB64 = bundledPublicKey.ifBlank { DEFAULT_PUBLIC_KEY_B64 },
                yotoLinkUrl = bundledYotoLink,
                required = true,
            )
        }

        val runtimeServerUrl = firstNonBlank(
            sysProp("revera.key.serverUrl"),
            envVar("REVERA_KEY_SERVER_URL"),
            bundledServerUrl,
        )
        val runtimePublicKey = firstNonBlank(
            sysProp("revera.key.publicKey"),
            envVar("REVERA_KEY_PUBLIC_KEY"),
            bundledPublicKey,
            DEFAULT_PUBLIC_KEY_B64,
        )
        val runtimeYotoLink = firstNonBlank(
            sysProp("revera.key.yotoLinkUrl"),
            envVar("REVERA_YOTO_LINK_URL"),
            bundledYotoLink,
        )
        val runtimeRequired = parseBoolean(sysProp("revera.key.required"))
            ?: parseBoolean(envVar("REVERA_KEY_REQUIRED"))
            ?: runtimeServerUrl.isNotBlank()

        return DesktopAccessKeyConfig(
            serverUrl = runtimeServerUrl,
            publicKeyB64 = runtimePublicKey,
            yotoLinkUrl = runtimeYotoLink,
            required = runtimeRequired,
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
