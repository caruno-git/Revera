package com.music.spotui.audiobook

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Clean-room client for the public LibriVox REST API.
 */
class LibriVox(
    private val client: OkHttpClient = defaultHttp,
) {
    @Serializable
    data class BooksResponse(
        val books: List<Book> = emptyList(),
    )

    @Serializable
    data class Author(
        @SerialName("first_name") val firstName: String = "",
        @SerialName("last_name") val lastName: String = "",
    ) {
        fun fullName(): String = "$firstName $lastName".trim()
    }

    @Serializable
    data class Section(
        val id: String = "",
        @SerialName("section_number") val sectionNumber: String = "",
        val title: String = "",
        @SerialName("listen_url") val listenUrl: String = "",
        val playtime: String = "",
    ) {
        fun durationSeconds(): Long {
            val parts = playtime.trim().split(':').mapNotNull { it.trim().toLongOrNull() }
            return when (parts.size) {
                3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                2 -> parts[0] * 60 + parts[1]
                1 -> parts[0]
                else -> 0L
            }
        }
    }

    @Serializable
    data class Book(
        val id: String = "",
        val title: String = "",
        val description: String = "",
        val language: String = "",
        @SerialName("url_librivox") val urlLibriVox: String = "",
        @SerialName("totaltime") val totalTime: String = "",
        val authors: List<Author> = emptyList(),
        val sections: List<Section> = emptyList(),
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun searchByTitle(title: String, limit: Int = 10): List<Book> =
        withContext(Dispatchers.IO) {
            val clean = title.trim()
            if (clean.isEmpty()) return@withContext emptyList()
            val url = API_BASE.toHttpUrl().newBuilder()
                .addQueryParameter("title", "^$clean")
                .addQueryParameter("extended", "1")
                .addQueryParameter("format", "json")
                .addQueryParameter("limit", limit.coerceIn(1, 25).toString())
                .build()
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            suspendCancellableCoroutine { cont ->
                val call = client.newCall(req)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        try {
                            val books: List<Book> = response.use { resp ->
                                if (!resp.isSuccessful) {
                                    if (resp.code == 404) return@use emptyList()
                                    throw IOException("LibriVox HTTP ${resp.code}")
                                }
                                val body = resp.body.string()
                                if (body.isBlank()) emptyList()
                                else json.decodeFromString<BooksResponse>(body).books
                            }
                            if (cont.isActive) cont.resume(books)
                        } catch (e: Exception) {
                            if (cont.isActive) cont.resumeWithException(e)
                        }
                    }
                })
            }
        }

    private companion object {
        const val API_BASE = "https://librivox.org/api/feed/audiobooks/"
        const val USER_AGENT = "Revera/1.0"
        val defaultHttp: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .build()
        }
    }
}
