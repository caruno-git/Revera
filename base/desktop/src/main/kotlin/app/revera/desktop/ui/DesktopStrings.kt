/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import java.io.InputStreamReader
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * All languages supported by Revera Desktop, mirroring mobile Revera's `AppLanguage.AVAILABLE` 1:1.
 */
object DesktopAppLanguage {
    const val SYSTEM: String = "system"

    val SUPPORTED_TAGS: List<String> = listOf(
        "af", "am", "ar", "az", "bg", "bn", "bs", "ca", "cs", "da", "de", "el", "en", "en-GB", "es", "es-AR", "es-MX",
        "et", "eu", "fa", "fi", "fr", "fr-CA", "fy", "gl", "gu", "he", "hi", "hr", "hu", "id", "is", "it", "ja", "kn", "ko",
        "lt", "lv", "mk", "ml", "mr", "ms", "nb", "ne", "nl", "or", "pa", "pl", "pt", "pt-BR", "pt-PT", "ro", "ru", "sk", "sl",
        "sr", "sv", "sw", "ta", "te", "th", "tl", "tr", "uk", "ur", "vi", "zh", "zh-HK", "zh-TW", "zu",
    )

    private val canonicalByLower: Map<String, String> =
        SUPPORTED_TAGS.associateBy { it.lowercase(Locale.ROOT) }
    private val nativeNameCache = ConcurrentHashMap<String, String>()
    private val englishNameCache = ConcurrentHashMap<String, String>()

    val AVAILABLE: List<String> = listOf(SYSTEM) + SUPPORTED_TAGS.sortedBy { nativeName(it).lowercase(Locale.ROOT) }

    fun nativeName(tag: String): String = cachedDisplayName(tag, nativeNameCache) { locale ->
        locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
    }

    fun englishName(tag: String): String = cachedDisplayName(tag, englishNameCache) { locale ->
        locale.getDisplayName(Locale.ENGLISH).replaceFirstChar { it.titlecase(Locale.ENGLISH) }
    }

    private fun cachedDisplayName(tag: String, cache: ConcurrentHashMap<String, String>, build: (Locale) -> String): String {
        cache[tag]?.let { return it }
        val value = build(Locale.forLanguageTag(tag))
        if (tag.lowercase(Locale.ROOT) in canonicalByLower) cache[tag] = value
        return value
    }

    fun normalizeSetting(raw: String?): String {
        val trimmed = raw?.trim()?.replace('_', '-').orEmpty()
        if (trimmed.isEmpty() || trimmed.equals(SYSTEM, ignoreCase = true)) return SYSTEM
        return matchSupportedTag(trimmed) ?: SYSTEM
    }

    fun resolveLocaleTag(languageSetting: String?, systemLocale: Locale = Locale.getDefault()): String {
        val normalized = normalizeSetting(languageSetting)
        if (normalized != SYSTEM) return normalized
        return matchSystemLocale(systemLocale)
    }

    fun matchSystemLocale(systemLocale: Locale): String {
        val rawLang = systemLocale.language.lowercase(Locale.ROOT)
        val lang = canonicalBaseLanguage(rawLang)
        val country = systemLocale.country.uppercase(Locale.ROOT)
        val script = systemLocale.script
        if (country.isNotEmpty()) {
            canonicalByLower["$lang-$country".lowercase(Locale.ROOT)]?.let { return it }
        }
        if (lang == "zh" && script.equals("Hant", ignoreCase = true)) {
            return "zh-TW"
        }
        return canonicalByLower[lang] ?: "en"
    }

    private fun matchSupportedTag(tag: String): String? {
        canonicalByLower[tag.lowercase(Locale.ROOT)]?.let { return it }
        val parts = tag.split('-')
        val lang = canonicalBaseLanguage(parts.firstOrNull().orEmpty().lowercase(Locale.ROOT))
        val second = parts.getOrNull(1).orEmpty()
        if (second.isNotEmpty()) {
            canonicalByLower["$lang-$second".lowercase(Locale.ROOT)]?.let { return it }
            if (lang == "zh" && second.equals("Hant", ignoreCase = true)) return "zh-TW"
        }
        return canonicalByLower[lang]
    }

    private fun canonicalBaseLanguage(lang: String): String = when (lang) {
        "in" -> "id"
        "iw" -> "he"
        "no" -> "nb"
        "fil" -> "tl"
        else -> lang
    }
}

@Immutable
class ReveraStrings internal constructor(
    val languageCode: String,
    val locale: Locale,
    private val values: Map<String, String>,
    private val fallback: Map<String, String>,
) {
    val isRussian: Boolean = languageCode == "ru"
    private val mediumDateFormatter: DateTimeFormatter =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
    private val yearMonthFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern(
        if (languageCode.substringBefore('-').lowercase(Locale.ROOT) in STANDALONE_MONTH_LANGUAGES) "LLLL yyyy" else "MMM yyyy",
        locale,
    )

    fun t(key: String, default: String = key): String = values[key] ?: fallback[key] ?: default

    fun tf(key: String, vararg args: Any?): String {
        var result = t(key)
        args.forEachIndexed { index, arg -> result = result.replace("{$index}", arg?.toString().orEmpty()) }
        return result
    }

    fun formatReleaseDate(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val datePart = trimmed.substringBefore('T').trim()
        if (datePart.length == 4 && datePart.all(Char::isDigit)) return datePart
        runCatching { LocalDate.parse(datePart) }.getOrNull()?.let { return mediumDateFormatter.format(it) }
        YEAR_MONTH_REGEX.matchEntire(datePart)?.let { match ->
            val year = match.groupValues[1].toIntOrNull()
            val month = match.groupValues[2].toIntOrNull()
            if (year != null && month != null && month in 1..12) {
                return yearMonthFormatter.format(LocalDate.of(year, month, 1))
            }
        }
        return datePart
    }

    fun formatAddedAt(raw: String?, today: LocalDate = LocalDate.now()): String {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return ""
        val parsed = runCatching { Instant.parse(trimmed).atZone(ZoneId.systemDefault()).toLocalDate() }.getOrNull()
            ?: runCatching { LocalDate.parse(trimmed.substringBefore('T').trim()) }.getOrNull()
            ?: return trimmed.substringBefore('T').trim()
        val daysAgo = ChronoUnit.DAYS.between(parsed, today)
        return when {
            daysAgo == 0L -> t("date.today")
            daysAgo == 1L -> t("date.yesterday")
            daysAgo in 2L..6L -> tf("date.days_ago", daysAgo)
            else -> mediumDateFormatter.format(parsed)
        }
    }

    fun formatGroupedNumber(value: Long): String =
        NumberFormat.getIntegerInstance(locale).format(value.coerceAtLeast(0L))

    companion object {
        private val YEAR_MONTH_REGEX = Regex("""^(\d{4})-(\d{2})$""")
        private val STANDALONE_MONTH_LANGUAGES = setOf("ru", "uk", "pl", "cs", "sk", "hr", "sr", "bs", "bg", "mk", "sl")
    }
}

object DesktopStringsLoader {
    private val loadedMaps = ConcurrentHashMap<String, Map<String, String>>()
    private val resolvedCache = ConcurrentHashMap<String, ReveraStrings>()

    private val englishMap: Map<String, String>
        get() = mapFor("en")

    fun supportedCodes(): List<String> = DesktopAppLanguage.SUPPORTED_TAGS

    fun resolve(languageSetting: String?, systemLocale: Locale = Locale.getDefault()): ReveraStrings {
        val effectiveCode = DesktopAppLanguage.resolveLocaleTag(languageSetting, systemLocale)
        return resolvedCache.computeIfAbsent(effectiveCode) { code ->
            val values = mapFor(code)
            ReveraStrings(
                languageCode = code,
                locale = localeForTag(code),
                values = values,
                fallback = englishMap,
            )
        }
    }

    fun englishKeys(): Set<String> = mapFor("en").keys

    fun russianKeys(): Set<String> = mapFor("ru").keys

    fun keysFor(code: String): Set<String> = mapFor(code).keys

    private fun mapFor(code: String): Map<String, String> =
        loadedMaps.computeIfAbsent(code) { tag -> loadProperties("i18n/strings_$tag.properties") }

    private fun localeForTag(code: String): Locale = when (code) {
        "en" -> Locale.ENGLISH
        "ru" -> Locale.forLanguageTag("ru-RU")
        else -> Locale.forLanguageTag(code)
    }

    private fun loadProperties(resourcePath: String): Map<String, String> {
        val loader = Thread.currentThread().contextClassLoader ?: DesktopStringsLoader::class.java.classLoader
        val stream = loader?.getResourceAsStream(resourcePath) ?: return emptyMap()
        val props = Properties()
        stream.use { input ->
            InputStreamReader(input, Charsets.UTF_8).use { reader ->
                props.load(reader)
            }
        }
        val out = LinkedHashMap<String, String>(props.size)
        for (name in props.stringPropertyNames()) {
            out[name] = props.getProperty(name)
        }
        return out
    }
}

val LocalReveraStrings = staticCompositionLocalOf { DesktopStringsLoader.resolve("en") }
