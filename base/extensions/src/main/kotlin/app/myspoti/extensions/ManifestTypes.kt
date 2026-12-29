package app.myspoti.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonElement

/** One language of [Manifest.translations]: each text left out keeps the manifest's own. */
@Serializable
data class Translation(
    val name: String? = null,
    val description: String? = null,
    val changelog: String? = null,
    val welcome: Welcome? = null,
    /** Action name → its reason, shown before install. */
    val actions: Map<String, String> = emptyMap(),
    /** Setting key → its texts. */
    val settings: Map<String, SettingText> = emptyMap(),
)

/** A setting's texts in one language: [options] are the labels of the choice's options, in their order. */
@Serializable
data class SettingText(val label: String? = null, val description: String? = null, val options: List<String> = emptyList())

/**
 * `welcome`: a few words after the first install, for what the extension does ([message]) and the
 * little the user still has to do ([steps], in order: "Pair your account in Settings → Extensions").
 */
@Serializable
data class Welcome(val message: String = "", val steps: List<String> = emptyList())

/** `media`: where audio, downloads and block images may come from, besides the `network` hosts. */
@Serializable
data class Media(val hosts: List<String> = emptyList())

@Serializable
data class PermissionRequest(
    /** A [Permission] key, or a [Hook] key to give the reason for a takeover. */
    val name: String,
    /** network only: the hosts it may call. */
    val hosts: List<String> = emptyList(),
    /** Why the extension needs it, in the author's words: shown to the user for sensitive rights. */
    val why: String = "",
)

@Serializable
data class Setting(
    val key: String,
    /**
     * text, secret (a password field, never logged), toggle, number, choice, or button: no value,
     * a button that sends the `setting` event with `pressed` (pair again, clear a cache…).
     */
    val type: String = "text",
    val label: String,
    val description: String = "",
    val default: JsonElement? = null,
    /** choice only. */
    val options: List<String> = emptyList(),
    /**
     * `playback` or `downloads`: also shown in that section of the app's Settings, under the
     * extension's name, while it is the first source there ([SettingSection]). Absent: its page only.
     * Any other value: its page only too (`myspoti-ext check` warns).
     */
    val section: String? = null,
    /** `quality` (a choice): the extension's quality, shown in the place of the app's own. Any other value is ignored. */
    val role: String? = null,
    /** One value on Wi-Fi and one on mobile data (choice, toggle, number, text); `get` gives the current network's. */
    val perNetwork: Boolean = false,
    /** The labels of [options] in the language shown ([Manifest.localized]); empty: the options themselves. */
    @Transient val optionLabels: List<String> = emptyList(),
) {
    /** What the user sees for option [value] of a choice. */
    fun optionLabel(value: String): String = optionLabels.getOrNull(options.indexOf(value))?.takeIf { it.isNotBlank() } ?: value

    /** The section of Settings it is also shown in, or null (none, or one this Myspoti does not know). */
    val sectionOf: SettingSection? get() = SettingSection.of(section)

    /** It is the extension's quality for its section: `role: quality` on a choice. */
    val isQuality: Boolean get() = role == ROLE_QUALITY && type == "choice" && sectionOf != null

    /** It has a Wi-Fi and a mobile data value: `perNetwork` on a type that has a value to split. */
    val splitsByNetwork: Boolean get() = perNetwork && type in NETWORK_TYPES

    /**
     * The value `myspoti.settings.get` reads, as JSON text: on mobile data ([metered]) the mobile
     * value of a [splitsByNetwork] setting, else (and while it has none) the Wi-Fi one, which is
     * the one any setting has; else [default]. As the app's own streaming quality: mobile data
     * follows Wi-Fi until it is set.
     */
    fun value(stored: (String) -> String?, metered: Boolean): String? =
        (if (metered && splitsByNetwork) stored(cellKey(key)) else null) ?: stored(key) ?: default?.toString()

    companion object {
        val TYPES = listOf("text", "secret", "toggle", "number", "choice", "button")
        const val ROLE_QUALITY = "quality"
        val ROLES = listOf(ROLE_QUALITY)
        /** The types `perNetwork` splits: a secret or a button has no value per network. */
        val NETWORK_TYPES = listOf("choice", "toggle", "number", "text")
        /** Suffix of the stored mobile data value; never in a declared key (letters, digits, _). */
        private const val CELL = "@cell"

        /** Where the mobile data value of [key] is kept, next to its Wi-Fi value (kept under [key]). */
        fun cellKey(key: String) = key + CELL

        /** The declared key a stored key belongs to ([cellKey] undone). */
        fun baseKey(stored: String) = stored.removeSuffix(CELL)
    }
}

/** `section` of a setting: the section of the app's Settings it is also shown in, and the source order that decides. */
enum class SettingSection(val key: String, val action: Action) {
    /** Settings → Playback, while the extension is the first source of the audio order (above Spotify). */
    PLAYBACK("playback", Action.AUDIO_SOURCE),
    /** Settings → Downloads, while it is the first extension of the download order. */
    DOWNLOADS("downloads", Action.DOWNLOAD_SOURCE);

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key }
    }
}

/**
 * One line of the install prompt and the detail pages: an [Action] (or `network.any`), its level,
 * the author's reason and, for network, the hosts.
 */
data class Ask(val key: String, val level: Level, val why: String = "", val hosts: List<String> = emptyList(), val action: Action? = Action.of(key)) {
    val critical: Boolean get() = level == Level.CRITICAL
}

/**
 * A point where the app calls the script: `myspoti.provide(key, fn)`. Each is unlocked by one
 * [action] (null for `tap`: unlocked by any action whose answer is drawn as blocks).
 */
enum class Hook(val key: String, val action: Action?) {
    /** Lyrics for a song, asked along the app's own sources. */
    LYRICS("lyrics", Action.LYRICS_PROVIDE),
    /** Romanizations of the lines of a song's lyrics written in another script than Latin ([Romanize]). */
    LYRICS_ROMANIZE("lyrics-romanize", Action.LYRICS_ROMANIZE),
    /** Where a song's audio comes from; it then plays in Myspoti's own player, like a download. */
    AUDIO_SOURCE("audio-source", Action.AUDIO_SOURCE),
    /** The files a song can be downloaded from: the app downloads, checks, encrypts and keeps them. */
    DOWNLOAD_SOURCE("download-source", Action.DOWNLOAD_SOURCE),
    /** Blocks under a song's credits. */
    TRACK_INFO("trackinfo", Action.TRACKINFO_PROVIDE),
    /** A logo for a page heading, or the artist header image. */
    ARTWORK("artwork", Action.ARTWORK_PROVIDE),
    /** Sections at the end of Home. */
    HOME("home", Action.HOME_SECTIONS),
    /** Blocks under the search results. */
    SEARCH("search", Action.SEARCH_PROVIDE),
    /** Entries at the end of the ⋯ menus of songs, albums, playlists and artists. */
    MENU("menu", Action.MENU_ITEMS),
    /** Buttons under the player's own controls. */
    PLAYER("player", Action.PLAYER_BUTTONS),
    /** Its web page: `{ title, html }`. */
    PAGE("page", Action.WEBVIEW_PAGE),
    /** A message its web page posted; the answer is posted back to the page. */
    MESSAGE("message", Action.WEBVIEW_PAGE),
    /** A block with an `action` was tapped: `{ action, surface, context }`. */
    TAP("tap", null),
    /** Whether its source answers now: `{ live, detail? }` ([ExtensionStatus]). Any extension may provide it. */
    STATUS("status", null),
    /** A built-in music provider request handled by the extension. */
    PROVIDER_CALL("provider-call", Action.PROVIDER_API);

    /** Whether this hook's answer is drawn as blocks (suspended while a protected surface shows). */
    val drawn: Boolean get() = action in Action.BLOCKS || action == Action.WEBVIEW_PAGE || this == ARTWORK || this == TAP

    /** Provided without an action of its own: `status`. */
    val free: Boolean get() = this == STATUS

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key }

        /** The three hooks old manifests could list in `provides`. */
        val LEGACY_KEYS = listOf(LYRICS.key, AUDIO_SOURCE.key, DOWNLOAD_SOURCE.key)

        fun ofLegacy(key: String) = if (key in LEGACY_KEYS) of(key) else null
    }
}
