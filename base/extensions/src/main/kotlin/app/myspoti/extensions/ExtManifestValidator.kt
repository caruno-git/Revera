package app.myspoti.extensions

/**
 * Validation rules for [Manifest]: install-time errors ([problems]), author-facing setting checks
 * ([settingFieldProblems], [settingFieldWarnings]), and store category feedback ([categoryWarning]).
 */
internal object ExtManifestValidator {
    private val ID = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")
    private val HOST = Regex("^(\\*|(\\*\\.)?[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+)$")
    private val KEY = Regex("^[A-Za-z0-9_]{1,40}$")
    private val TAG = Regex("^[a-z0-9][a-z0-9 -]{0,23}$")
    private val LANG = Regex("^[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,8}){0,2}$")
    private const val MAX_WRITES = 8

    /** Every reason [m] cannot be installed, for the author (empty: it can). */
    fun problems(m: Manifest): List<String> = buildList {
        if (!ID.matches(m.id)) add("id \"${m.id}\": lower case, reverse-domain, at least two parts (io.github.you.name)")
        if (m.name.isBlank() || m.name.length > 40) add("name: 1 to 40 characters")
        if (m.version.isBlank() || m.version.length > 20) add("version: 1 to 20 characters")
        if (m.versionCode < 1) add("versionCode: 1 or more")
        if (m.apiVersion < 1 || m.apiVersion > API_VERSION) add("apiVersion ${m.apiVersion}: this Myspoti speaks $API_VERSION")
        if (m.author.isBlank() || m.author.length > 60) add("author: 1 to 60 characters")
        if (m.description.length > 500) add("description: 500 characters at most")
        if (!m.main.endsWith(".js") || m.main.contains("/") || m.main.contains("\\")) {
            add("main \"${m.main}\": a .js file at the root of the package")
        }
        if (m.actions.isNotEmpty() && (m.provides.isNotEmpty() || m.permissions.isNotEmpty())) {
            add("actions: list everything there; provides and permissions are the old format and cannot be mixed with it")
        }
        if (m.isLegacy) legacyProblems(m) else actionProblems(m)
        settingProblems(m)
        m.icon?.let {
            if (!it.endsWith(".png") || it.contains("/") || it.contains("\\") || it == m.main) {
                add("icon \"$it\": a .png file at the root of the package")
            }
        }
        if (m.tags.size > 8) add("tags: 8 at most")
        m.tags.filterNot { TAG.matches(it) }.forEach {
            add("tag \"$it\": 1 to 24 characters, lower case letters, digits, spaces and -")
        }
        m.minAppVersion?.let {
            if (AppVersion.parse(it) == null) add("minAppVersion \"$it\": a version like 2.0.2 or 2.0.2-beta.4")
        }
        if (m.changelog.length > 2000) add("changelog: 2000 characters at most")
        m.welcome?.let { w ->
            if (w.message.isBlank() && w.steps.isEmpty()) add("welcome: a message or steps")
            if (w.message.length > 600) add("welcome.message: 600 characters at most")
            if (w.steps.size > 5) add("welcome.steps: 5 at most")
            if (w.steps.any { it.isBlank() || it.length > 160 }) add("welcome.steps: each 1 to 160 characters")
        }
        for ((field, ids) in listOf("replaces" to m.replaces, "conflictsWith" to m.conflictsWith)) {
            if (ids.size > 10) add("$field: 10 ids at most")
            ids.filterNot { ID.matches(it) }.forEach { add("$field \"$it\": an extension id (io.github.you.name)") }
            if (m.id in ids) add("$field: not its own id")
        }
        translationProblems(m)
    }

    /** The rules of `actions`: known names, once each, a why of 1 to 80 characters each, network's hosts. */
    private fun MutableList<String>.actionProblems(m: Manifest) {
        if (m.actions.isEmpty()) add("actions: at least one (known: ${Action.entries.joinToString { it.key }})")
        m.actions.forEach { r ->
            val a = Action.of(r.name)
            when {
                a == null -> add("action \"${r.name}\": unknown (known: ${Action.entries.joinToString { it.key }})")
                r.why.isBlank() -> add("action \"${r.name}\": say why the extension needs it in \"why\" (1 to ${Action.WHY_MAX} characters), shown next to its icon before install")
                r.why.length > Action.WHY_MAX -> add("action \"${r.name}\": \"why\" is ${r.why.length} characters, ${Action.WHY_MAX} at most")
            }
            if (a == Action.NETWORK) {
                if (r.hosts.isEmpty()) add("network: list the hosts it calls (\"api.example.com\", \"*.example.com\", or \"*\" for any)")
                r.hosts.filterNot { HOST.matches(it) }.forEach { add("network host \"$it\": a host name, *.domain, or *") }
            } else if (a != null && r.hosts.isNotEmpty()) {
                add("action \"${r.name}\": only network takes hosts")
            }
            if (a != null && a != Action.SPOTIFY_RAW && r.writes.isNotEmpty()) {
                add("action \"${r.name}\": only spotify.raw takes writes")
            }
            if (a == Action.SPOTIFY_RAW) {
                if (r.writes.size > MAX_WRITES) add("spotify.raw: $MAX_WRITES writes at most")
                r.writes.forEach { w ->
                    val parts = w.trim().split(Regex("\\s+"), 2)
                    val why = if (parts.size != 2) {
                        "\"METHOD https://host/path\""
                    } else {
                        runCatching { RawRequest.check(parts[0], parts[1]) }.fold(
                            { method -> if (method in RawRequest.READS) "a write (POST, PUT, PATCH, DELETE): reads never ask" else null },
                            { it.message },
                        )
                    }
                    why?.let { add("spotify.raw write \"$w\": $it") }
                }
            }
        }
        m.media?.let { media ->
            if (media.hosts.size > 20) add("media: 20 hosts at most")
            media.hosts.filter { it == "*" || !HOST.matches(it) }.forEach {
                add("media host \"$it\": a host name or *.domain (not *)")
            }
        }
        if (m.actions.size != m.actions.map { it.name }.toSet().size) add("actions: an action listed twice")
        if (m.settings.isNotEmpty() && m.actions.none { it.name == Action.SETTINGS_PAGE.key }) {
            add("settings: add the settings.page action (with its why) to have a settings page")
        }
        if (m.actions.any { it.name == Action.UI_STYLE.key }) {
            if (m.ui == null) add("ui.style: describe the look in \"ui\" (colors, hide, order, styles, blocks)")
            else addAll(m.ui.problems())
        }
        m.provider?.let { p ->
            if (m.actions.none { it.name == Action.PROVIDER_API.key }) add("provider: add the provider.api action (with its why)")
            addAll(p.problems())
        }
    }

    /** The rules of an old manifest, as they were: it still installs, mapped to actions. */
    private fun MutableList<String>.legacyProblems(m: Manifest) {
        if (m.provides.isEmpty() && m.permissions.none { it.name == "player.read" }) {
            add("provides: at least one of ${Hook.LEGACY_KEYS.joinToString()} (or player.read, for an extension that only listens); better: \"actions\"")
        }
        m.provides.filter { Hook.ofLegacy(it) == null }.forEach {
            add("provides \"$it\": unknown (known: ${Hook.LEGACY_KEYS.joinToString()})")
        }
        if (m.provides.size != m.provides.toSet().size) add("provides: listed twice")
        m.permissions.forEach { p ->
            val known = p.name in Action.LEGACY
            val hook = Hook.ofLegacy(p.name)
            when {
                !known -> add("permission \"${p.name}\": unknown (known: ${Action.LEGACY.keys.filter { Hook.ofLegacy(it) == null }.joinToString()})")
                hook != null && hook.key !in m.provides -> add("permission \"${p.name}\": a justification for a hook the extension does not provide")
                p.name == "network" && p.hosts.isEmpty() -> add("network: list the hosts it calls (\"api.example.com\", \"*.example.com\", or \"*\" for any)")
                p.name == "network" -> p.hosts.filterNot { HOST.matches(it) }.forEach { add("network host \"$it\": a host name, *.domain, or *") }
            }
        }
        if (m.permissions.size != m.permissions.map { it.name }.toSet().size) add("permissions: a name listed twice")
        m.asks().filter { it.level == Level.CRITICAL && it.why.trim().length < 15 }.forEach {
            add("\"${it.key}\" is a critical action: say why the extension needs it in \"why\" (15 to 80 characters), the user reads it before installing")
        }
    }

    private fun MutableList<String>.settingProblems(m: Manifest) {
        m.settings.forEach { s ->
            if (!KEY.matches(s.key)) add("setting \"${s.key}\": letters, digits and _ only")
            if (s.type !in Setting.TYPES) add("setting \"${s.key}\": type ${s.type} unknown (${Setting.TYPES.joinToString()})")
            if (s.type == "choice" && s.options.isEmpty()) add("setting \"${s.key}\": a choice needs options")
            if (s.type == "button" && s.default != null) add("setting \"${s.key}\": a button has no default")
            if (s.label.isBlank()) add("setting \"${s.key}\": a label")
        }
        if (m.settings.size != m.settings.map { it.key }.toSet().size) add("settings: a key listed twice")
    }

    private fun MutableList<String>.translationProblems(m: Manifest) {
        if (m.translations.size > 80) add("translations: 80 languages at most")
        val actionNames = m.declared().map { it.name }.toSet()
        m.translations.forEach { (tag, t) ->
            val at = "translations \"$tag\""
            if (!LANG.matches(tag)) add("$at: a language tag like fr or pt-BR")
            t.name?.let { if (it.length > 40) add("$at.name: 40 characters at most") }
            t.description?.let { if (it.length > 500) add("$at.description: 500 characters at most") }
            t.changelog?.let { if (it.length > 2000) add("$at.changelog: 2000 characters at most") }
            t.welcome?.let { w ->
                if (w.message.length > 600) add("$at.welcome.message: 600 characters at most")
                if (w.steps.size > 5 || w.steps.any { it.isBlank() || it.length > 160 }) {
                    add("$at.welcome.steps: 5 at most, each 1 to 160 characters")
                }
            }
            t.actions.forEach { (name, why) ->
                if (name !in actionNames) add("$at.actions \"$name\": not an action of this manifest")
                if (why.length > Action.WHY_MAX) add("$at.actions \"$name\": ${Action.WHY_MAX} characters at most")
            }
            t.settings.forEach { (key, st) ->
                val s = m.settings.firstOrNull { it.key == key }
                if (s == null) add("$at.settings \"$key\": not a setting of this manifest")
                else if (st.options.isNotEmpty() && st.options.size != s.options.size) {
                    add("$at.settings \"$key\".options: one label per option (${s.options.size})")
                }
            }
        }
    }

    fun settingFieldProblems(m: Manifest): List<String> = buildList {
        m.settings.forEach { s ->
            if (s.role == Setting.ROLE_QUALITY && s.type != "choice") {
                add("setting \"${s.key}\": role quality is a choice (its options are the qualities)")
            }
            if (s.role == Setting.ROLE_QUALITY && s.section == null) {
                add("setting \"${s.key}\": role quality needs a section (playback or downloads)")
            }
            if (s.perNetwork && s.type !in Setting.NETWORK_TYPES) {
                add("setting \"${s.key}\": perNetwork is for ${Setting.NETWORK_TYPES.joinToString()}, not ${s.type}")
            }
        }
        SettingSection.entries.forEach { sec ->
            if (m.settingsIn(sec).count { it.role == Setting.ROLE_QUALITY } > 1) {
                add("settings: one role quality per section at most (${sec.key} has more)")
            }
        }
    }

    fun settingFieldWarnings(m: Manifest): List<String> = buildList {
        val actions = m.actionSet()
        m.settings.forEach { s ->
            if (s.section != null && s.sectionOf == null) {
                add("setting \"${s.key}\": section \"${s.section}\" unknown (known: ${SettingSection.entries.joinToString { it.key }}), shown on the extension's page only")
            }
            if (s.role != null && s.role !in Setting.ROLES) {
                add("setting \"${s.key}\": role \"${s.role}\" unknown (known: ${Setting.ROLES.joinToString()}), ignored")
            }
            s.sectionOf?.let { sec ->
                if (sec.action !in actions) {
                    add("setting \"${s.key}\": section ${sec.key} is shown only for an extension with ${sec.action.key}, which this one does not ask")
                }
            }
        }
    }

    fun categoryWarning(m: Manifest): String? {
        val c = m.category ?: return null
        val known = Category.of(c) ?: return "category \"$c\": unknown (known: ${Category.entries.joinToString { it.key }}), filed under other"
        val filed = m.category()
        return if (filed == known) null
        else "category \"$c\": filed under ${filed.key} (${if (filed == Category.TOOLS) "it provides downloads" else "it needs one of ${known.needs.joinToString { it.key }}"})"
    }
}
