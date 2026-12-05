package com.music.spotui.data.preferences

import android.content.res.AssetManager
import java.io.BufferedReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object AutoEqCatalog {
    private val loadLock = Mutex()
    @Volatile var cached: List<HeadphoneProfile>? = null
        private set

    suspend fun load(assets: AssetManager): List<HeadphoneProfile> = cached ?: withContext(Dispatchers.IO) {
        loadLock.withLock {
            cached ?: readAutoEqCatalog(assets.open("autoeq/profiles.tsv").bufferedReader()).also { cached = it }
        }
    }
}

private val whitespace = Regex("\\s+")

internal fun List<HeadphoneProfile>.searchAutoEq(query: String): List<HeadphoneProfile> {
    if (query.isBlank()) return this
    val terms = query.trim().lowercase().split(whitespace)
    val compactTerms = terms.map { it.filter(Char::isLetterOrDigit) }
    return filter { it.matches(terms, compactTerms) }
}

internal class HeadphoneProfile(val model: String, val source: String, private val settings: String) {
    val key = "$model\t$source"
    private val searchable = "$model $source".lowercase()
    private val compactModel = model.lowercase().filter(Char::isLetterOrDigit)

    fun matches(terms: List<String>, compactTerms: List<String> = terms) = terms.indices.all { i ->
        searchable.contains(terms[i]) || compactTerms[i].let { it.isNotEmpty() && compactModel.contains(it) }
    }

    fun tuning(): AutoEqProfile {
        val values = settings.split(' ').map(String::toFloat)
        return AutoEqProfile("$model · $source", values.drop(1).toFloatArray(), values.first(), fixedBands = true)
    }
}

internal fun readAutoEqCatalog(reader: BufferedReader): List<HeadphoneProfile> = reader.useLines { lines ->
    lines.map { line ->
        val (name, source, gains) = line.split('\t', limit = 3)
        HeadphoneProfile(name, source, gains)
    }.toList()
}
