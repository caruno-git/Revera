/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.audio

import app.revera.desktop.contracts.DesktopAutoEqProfile
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import kotlin.math.ln
import kotlin.math.round

object DesktopEqBands {
    val FREQUENCIES: FloatArray = floatArrayOf(
        31f,
        62f,
        125f,
        250f,
        500f,
        1_000f,
        2_000f,
        4_000f,
        8_000f,
        16_000f,
    )
    const val COUNT: Int = 10
    const val MIN_DB: Float = -12f
    const val MAX_DB: Float = 12f
    const val PREAMP_MIN_DB: Float = -12f
    const val PREAMP_MAX_DB: Float = 12f
}

/**
 * Loads the bundled AutoEQ headphone profile catalog (`/autoeq/profiles.tsv`)
 * and parses AutoEQ `GraphicEQ:` text exports into 10-band [DesktopAutoEqProfile] instances.
 */
object AutoEqCatalogLoader {
    private const val CATALOG_RESOURCE = "/autoeq/profiles.tsv"
    private val WHITESPACE_RE = Regex("\\s+")
    private val PREAMP_RE = Regex("(?im)^\\s*Preamp:\\s*([+-]?[0-9]+(?:\\.[0-9]+)?)\\s*dB")

    private val lock = Any()

    @Volatile
    private var cachedCatalog: List<DesktopAutoEqProfile>? = null

    fun loadCatalog(): List<DesktopAutoEqProfile> {
        cachedCatalog?.let { return it }
        return synchronized(lock) {
            cachedCatalog?.let { return it }
            val stream = AutoEqCatalogLoader::class.java.getResourceAsStream(CATALOG_RESOURCE)
                ?: return emptyList()
            val loaded = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use(::parseTsv)
            cachedCatalog = loaded
            loaded
        }
    }

    fun parseTsv(reader: BufferedReader): List<DesktopAutoEqProfile> {
        val result = ArrayList<DesktopAutoEqProfile>(1024)
        reader.forEachLine { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachLine
            val parts = line.split('\t', limit = 3)
            if (parts.size < 3) return@forEachLine
            val model = parts[0].trim()
            val source = parts[1].trim()
            val nums = parts[2].trim().split(' ').mapNotNull { it.toFloatOrNull() }
            if (model.isEmpty() || nums.size < 1 + DesktopEqBands.COUNT) return@forEachLine
            val preamp = nums[0].coerceIn(DesktopEqBands.PREAMP_MIN_DB, DesktopEqBands.PREAMP_MAX_DB)
            val gains = List(DesktopEqBands.COUNT) { idx ->
                nums[idx + 1].coerceIn(DesktopEqBands.MIN_DB, DesktopEqBands.MAX_DB)
            }
            result += DesktopAutoEqProfile(
                name = model,
                source = source,
                gainsDb = gains,
                preampDb = preamp,
                fixedBands = true,
            )
        }
        return result
    }

    fun search(profiles: List<DesktopAutoEqProfile>, query: String): List<DesktopAutoEqProfile> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return profiles
        val terms = trimmed.lowercase(Locale.ROOT).split(WHITESPACE_RE).filter { it.isNotEmpty() }
        val compactTerms = terms.map { term -> term.filter(Char::isLetterOrDigit) }
        return profiles.filter { profile ->
            val searchable = "${profile.name} ${profile.source}".lowercase(Locale.ROOT)
            val compactModel = profile.name.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)
            terms.indices.all { i ->
                searchable.contains(terms[i]) ||
                    (compactTerms[i].isNotEmpty() && compactModel.contains(compactTerms[i]))
            }
        }
    }

    /** Parses an AutoEQ `GraphicEQ: freq gain; ...` export and interpolates onto the 10 EQ bands. */
    fun parseGraphicEq(name: String, text: String): DesktopAutoEqProfile? {
        val content = text.removePrefix("\uFEFF")
        val graphicLine = content.lineSequence()
            .firstOrNull { it.trimStart().startsWith("GraphicEQ:", ignoreCase = true) }
            ?: return null
        val rawPairs = graphicLine.substringAfter(':').trim().trimEnd(';').split(';')
        val points = ArrayList<Pair<Float, Float>>(rawPairs.size)
        for (pair in rawPairs) {
            val values = pair.trim().split(WHITESPACE_RE)
            val hz = values.getOrNull(0)?.toFloatOrNull()
            val db = values.getOrNull(1)?.toFloatOrNull()
            if (values.size != 2 || hz == null || db == null || !hz.isFinite() || hz <= 0f || !db.isFinite()) {
                return null
            }
            points += hz to db
        }
        points.sortBy { it.first }
        if (points.size < 2) return null
        for (i in 1 until points.size) {
            if (points[i].first == points[i - 1].first) return null
        }

        val preamp = PREAMP_RE.find(content)
            ?.groupValues
            ?.getOrNull(1)
            ?.toFloatOrNull()
            ?.coerceIn(DesktopEqBands.PREAMP_MIN_DB, DesktopEqBands.PREAMP_MAX_DB)
            ?: 0f

        val gains = List(DesktopEqBands.COUNT) { band ->
            val hz = DesktopEqBands.FREQUENCIES[band]
            val upper = points.indexOfFirst { it.first >= hz }
            val db = when {
                upper < 0 -> points.last().second
                upper == 0 -> points.first().second
                else -> {
                    val (lowHz, lowDb) = points[upper - 1]
                    val (highHz, highDb) = points[upper]
                    val position = (ln(hz.coerceIn(lowHz, highHz) / lowHz) / ln(highHz / lowHz))
                        .coerceIn(0f, 1f)
                    lowDb + (highDb - lowDb) * position
                }
            }
            (round(db * 2f) / 2f).coerceIn(DesktopEqBands.MIN_DB, DesktopEqBands.MAX_DB)
        }
        return DesktopAutoEqProfile(
            name = name.trim().ifBlank { "AutoEQ profile" },
            source = "GraphicEQ",
            gainsDb = gains,
            preampDb = preamp,
            fixedBands = false,
        )
    }
}
