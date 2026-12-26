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

enum class DesktopLanguageOption(val code: String) {
    SYSTEM("system"),
    ENGLISH("en"),
    RUSSIAN("ru");

    companion object {
        fun fromCode(code: String?): DesktopLanguageOption =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: SYSTEM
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

    fun t(key: String, default: String = key): String =
        values[key] ?: fallback[key] ?: default

    fun tf(key: String, vararg args: Any?): String {
        var result = t(key)
        args.forEachIndexed { index, arg ->
            result = result.replace("{$index}", arg?.toString().orEmpty())
        }
        return result
    }

    fun formatReleaseDate(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val datePart = trimmed.substringBefore('T').trim()
        if (datePart.length == 4 && datePart.all(Char::isDigit)) {
            return datePart
        }
        val parsed = runCatching { LocalDate.parse(datePart) }.getOrNull()
        if (parsed != null) {
            val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
            return formatter.format(parsed)
        }
        val yearMonthMatch = YEAR_MONTH_REGEX.matchEntire(datePart)
        if (yearMonthMatch != null) {
            val year = yearMonthMatch.groupValues[1].toIntOrNull()
            val month = yearMonthMatch.groupValues[2].toIntOrNull()
            if (year != null && month != null && month in 1..12) {
                val monthDate = LocalDate.of(year, month, 1)
                val pattern = if (isRussian) "LLLL yyyy" else "MMM yyyy"
                return DateTimeFormatter.ofPattern(pattern, locale).format(monthDate)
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
            else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(parsed)
        }
    }

    fun formatGroupedNumber(value: Long): String =
        NumberFormat.getIntegerInstance(locale).format(value.coerceAtLeast(0L))

    companion object {
        private val YEAR_MONTH_REGEX = Regex("""^(\d{4})-(\d{2})$""")
    }
}

object DesktopStringsLoader {
    private val englishMap: Map<String, String> by lazy { loadProperties("i18n/strings_en.properties") }
    private val russianMap: Map<String, String> by lazy { loadProperties("i18n/strings_ru.properties") }

    private val englishStrings: ReveraStrings by lazy {
        ReveraStrings(
            languageCode = "en",
            locale = Locale.ENGLISH,
            values = englishMap,
            fallback = englishMap,
        )
    }

    private val russianStrings: ReveraStrings by lazy {
        ReveraStrings(
            languageCode = "ru",
            locale = Locale.forLanguageTag("ru-RU"),
            values = russianMap,
            fallback = englishMap,
        )
    }

    fun resolve(languageSetting: String?, systemLocale: Locale = Locale.getDefault()): ReveraStrings {
        val effectiveCode = when (DesktopLanguageOption.fromCode(languageSetting)) {
            DesktopLanguageOption.ENGLISH -> "en"
            DesktopLanguageOption.RUSSIAN -> "ru"
            DesktopLanguageOption.SYSTEM -> if (systemLocale.language.equals("ru", ignoreCase = true)) "ru" else "en"
        }
        return if (effectiveCode == "ru") russianStrings else englishStrings
    }

    fun englishKeys(): Set<String> = englishMap.keys

    fun russianKeys(): Set<String> = russianMap.keys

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
