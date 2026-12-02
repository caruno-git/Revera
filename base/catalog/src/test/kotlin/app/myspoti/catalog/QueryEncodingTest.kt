/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class QueryEncodingTest {
    @Test fun searchesEncodeUnicodeAndReservedCharacters() = runBlocking {
        val asked = mutableListOf<String>()
        val fetch = object : Fetch {
            override suspend fun get(url: String): Response {
                asked += url
                return Response(200, """{"results":[]}""")
            }
        }
        val provider = ITunes(fetch)
        val query = "Б + &/"
        provider.searchTracks(query)
        provider.searchAlbums(query)
        provider.searchArtists(query)
        val prefix = "https://itunes.apple.com/search?term=%D0%91+%2B+%26%2F&entity="
        assertEquals(listOf("song", "album", "musicArtist").map {
            "$prefix$it&limit=20&offset=0&country=US"
        }, asked)
    }

    @Test fun compiledEncoderDoesNotLinkToAndroid33CharsetOverload() {
        // A normal JVM test passes with either overload. Inspect the emitted method descriptor
        // to catch the NoSuchMethodError that only Android API 29–32 would otherwise expose.
        val bytecode = javaClass.getResourceAsStream("/app/myspoti/catalog/ProviderKt.class")!!
            .use { it.readBytes() }.toString(Charsets.ISO_8859_1)
        assertFalse("URL encoding must work before Android 13", bytecode.contains(
            "(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;",
        ))
    }
}
