package com.music.spotui.data.preferences

import com.music.spotui.di.EqBands
import kotlin.math.ln

/** A GraphicEQ curve reduced to the ten bands the local player can process. */
data class AutoEqProfile(val name: String, val gains: FloatArray, val preamp: Float, val fixedBands: Boolean = false)

object AutoEqProfileParser {
    private val whitespace = Regex("\\s+")

    /** Reads AutoEQ's `GraphicEQ: frequency gain; ...` text export. */
    fun parse(name: String, text: String): AutoEqProfile? {
        val content = text.removePrefix("\uFEFF")
        val graphicLine = content.lineSequence().firstOrNull { it.trimStart().startsWith("GraphicEQ:", ignoreCase = true) }
            ?: return null
        val points = graphicLine.substringAfter(':').trim().trimEnd(';').split(';').map { pair ->
            val values = pair.trim().split(whitespace)
            val hz = values.getOrNull(0)?.toFloatOrNull()
            val db = values.getOrNull(1)?.toFloatOrNull()
            if (values.size != 2 || hz == null || db == null || !hz.isFinite() || hz <= 0f || !db.isFinite()) return null
            hz to db
        }.sortedBy { it.first }
        if (points.size < 2 || points.zipWithNext().any { (a, b) -> a.first == b.first }) return null

        val preamp = Regex("(?im)^\\s*Preamp:\\s*([+-]?[0-9]+(?:\\.[0-9]+)?)\\s*dB")
            .find(content)?.groupValues?.getOrNull(1)?.toFloatOrNull()?.coerceIn(-12f, 12f) ?: 0f
        val gains = FloatArray(EqBands.COUNT) { band ->
            val hz = EqBands.FREQUENCIES[band]
            val upper = points.indexOfFirst { it.first >= hz }
            val db = when {
                upper < 0 -> points.last().second
                upper == 0 -> points.first().second
                else -> {
                    val (lowHz, lowDb) = points[upper - 1]
                    val (highHz, highDb) = points[upper]
                    val position = (ln(hz.coerceIn(lowHz, highHz) / lowHz) / ln(highHz / lowHz)).coerceIn(0f, 1f)
                    lowDb + (highDb - lowDb) * position
                }
            }
            (kotlin.math.round(db * 2f) / 2f).coerceIn(EqBands.MIN_DB, EqBands.MAX_DB)
        }
        return AutoEqProfile(name.trim().ifBlank { "AutoEQ profile" }, gains, preamp)
    }
}
