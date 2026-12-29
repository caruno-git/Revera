package app.myspoti.extensions

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

/** The version of the extension API this build of Myspoti speaks. An extension asks for one. */
const val API_VERSION = 1

internal val ExtJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }

/**
 * `manifest.json`, at the root of an extension's package: who made it and what it does in the
 * app ([actions], from the app's closed catalogue). Everything the user is asked before
 * installing comes from here, and the sandbox enforces exactly this, nothing more.
 */
@Serializable
data class Manifest(
    /** Reverse-domain, lower case: `io.github.someone.lyrics`. Never changes between versions. */
    val id: String,
    val name: String,
    /** Shown to people: "1.2.0". */
    val version: String,
    /** Compared between versions: higher is newer. */
    val versionCode: Int = 1,
    val apiVersion: Int = API_VERSION,
    val author: String,
    val description: String = "",
    val homepage: String? = null,
    /** The script that runs: one file, in the package. */
    val main: String = "main.js",
    /**
     * What the extension does, from the app's catalogue ([Action]), each with its reason:
     * `[{ "name": "lyrics.provide", "why": "Synced lyrics from LRCLIB" }, { "name": "network", "hosts": ["lrclib.net"], "why": "…" }]`.
     */
    val actions: List<ActionRequest> = emptyList(),
    /**
     * `media`: the hosts its audio and download addresses (and block images) may point at, apart
     * from its `network` hosts: `{ "hosts": ["*.audio.example.com"] }`. Shown in the install prompt.
     * Absent (an older extension): audio and download addresses may name any public host, as before.
     */
    val media: Media? = null,
    /** Old format (before [actions]): the hooks it takes over. Still read, mapped to actions. */
    val provides: List<String> = emptyList(),
    /** Old format: what it reaches. Still read, mapped to actions. */
    val permissions: List<PermissionRequest> = emptyList(),
    /** Options the user sets on the extension's page, read with `myspoti.settings.get(key)`. */
    val settings: List<Setting> = emptyList(),
    /**
     * A PNG at the root of the package shown as the extension's icon (square, 256 px or less).
     * Absent: `icon.png` when the package has one, else a tinted letter.
     */
    val icon: String? = null,
    /** A [Category] key, to file it in the store; checked against [actions], else "other" ([Category.of]). */
    val category: String? = null,
    /** Words the store's search also finds: 8 at most, lower case. */
    val tags: List<String> = emptyList(),
    /**
     * The oldest Myspoti it works on ("2.0.2", compared as [AppVersion]); an older app shows
     * "Requires Myspoti 2.0.2 or newer" and does not install it.
     */
    val minAppVersion: String? = null,
    /** What changed in this version, in a few lines: shown on the store page and before an update. */
    val changelog: String = "",
    /** What the extension does and what is left to do, shown once right after it is first installed. */
    val welcome: Welcome? = null,
    /** Extensions (ids) this one takes the place of: installing it offers to turn them off. */
    val replaces: List<String> = emptyList(),
    /** Extensions (ids) that must not run with this one: the user is asked which to keep. */
    val conflictsWith: List<String> = emptyList(),
    /**
     * `ui`: the look it gives the app ([UiStyle]), applied with the `ui.style` action. Ignored
     * without it (and by an older Myspoti).
     */
    val ui: UiStyle? = null,
    /**
     * `provider`: declares this extension as a full music-service provider (isolated WebView session,
     * sign-in dialog, authenticated HTTP requests, home/search/library/catalog/playback).
     */
    val provider: ProviderSpec? = null,
    /**
     * The texts shown to people in other languages, by BCP 47 tag (`"fr"`, `"pt-BR"`): any of
     * `name`, `description`, `changelog`, `welcome`, an action's reason (`actions`: name → why) and
     * a setting's `label`, `description` and `options` (`settings`: key → texts; the options' labels,
     * the values stay the manifest's). Missing ones fall back to the manifest's own ([localized]).
     */
    val translations: Map<String, Translation> = emptyMap(),
    /** The manifest as written, when this one is [localized] (texts swapped for one language). */
    @Transient private val written: Manifest? = null,
    /** The language this one is [localized] in, or null: the manifest's own texts. */
    @Transient val shownIn: String? = null,
) {
    /** True for a manifest written before actions (`provides` and `permissions`): still loaded, mapped to actions. */
    val isLegacy: Boolean get() = actions.isEmpty() && (provides.isNotEmpty() || permissions.isNotEmpty())

    /**
     * The actions this extension asks, in the manifest's order. An old manifest's hooks and
     * permissions are mapped ([Action.LEGACY]), its reasons kept (cut to 80 characters); storage,
     * which every old extension had, is added, and the settings page when it has settings.
     */
    fun declared(): List<ActionRequest> {
        if (!isLegacy) return actions
        val out = LinkedHashMap<String, ActionRequest>()
        fun put(a: Action, why: String, hosts: List<String> = emptyList()) {
            val before = out[a.key]
            out[a.key] = ActionRequest(a.key, (before?.why?.ifBlank { null } ?: why).take(Action.WHY_MAX), (before?.hosts.orEmpty() + hosts).distinct())
        }
        provides.forEach { h -> Action.LEGACY[h]?.forEach { put(it, why(h)) } }
        permissions.forEach { p ->
            Action.LEGACY[p.name]?.takeIf { Hook.ofLegacy(p.name) == null }
                ?.forEach { put(it, p.why, if (it == Action.NETWORK) p.hosts else emptyList()) }
        }
        if (settings.isNotEmpty()) put(Action.SETTINGS_PAGE, "")
        put(Action.STORAGE, "")
        return out.values.toList()
    }

    /** The [Action]s declared that this Myspoti knows. */
    fun actionSet(): Set<Action> = declared().mapNotNull { Action.of(it.name) }.toSet()

    fun declares(a: Action): Boolean = declared().any { it.name == a.key }

    /**
     * The writes `spotify.raw` lists, as the grants they become at install ([RawRequest.offer]):
     * the same kind of request on another song or playlist is covered, nothing else.
     */
    fun declaredWrites(): List<RawGrant> = declared().firstOrNull { it.name == Action.SPOTIFY_RAW.key }?.writes.orEmpty()
        .mapNotNull { w -> runCatching { w.trim().split(Regex("\\s+"), 2).let { (m, u) -> RawRequest.offer(RawRequest.check(m, u), u) } }.getOrNull() }
        .distinct()

    /** The hosts `media` lists, or null when the manifest has no `media` (an older one: see [media]). */
    fun mediaHosts(): List<String>? = media?.hosts

    /** The hosts `network` lists. */
    fun hosts(): List<String> = declared().firstOrNull { it.name == Action.NETWORK.key }?.hosts.orEmpty()

    /** What the user is asked to accept, in the manifest's order; network to any host is `network.any`, critical. */
    fun asks(): List<Ask> = declared().mapNotNull { r ->
        val a = Action.of(r.name) ?: return@mapNotNull null
        if (a == Action.NETWORK && r.hosts.any { it == "*" }) {
            Ask(Action.NETWORK_ANY, Level.CRITICAL, r.why, r.hosts, a)
        } else {
            val extraHosts = (if (a == Action.AUDIO_SOURCE || a == Action.DOWNLOAD_SOURCE) media?.hosts.orEmpty() else emptyList()) +
                (if (a == Action.SPOTIFY_RAW) declaredWrites().map { it.toString() } else emptyList())
            Ask(a.key, a.level, r.why, r.hosts + extraHosts, a)
        }
    }

    /**
     * This manifest with the texts people see in [tag] (the app's language) where [translations]
     * has them: `"pt-BR"` takes `pt-BR`, then `pt`, then another `pt-…`. Ids, actions, hosts and
     * setting values never change; an action's reason stays the written one for what was accepted
     * ([asks]) and is shown through [whyShown]. Calling it again on the result starts from the
     * written texts, so a language change needs only a new call.
     */
    fun localized(tag: String): Manifest {
        val base = written ?: this
        val t = base.translationFor(tag) ?: return if (written == null) this else base
        return base.copy(
            name = t.name?.takeIf { it.isNotBlank() } ?: base.name,
            description = t.description ?: base.description,
            changelog = t.changelog ?: base.changelog,
            welcome = t.welcome ?: base.welcome,
            settings = base.settings.map { s ->
                val st = t.settings[s.key] ?: return@map s
                s.copy(
                    label = st.label?.takeIf { it.isNotBlank() } ?: s.label,
                    description = st.description ?: s.description,
                    optionLabels = st.options.takeIf { it.size == s.options.size }.orEmpty(),
                )
            },
            written = base,
            shownIn = tag,
        )
    }

    /** The reason for action [r] shown to people: its translation in [shownIn], else the written one. */
    fun whyShown(r: ActionRequest): String =
        shownIn?.let { (written ?: this).translationFor(it) }?.actions?.get(r.name)?.takeIf { it.isNotBlank() } ?: r.why

    private fun translationFor(tag: String): Translation? {
        if (translations.isEmpty() || tag.isBlank()) return null
        val byTag = translations.entries.associate { it.key.lowercase() to it.value }
        val wanted = tag.lowercase().replace('_', '-')
        val lang = wanted.substringBefore('-')
        return byTag[wanted] ?: byTag[lang] ?: byTag.entries.firstOrNull { it.key.substringBefore('-') == lang }?.value
    }

    /** [asks] with each reason as shown to people ([whyShown]): for screens, never to weigh what was accepted. */
    fun asksShown(): List<Ask> {
        val byName = declared().associateBy { it.name }
        return asks().map { a -> byName[a.action?.key ?: a.key]?.let { a.copy(why = whyShown(it)) } ?: a }
    }

    /** True when the user is shown the warning and has to tick that they accept the risk. */
    fun isCritical(): Boolean = asks().any { it.level == Level.CRITICAL }

    /** The justification the author gives for an old hook, written as a permission named after it. */
    private fun why(key: String) = permissions.firstOrNull { it.name == key }?.why.orEmpty()

    /** Every reason this manifest cannot be installed, for the author (empty: it can). */
    fun problems(): List<String> = ExtManifestValidator.problems(this)

    /** Its settings shown in [section] of the app's Settings, in the manifest's order. */
    fun settingsIn(section: SettingSection): List<Setting> = settings.filter { it.sectionOf == section }

    /** Its quality for [section] (`role: quality`), the first if it lists more (the check refuses that). */
    fun qualitySetting(section: SettingSection): Setting? = settingsIn(section).firstOrNull { it.isQuality }

    /**
     * The keys of its per-network settings whose value differs between Wi-Fi and mobile data:
     * the ones a network change changes, for the `setting` event `{ key, network: true }`.
     */
    fun networkKeys(stored: (String) -> String?): List<String> =
        settings.filter { it.splitsByNetwork && it.value(stored, false) != it.value(stored, true) }.map { it.key }

    /**
     * What is wrong with the settings' `section`, `role` and `perNetwork`, for `myspoti-ext check`.
     * Never a reason to refuse the package: the app shows such a setting on its page only, as one value.
     */
    fun settingFieldProblems(): List<String> = ExtManifestValidator.settingFieldProblems(this)

    /** Values of `section` and `role` this Myspoti does not know, and a section the extension can never lead: told, not refused. */
    fun settingFieldWarnings(): List<String> = ExtManifestValidator.settingFieldWarnings(this)

    /** What is left aside in `ui`, or `ui` without the `ui.style` action, for `myspoti-ext check`: never a reason to refuse. */
    fun uiWarnings(): List<String> = when {
        ui == null -> emptyList()
        !declares(Action.UI_STYLE) -> listOf("ui: ignored without the ui.style action")
        else -> ui.warnings()
    }

    /** The look it gives the app, when it asks for it (`ui.style` and `ui`). */
    fun look(): UiStyle? = ui?.takeIf { declares(Action.UI_STYLE) }

    /** Where the store files it: the declared category if its actions fit it, else [Category.OTHER]. */
    fun category(): Category = Category.of(category, actionSet())

    /**
     * Why the declared category is not the one it is filed under, for the author (null: it is).
     * Not a reason to refuse the package: it is filed under "other".
     */
    fun categoryWarning(): String? = ExtManifestValidator.categoryWarning(this)

    companion object {
        fun parse(text: String): Manifest = ExtJson.decodeFromString(serializer(), text)
    }
}
