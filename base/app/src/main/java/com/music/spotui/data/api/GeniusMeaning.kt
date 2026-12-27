package com.music.spotui.data.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.text.Normalizer
import java.util.concurrent.TimeUnit

/**
 * What a song means, from Genius: its "About" text and the explanations written on its lines.
 * Read from the JSON genius.com's own pages use (no key needed): a song search, then the song
 * and its annotations. The last few songs asked for are kept in memory (small texts).
 */
object GeniusMeaning {
    /** One line's explanation; [url] is its own page on Genius (empty when Genius gave none). */
    data class Note(val fragment: String, val explanation: String, val votes: Int = 0, val url: String = "")
    data class Meaning(val url: String, val title: String, val artist: String, val about: String?, val notes: List<Note>) {
        val isEmpty get() = about.isNullOrBlank() && notes.isEmpty()
    }

    private const val BASE = "https://genius.com/api"
    private const val KEEP = 12
    private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    private val json = Json { ignoreUnknownKeys = true }
    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS).build()
    }
    /** title|artist → the meaning, or null when Genius has none (not asked again this session). */
    private val recent = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Meaning?>(KEEP, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Meaning?>?) = size > KEEP
    })

    fun cached(title: String, artist: String): Meaning? = recent[key(title, artist)]

    /** Genius turned off in the settings: nothing is asked of it, nothing of it is shown. */
    private val off get() = !com.music.spotui.data.preferences.GeniusPref.on

    /** Genius turned off: the song playing's meaning and the look-up under way are dropped. */
    fun forget() {
        prefetchJob?.cancel()
        prefetchFor = ""
        current.value = null
    }

    /** The meaning of [trackId] when it is the song playing's and Genius is on, else null. */
    fun currentFor(trackId: String): Meaning? = if (off) null else current.value?.takeIf { it.first == trackId }?.second

    /** null: no song on Genius matches, or it says nothing about it (or Genius is off). Throws when Genius can't be reached. */
    suspend fun find(title: String, artist: String): Meaning? = withContext(Dispatchers.IO) {
        if (off) return@withContext null
        val k = key(title, artist)
        if (recent.containsKey(k)) return@withContext recent[k]
        val cleanTitle = clean(title)
        val artists = artist.split(',', '&').map { norm(it) }.filter { it.isNotBlank() }
        val q = "$cleanTitle ${artist.substringBefore(',')}"
        val hits = (get("$BASE/search/song?per_page=5&q=${java.net.URLEncoder.encode(q, "UTF-8")}")
            ?.obj("response")?.arr("sections")?.firstOrNull() as? JsonObject)?.arr("hits").orEmpty()
        // The right song: one of its artists, and its title (without "feat." / "Remastered" asides).
        val song = hits.mapNotNull { (it as? JsonObject)?.obj("result") }.firstOrNull { r ->
            val names = norm(r.str("artist_names").orEmpty())
            val t = norm(clean(r.str("title").orEmpty()))
            artists.any { names.contains(it) } && (t == norm(cleanTitle) || t.startsWith(norm(cleanTitle)) || norm(cleanTitle).startsWith(t))
        } ?: run { recent[k] = null; return@withContext null }
        val id = song.str("id") ?: run { recent[k] = null; return@withContext null }
        val meaning = coroutineScope {
            val about = async { get("$BASE/songs/$id?text_format=plain")?.obj("response")?.obj("song")?.obj("description")?.str("plain") }
            val notes = async {
                get("$BASE/referents?song_id=$id&text_format=plain&per_page=50")?.obj("response")?.arr("referents").orEmpty()
                    .mapNotNull { e ->
                        val r = e as? JsonObject ?: return@mapNotNull null
                        // Genius's own "?" (empty) and the song-wide notes are left out: lines only.
                        val fragment = r.str("fragment")?.trim().orEmpty()
                        // The best liked explanation of the line; one voted down (negative) is never shown.
                        val best = r.arr("annotations").orEmpty().mapNotNull { it as? JsonObject }
                            .map { a -> Triple(a.obj("body")?.str("plain")?.trim().orEmpty(), a.str("votes_total")?.toIntOrNull() ?: 0, a.str("url").orEmpty()) }
                            .filter { (body, votes) -> body.isNotBlank() && body != "?" && votes >= 0 }
                            .maxByOrNull { it.second }
                        if (fragment.isBlank() || best == null) null
                        else Note(fragment, best.first, best.second, best.third.ifBlank { r.str("url").orEmpty() })
                    }
            }
            Meaning(
                url = song.str("url").orEmpty(),
                title = song.str("title").orEmpty(),
                artist = song.str("artist_names").orEmpty(),
                about = about.await()?.trim()?.takeIf { it.isNotBlank() && it != "?" },
                notes = notes.await(),
            )
        }.takeUnless { it.isEmpty }
        recent[k] = meaning
        meaning
    }

    // ── Ready before it is asked for: the song playing, and its translation ──

    /** The meaning of the song playing (its track id), looked up as soon as it starts. */
    val current = androidx.compose.runtime.mutableStateOf<Pair<String, Meaning>?>(null)
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private var prefetchJob: kotlinx.coroutines.Job? = null
    @Volatile private var prefetchFor = ""

    /**
     * [trackId] started: its Genius page is read in the background (and translated, on Wi-Fi), so
     * the light bulb and the underlined lines are there the moment the lyrics open.
     */
    fun prefetch(trackId: String, title: String, artist: String, lang: String) {
        if (off || trackId.isBlank() || title.isBlank() || current.value?.first == trackId) return
        if (prefetchFor == trackId && prefetchJob?.isActive == true) return
        prefetchFor = trackId
        prefetchJob?.cancel()
        prefetchJob = scope.launch {
            val m = apiCatching { find(title, artist) }.getOrNull() ?: return@launch
            withContext(Dispatchers.Main.immediate) { current.value = trackId to m }
            if (!com.music.spotui.data.DataSaver.metered) pretranslate(m, lang)
        }
    }

    private const val MAX_TRANSLATED = 240
    private const val MAX_SAME_LANGUAGE = 40

    private class BoundedMirrorMap<V : Any>(private val maxSize: Int) {
        private val state = androidx.compose.runtime.mutableStateMapOf<String, V>()
        private val order = ArrayDeque<String>()
        private val mirror = java.util.concurrent.ConcurrentHashMap<String, V>()

        operator fun get(key: String): V? = state[key]
        fun peekMirror(key: String): V? = mirror[key]
        fun containsMirror(key: String): Boolean = mirror.containsKey(key)

        suspend fun put(key: String, value: V) {
            mirror[key] = value
            withContext(Dispatchers.Main.immediate) { insertOnMain(key, value) }
        }

        suspend fun putIfAbsent(key: String, value: V) {
            if (mirror.putIfAbsent(key, value) != null) return
            withContext(Dispatchers.Main.immediate) {
                if (state[key] == null) insertOnMain(key, value)
            }
        }

        private fun insertOnMain(key: String, value: V) {
            state[key] = value; order.remove(key); order.addLast(key)
            while (order.size > maxSize) {
                val evicted = order.removeFirst()
                state.remove(evicted); mirror.remove(evicted)
            }
        }
    }

    /** Translations already done ("lang|text" -> text), shown as each one arrives (LRU-bounded on Main). */
    private val translated = BoundedMirrorMap<String>(MAX_TRANSLATED)
    /** Meanings (url|lang) Genius wrote in the reader's own language: nothing to translate (LRU-bounded on Main). */
    private val sameLanguage = BoundedMirrorMap<Boolean>(MAX_SAME_LANGUAGE)
    /** Plain concurrent set for IO-thread deduplication; UI state is mirrored on Main. */
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val inFlightState = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    private val translateSlots = Dispatchers.IO.limitedParallelism(4)

    /** null: in the reader's language already. true/false: translation known to be needed (or not yet known). */
    fun isSameLanguage(m: Meaning, lang: String): Boolean? = sameLanguage["${m.url}|$lang"]

    /** [text] in [lang] when its translation has arrived; null until then. */
    fun translation(text: String, lang: String): String? = translated["$lang|$text"]

    /**
     * Asks for [text] in [lang] now (the one on screen goes first); the answer lands in
     * [translation]. The first answer for [m] also says whether Genius wrote it in [lang] already.
     */
    fun requestTranslation(m: Meaning, text: String, lang: String) {
        scope.launch(translateSlots) { translateNow(m, text, lang) }
    }

    /** Whether [text] is being translated into [lang] right now. */
    fun isTranslating(text: String, lang: String): Boolean = inFlightState["$lang|$text"] == true

    private suspend fun translateNow(m: Meaning, text: String, lang: String) {
        val k = "$lang|$text"
        val langKey = "${m.url}|$lang"
        if (translated.containsMirror(k) || sameLanguage.peekMirror(langKey) == true) return
        if (inFlight.putIfAbsent(k, true) != null) return
        withContext(Dispatchers.Main.immediate) { inFlightState[k] = true }
        try {
            val r = LyricTranslate.translateLines(text.split('\n'), lang) ?: return
            val same = r.sourceLanguage?.substringBefore('-')?.equals(lang.substringBefore('-'), ignoreCase = true) == true
            sameLanguage.putIfAbsent(langKey, same)
            if (!same) translated.put(k, r.lines.joinToString("\n"))
        } finally {
            inFlight.remove(k)
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) { inFlightState.remove(k) }
        }
    }

    /** Everything of [m] translated in the background, the "About" first, then the lines in order. */
    fun pretranslate(m: Meaning, lang: String) {
        val texts = listOfNotNull(m.about) + m.notes.map { it.explanation }
        scope.launch(translateSlots) {
            // The first answer says the language: nothing more is sent when it is the reader's.
            translateNow(m, texts.firstOrNull() ?: return@launch, lang)
            if (sameLanguage.peekMirror("${m.url}|$lang") == false) texts.drop(1).forEach { requestTranslation(m, it, lang) }
        }
    }

    private fun get(url: String): JsonObject? {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36")
            .header("Accept", "application/json").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) { if (r.code == 404) return null; error("Genius ${r.code}") }
            val body = r.body.byteStream().readBoundedBytes(MAX_RESPONSE_BYTES).decodeToString()
            return json.parseToJsonElement(body) as? JsonObject
        }
    }

    private fun key(title: String, artist: String) = "$title|$artist"
    private fun JsonObject.obj(name: String): JsonObject? = this[name] as? JsonObject
    private fun JsonObject.arr(name: String): JsonArray? = this[name] as? JsonArray
    private fun JsonObject.str(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    private val FEAT_RE = Regex("""\s*[(\[](feat|ft|with|prod)[^)\]]*[)\]]""", RegexOption.IGNORE_CASE)
    private val EDITION_RE = Regex("""\s+-\s+.*(remaster|version|edit|live|mix|mono|stereo).*$""", RegexOption.IGNORE_CASE)
    private val ACCENTS_RE = Regex("\\p{Mn}+")
    private val NON_ALNUM_RE = Regex("[^\\p{L}\\p{N}]+")

    /** The title without its asides: "(feat. …)", "- Remastered 2011", "[Live]". */
    private fun clean(title: String) = title
        .replace(FEAT_RE, "")
        .replace(EDITION_RE, "")
        .trim()

    /** Lower case, no accents, letters and digits only: "Beyoncé" and "beyonce" match. */
    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD)
        .replace(ACCENTS_RE, "").lowercase().replace(NON_ALNUM_RE, "")
}
