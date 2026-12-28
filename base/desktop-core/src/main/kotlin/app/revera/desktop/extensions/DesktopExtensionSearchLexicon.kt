/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import java.text.Normalizer
import java.util.Locale

/**
 * Normalization, tokenization, keyboard-layout recovery, Cyrillic transliteration,
 * bilingual EN/RU domain aliases, and bounded edit distance helpers for [DesktopExtensionSearch].
 */
internal object DesktopExtensionSearchLexicon {

    private val COMBINING_MARKS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val SEPARATORS = Regex("[^\\p{L}\\p{Nd}]+")
    private val NON_ALNUM = Regex("[^\\p{L}\\p{Nd}]")
    private val CAMEL_BOUNDARY = Regex("(?<=[\\p{Ll}\\p{Nd}])(?=\\p{Lu})|(?<=\\p{Lu})(?=\\p{Lu}\\p{Ll})")

    fun normalize(raw: String): String {
        if (raw.isBlank()) return ""
        val folded = raw.replace('\u0451', '\u0435').replace('\u0401', '\u0415')
        val decomposed = Normalizer.normalize(folded, Normalizer.Form.NFD)
        val noDiacritics = COMBINING_MARKS.replace(decomposed, "")
        return SEPARATORS.replace(noDiacritics.lowercase(Locale.ROOT), " ").trim()
    }

    fun compactAlnum(raw: String): String {
        if (raw.isBlank()) return ""
        val folded = raw.replace('\u0451', '\u0435').replace('\u0401', '\u0415')
        val decomposed = Normalizer.normalize(folded, Normalizer.Form.NFD)
        val noDiacritics = COMBINING_MARKS.replace(decomposed, "")
        return NON_ALNUM.replace(noDiacritics.lowercase(Locale.ROOT), "")
    }

    fun tokenize(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val withCamelSpaces = CAMEL_BOUNDARY.replace(raw, " ")
        val baseParts = normalize(raw).split(' ').filter { it.isNotEmpty() }
        val splitParts = normalize(withCamelSpaces).split(' ').filter { it.isNotEmpty() }
        if (baseParts == splitParts) return baseParts
        val merged = LinkedHashSet<String>(baseParts.size + splitParts.size)
        merged.addAll(baseParts)
        merged.addAll(splitParts)
        return merged.toList()
    }

    fun containsCyrillic(text: String): Boolean =
        text.any { it in '\u0400'..'\u04FF' }

    fun ruToEnKeyboard(text: String): String = buildString(text.length) {
        for (ch in text.lowercase(Locale.ROOT)) {
            append(RU_TO_EN_LAYOUT[ch] ?: ch)
        }
    }

    fun transliterateCyrillic(text: String): String = buildString(text.length * 2) {
        for (ch in text.lowercase(Locale.ROOT)) {
            append(CYRILLIC_TO_LATIN[ch] ?: ch.toString())
        }
    }

    fun aliasesFor(token: String): List<String> = ALIAS_MAP[token].orEmpty()

    fun remoteAbbrev(token: String): String? = REMOTE_ABBREV[token]

    fun isKnownLatinWord(word: String): Boolean = word in LATIN_KNOWN_WORDS

    fun buildCapabilityKeywords(actions: List<String>, categoryKey: String): List<String> = buildList {
        if ("audio.source" in actions || "provider.api" in actions) {
            addAll(listOf("audio", "source", "stream", "streaming", "music", "playback", "sound"))
        }
        if ("download.source" in actions) {
            addAll(listOf("download", "downloads", "offline", "save"))
        }
        if ("lyrics.provide" in actions || "lyrics.romanize" in actions || categoryKey == "lyrics") {
            addAll(listOf("lyrics", "lyric", "lrc", "synced", "text"))
        }
        if ("lyrics.romanize" in actions) {
            addAll(listOf("romanize", "romanization", "romaji", "translit"))
        }
        if ("home.sections" in actions || "search.provide" in actions || categoryKey == "discovery") {
            addAll(listOf("home", "discovery", "search", "feed", "charts"))
        }
        if ("playback.events" in actions && categoryKey == "stats") {
            addAll(listOf("stats", "scrobble", "history"))
        }
        if ("ui.style" in actions || "artwork.provide" in actions || categoryKey == "look") {
            addAll(listOf("look", "theme", "style", "ui", "artwork"))
        }
    }

    fun damerauLevenshtein(a: String, b: String, maxDistance: Int): Int {
        val n = a.length
        val m = b.length
        if (kotlin.math.abs(n - m) > maxDistance) return maxDistance + 1
        if (n == 0) return m
        if (m == 0) return n
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) dp[i][0] = i
        for (j in 0..m) dp[0][j] = j
        for (i in 1..n) {
            var rowMin = maxDistance + 1
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost,
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = minOf(value, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = value
                if (value < rowMin) rowMin = value
            }
            if (rowMin > maxDistance) return maxDistance + 1
        }
        return dp[n][m]
    }

    private val REMOTE_ABBREV: Map<String, String> = mapOf(
        "yt" to "youtube",
        "ytm" to "youtube music",
        "ytmusic" to "youtube music",
        "sc" to "soundcloud",
        "lfm" to "lastfm",
        "dl" to "download",
        "lrc" to "lyrics",
        "hires" to "hi-res",
    )

    private val LATIN_KNOWN_WORDS: Set<String> = setOf(
        "soundcloud", "youtube", "ytmusic", "qobuz", "flac", "lossless", "hires", "lyrics",
        "lrclib", "genius", "netease", "spotify", "lastfm", "scrobble", "tidal", "deezer",
        "jiosaavn", "melzo", "nullbeat", "eclipse", "stream", "audio", "download", "romanizer",
        "fresh", "home", "never", "play", "culture", "dj", "mode", "yandex", "discord", "vk",
    )

    private val RU_TO_EN_LAYOUT: Map<Char, Char> = mapOf(
        '\u0439' to 'q', '\u0446' to 'w', '\u0443' to 'e', '\u043A' to 'r', '\u0435' to 't',
        '\u043D' to 'y', '\u0433' to 'u', '\u0448' to 'i', '\u0449' to 'o', '\u0437' to 'p',
        '\u0444' to 'a', '\u044B' to 's', '\u0432' to 'd', '\u0430' to 'f', '\u043F' to 'g',
        '\u0440' to 'h', '\u043E' to 'j', '\u043B' to 'k', '\u0434' to 'l',
        '\u044F' to 'z', '\u0447' to 'x', '\u0441' to 'c', '\u043C' to 'v', '\u0438' to 'b',
        '\u0442' to 'n', '\u044C' to 'm',
    )

    private val CYRILLIC_TO_LATIN: Map<Char, String> = mapOf(
        '\u0430' to "a", '\u0431' to "b", '\u0432' to "v", '\u0433' to "g", '\u0434' to "d",
        '\u0435' to "e", '\u0451' to "e", '\u0436' to "zh", '\u0437' to "z", '\u0438' to "i",
        '\u0439' to "y", '\u043A' to "k", '\u043B' to "l", '\u043C' to "m", '\u043D' to "n",
        '\u043E' to "o", '\u043F' to "p", '\u0440' to "r", '\u0441' to "s", '\u0442' to "t",
        '\u0443' to "u", '\u0444' to "f", '\u0445' to "h", '\u0446' to "ts", '\u0447' to "ch",
        '\u0448' to "sh", '\u0449' to "shch", '\u044A' to "", '\u044B' to "y", '\u044C' to "",
        '\u044D' to "e", '\u044E' to "yu", '\u044F' to "ya",
    )

    private val ALIAS_MAP: Map<String, List<String>> = mapOf(
        "yt" to listOf("youtube", "youtubemusic", "ytmusic"),
        "ytm" to listOf("youtube", "youtubemusic", "ytmusic"),
        "ytmusic" to listOf("youtube", "youtubemusic", "ytmusic"),
        "sc" to listOf("soundcloud"),
        "lfm" to listOf("lastfm", "scrobble", "scrobbling"),
        "scrobble" to listOf("lastfm", "scrobbling"),
        "scrobbler" to listOf("lastfm", "scrobbling"),
        "lrc" to listOf("lyrics", "lrclib", "lrcred"),
        "karaoke" to listOf("lyrics", "synced"),
        "subtitles" to listOf("lyrics"),
        "dl" to listOf("download", "downloads"),
        "offline" to listOf("download", "downloads", "offline"),
        "hires" to listOf("hires", "lossless", "flac"),
        "hd" to listOf("hires", "lossless", "flac"),
        "hq" to listOf("lossless", "flac", "320"),
        "lossless" to listOf("flac", "hires", "lossless"),
        "stream" to listOf("audio", "streaming", "source"),
        "player" to listOf("playback", "audio"),
        "theme" to listOf("ui", "style", "look"),
        // Russian: lyrics / text / words / romanization / translation
        "\u043B\u0438\u0440\u0438\u043A\u0430" to listOf("lyrics", "lrc"),
        "\u043B\u0438\u0440\u0438\u043A\u0438" to listOf("lyrics", "lrc"),
        "\u0442\u0435\u043A\u0441\u0442" to listOf("lyrics", "lrc"),
        "\u0442\u0435\u043A\u0441\u0442\u044B" to listOf("lyrics", "lrc"),
        "\u0442\u0435\u043A\u0441\u0442\u043E\u0432" to listOf("lyrics", "lrc"),
        "\u0441\u043B\u043E\u0432\u0430" to listOf("lyrics"),
        "\u043A\u0430\u0440\u0430\u043E\u043A\u0435" to listOf("lyrics", "synced"),
        "\u0441\u0443\u0431\u0442\u0438\u0442\u0440\u044B" to listOf("lyrics"),
        "\u0440\u043E\u043C\u0430\u043D\u0438\u0437\u0430\u0446\u0438\u044F" to listOf("romanize", "romanization"),
        "\u0442\u0440\u0430\u043D\u0441\u043B\u0438\u0442" to listOf("romanize", "romanization"),
        "\u043F\u0435\u0440\u0435\u0432\u043E\u0434" to listOf("lyrics", "romanize"),
        // Russian: audio / source / sound / quality / lossless / flac
        "\u0430\u0443\u0434\u0438\u043E" to listOf("audio", "source", "streaming"),
        "\u0437\u0432\u0443\u043A" to listOf("audio", "source", "streaming"),
        "\u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A" to listOf("audio", "source", "streaming"),
        "\u0438\u0441\u0442\u043E\u0447\u043D\u0438\u043A\u0438" to listOf("audio", "source", "streaming"),
        "\u043C\u0443\u0437\u044B\u043A\u0430" to listOf("audio", "music", "streaming"),
        "\u0441\u0442\u0440\u0438\u043C" to listOf("stream", "streaming", "audio"),
        "\u0441\u0442\u0440\u0438\u043C\u0438\u043D\u0433" to listOf("stream", "streaming", "audio"),
        "\u043F\u043E\u0442\u043E\u043A" to listOf("stream", "audio"),
        "\u0444\u043B\u0430\u043A" to listOf("flac", "lossless", "hires"),
        "\u043B\u043E\u0441\u043B\u0435\u0441\u0441" to listOf("lossless", "flac", "hires"),
        "\u0445\u0430\u0439\u0440\u0435\u0437" to listOf("hires", "lossless", "flac"),
        "\u043A\u0430\u0447\u0435\u0441\u0442\u0432\u043E" to listOf("lossless", "flac", "hires"),
        // Russian: downloads / offline
        "\u0441\u043A\u0430\u0447\u0430\u0442\u044C" to listOf("download", "downloads"),
        "\u0441\u043A\u0430\u0447\u0438\u0432\u0430\u043D\u0438\u0435" to listOf("download", "downloads"),
        "\u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0430" to listOf("download", "downloads"),
        "\u0437\u0430\u0433\u0440\u0443\u0437\u043A\u0438" to listOf("download", "downloads"),
        "\u043E\u0444\u043B\u0430\u0439\u043D" to listOf("offline", "download"),
        "\u043E\u0444\u0444\u043B\u0430\u0439\u043D" to listOf("offline", "download"),
        // Russian: popular providers & services
        "\u044E\u0442\u0443\u0431" to listOf("youtube", "youtubemusic"),
        "\u044E\u0442\u044C\u044E\u0431" to listOf("youtube", "youtubemusic"),
        "\u044E\u0442\u044E\u0431" to listOf("youtube", "youtubemusic"),
        "\u0441\u0430\u0443\u043D\u0434\u043A\u043B\u0430\u0443\u0434" to listOf("soundcloud"),
        "\u043A\u043E\u0431\u0443\u0437" to listOf("qobuz"),
        "\u0442\u0430\u0439\u0434\u0430\u043B" to listOf("tidal"),
        "\u0442\u0438\u0434\u0430\u043B" to listOf("tidal"),
        "\u043D\u0435\u0442\u0438\u0437" to listOf("netease"),
        "\u0441\u043F\u043E\u0442\u0438\u0444\u0430\u0439" to listOf("spotify"),
        "\u0441\u043F\u043E\u0442\u0438" to listOf("spotify"),
        "\u0434\u0438\u0437\u0435\u0440" to listOf("deezer"),
        "\u0433\u0435\u043D\u0438\u0443\u0441" to listOf("genius"),
        "\u0434\u0436\u0435\u043D\u0438\u0443\u0441" to listOf("genius"),
        "\u044F\u043D\u0434\u0435\u043A\u0441" to listOf("yandex"),
        "\u0432\u043A" to listOf("vk", "vkontakte"),
        "\u0432\u043A\u043E\u043D\u0442\u0430\u043A\u0442\u0435" to listOf("vk", "vkontakte"),
        "\u0434\u0438\u0441\u043A\u043E\u0440\u0434" to listOf("discord", "rpc"),
        "\u043B\u0430\u0441\u0442\u0444\u043C" to listOf("lastfm", "scrobble"),
        "\u0441\u043A\u0440\u043E\u0431\u0431\u043B" to listOf("lastfm", "scrobble", "scrobbling"),
        "\u0441\u043A\u0440\u043E\u0431\u0431\u043B\u0435\u0440" to listOf("lastfm", "scrobble", "scrobbling"),
        "\u0441\u043A\u0440\u043E\u0431\u0431\u043B\u0438\u043D\u0433" to listOf("lastfm", "scrobble", "scrobbling"),
        "\u0441\u0442\u0430\u0442\u0438\u0441\u0442\u0438\u043A\u0430" to listOf("stats", "lastfm"),
        // Russian: discovery / home / dj / radio / skip / builtin / theme
        "\u0433\u043B\u0430\u0432\u043D\u0430\u044F" to listOf("home", "discovery"),
        "\u043D\u043E\u0432\u0438\u043D\u043A\u0438" to listOf("home", "releases", "discovery"),
        "\u0447\u0430\u0440\u0442\u044B" to listOf("charts", "home", "discovery"),
        "\u0440\u0430\u0434\u0438\u043E" to listOf("radio", "home"),
        "\u0434\u0438\u0434\u0436\u0435\u0439" to listOf("dj", "bpm", "mix"),
        "\u043C\u0438\u043A\u0441" to listOf("mix", "automix", "dj"),
        "\u043F\u043E\u0438\u0441\u043A" to listOf("search"),
        "\u043F\u0440\u043E\u043F\u0443\u0441\u043A" to listOf("skip", "block", "never"),
        "\u0431\u043B\u043E\u043A" to listOf("block", "skip", "never"),
        "\u0444\u0438\u043B\u044C\u0442\u0440" to listOf("filter", "block", "skip"),
        "\u0432\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u044B\u0435" to listOf("builtin"),
        "\u0432\u0441\u0442\u0440\u043E\u0435\u043D\u043D\u043E\u0435" to listOf("builtin"),
        "\u0443\u0441\u0442\u0430\u043D\u043E\u0432\u043B\u0435\u043D\u043D\u044B\u0435" to listOf("installed"),
        "\u0442\u0435\u043C\u0430" to listOf("theme", "look", "style"),
        "\u043E\u0444\u043E\u0440\u043C\u043B\u0435\u043D\u0438\u0435" to listOf("theme", "look", "style"),
    )
}
