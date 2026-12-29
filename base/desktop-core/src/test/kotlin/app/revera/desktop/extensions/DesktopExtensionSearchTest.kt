/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.extensions

import app.revera.desktop.contracts.DesktopExtensionCatalogEntry
import app.revera.desktop.contracts.DesktopExtensionRecord
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DesktopExtensionSearchTest {

    private val catalogEntries = listOf(
        DesktopExtensionCatalogEntry(
            id = "com.ullujan.multisource",
            name = "Hi-res Lossless",
            version = "4.3.0",
            versionCode = 40303,
            author = "Ullujan",
            description = "Fast NetEase-first and Qobuz fallback streaming and downloads, 24-bit Hi-Res lossless FLAC plus synced lyrics.",
            repo = "1llusionxD28/hi-res-lossless",
            categoryKey = "playback",
            tags = listOf("netease", "qobuz", "hi-res", "lossless", "flac", "lyrics", "streaming"),
            actionNames = listOf("lyrics.provide", "audio.source", "download.source", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "io.github.y1ad.soundcloud",
            name = "SoundCloud",
            version = "1.2.0",
            versionCode = 3,
            author = "y1ad",
            description = "Plays full free songs from SoundCloud with its own search page.",
            repo = "y1ad/myspoti-soundcloud",
            categoryKey = "playback",
            tags = listOf("soundcloud", "audio", "streaming"),
            actionNames = listOf("audio.source", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "io.github.you.qobuz",
            name = "Qobuz",
            version = "1.0.4",
            versionCode = 5,
            author = "You",
            description = "Qobuz lyrics, streaming and downloads through your own API.",
            repo = "itenai/qbz-api",
            categoryKey = "playback",
            tags = listOf("qobuz", "hi-res", "lossless", "flac", "streaming"),
            actionNames = listOf("lyrics.provide", "audio.source", "download.source", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "github.ima.flow",
            name = "Ima-Flow",
            version = "1.0.10",
            versionCode = 11,
            author = "Hunter",
            description = "Strict match lossless FLAC and verified 320k AAC source.",
            repo = "hunter-pkg/ima-flow",
            categoryKey = "tools",
            tags = emptyList(),
            actionNames = listOf("audio.source", "download.source", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "io.github.prakha194.melzo.jiosaavn",
            name = "Melzo \u2014 JioSaavn",
            version = "1.2.1",
            versionCode = 21,
            author = "Prashant",
            description = "Streams and downloads tracks from JioSaavn in AAC up to 320 kbps.",
            repo = "prakha194/Melzo-JioSaavn-Extension",
            categoryKey = "tools",
            tags = listOf("jiosaavn", "hindi", "streaming", "downloads", "melzo"),
            actionNames = listOf("audio.source", "download.source", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "net.yexe.myspoti.youtubemusic",
            name = "YouTube Music Download Helper",
            version = "1.0.8",
            versionCode = 15,
            author = "y-exe",
            description = "Matches tracks against YouTube Music catalog and saves original AAC/M4A audio.",
            repo = "y-exe/orpheon-youtube-music",
            categoryKey = "tools",
            tags = listOf("youtube-music", "downloads", "multilingual"),
            actionNames = listOf("download.source", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "dev.myspoti.lastfm",
            name = "Last.fm Scrobbler",
            version = "1.3.1",
            versionCode = 5,
            author = "Himanth Reddy",
            description = "Last.fm scrobbling with configurable listening percentage and stats.",
            repo = "gitlab:himanth_reddy/lastfm-myspoti",
            categoryKey = "stats",
            tags = listOf("lastfm", "scrobbling", "stats"),
            actionNames = listOf("playback.events", "network", "trackinfo.provide"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "io.github.illumye.romanizer",
            name = "Lyrics Romanizer",
            version = "0.4.0",
            versionCode = 400,
            author = "Illumye",
            description = "Writes lyrics in Japanese, Korean and Cyrillic scripts in Latin letters offline.",
            repo = "Illumye/myspoti-romanizer",
            categoryKey = "lyrics",
            tags = listOf("romanization", "romaji", "japanese", "korean", "cyrillic"),
            actionNames = listOf("lyrics.romanize"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "io.github.vanshbhardwaj24.freshhome.revera",
            name = "Fresh Home for Revera",
            version = "1.0.1",
            versionCode = 2,
            author = "Vansh Bhardwaj",
            description = "Fills Home with new releases, artist radio, and top country charts.",
            repo = "VanshBhardwaj24/orpheon-fresh-home-revera",
            categoryKey = "discovery",
            tags = listOf("home", "new releases", "charts", "radio", "discovery"),
            actionNames = listOf("home.sections", "playback.events", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "io.github.reysi1804.reysimusic",
            name = "Reysi Music",
            version = "1.0.2",
            versionCode = 3,
            author = "reysi1804",
            description = "Ton catalogue musical personnel.",
            repo = "reysi1804/Spotify-",
            categoryKey = "discovery",
            tags = listOf("spotify", "musique", "playlist"),
            actionNames = listOf("home.sections", "search.provide", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "dev.personal.eclipseflacbridge",
            name = "Eclipse FLAC Bridge",
            version = "0.5.1",
            versionCode = 10,
            author = "Eclipse",
            description = "FLAC playback and downloads using your authorized Eclipse account.",
            repo = "LvClFER/eclipse-flac-bridge-myspoti",
            categoryKey = "tools",
            tags = listOf("audio", "flac", "eclipse", "lossless"),
            actionNames = listOf("audio.source", "download.source", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "io.github.frasersimpson126.streambridge",
            name = "Stream Bridge",
            version = "1.7.7",
            versionCode = 21,
            author = "Fraser Simpson",
            description = "Stream and download tracks through Eclipse Music add-ons.",
            repo = "frasersimpson126/Stream-Bridge",
            categoryKey = "tools",
            tags = listOf("eclipse", "music", "streaming", "downloads", "audio"),
            actionNames = listOf("audio.source", "download.source", "network"),
            community = true,
        ),
        DesktopExtensionCatalogEntry(
            id = "io.github.legacy.staleext",
            name = "Archive Vinyl Radio",
            version = "0.1.0",
            versionCode = 1,
            author = "Vintage",
            description = "Old experimental radio extension.",
            repo = "vintage/archive-vinyl-radio",
            categoryKey = "other",
            tags = listOf("vinyl", "radio"),
            actionNames = listOf("network"),
            community = true,
            hiddenReason = "stale",
        ),
    )

    private val installedRecords = listOf(
        DesktopExtensionRecord(
            id = "app.revera.builtin.lyrics.lrclib",
            name = "LRCLIB",
            version = "1.0.0",
            versionCode = 1,
            author = "Revera",
            description = "Built-in LRCLIB lyrics provider.",
            enabled = true,
            builtin = true,
            sha256 = "aaa",
            actions = listOf("lyrics.provide", "network"),
            hasSettings = false,
        ),
        DesktopExtensionRecord(
            id = "app.revera.builtin.lyrics.genius",
            name = "Genius",
            version = "1.0.0",
            versionCode = 1,
            author = "Revera",
            description = "Built-in Genius lyrics provider.",
            enabled = false,
            builtin = true,
            sha256 = "bbb",
            actions = listOf("lyrics.provide", "network"),
            hasSettings = false,
        ),
        DesktopExtensionRecord(
            id = "app.revera.builtin.lyrics.lrcred",
            name = "lrc.red",
            version = "1.0.0",
            versionCode = 1,
            author = "Revera",
            description = "Built-in lrc.red lyrics provider.",
            enabled = true,
            builtin = true,
            sha256 = "ccc",
            actions = listOf("lyrics.provide", "network"),
            hasSettings = false,
        ),
        DesktopExtensionRecord(
            id = "app.revera.builtin.lyrics.betterlyrics",
            name = "BetterLyrics",
            version = "1.0.0",
            versionCode = 1,
            author = "Revera",
            description = "Built-in BetterLyrics word-synced lyrics provider.",
            enabled = true,
            builtin = true,
            sha256 = "ddd",
            actions = listOf("lyrics.provide", "network"),
            hasSettings = false,
        ),
        DesktopExtensionRecord(
            id = "app.revera.builtin.lyrics.netease",
            name = "NetEase Cloud Music",
            version = "1.0.0",
            versionCode = 1,
            author = "Revera",
            description = "Built-in NetEase Cloud Music lyrics provider.",
            enabled = true,
            builtin = true,
            sha256 = "eee",
            actions = listOf("lyrics.provide", "network"),
            hasSettings = false,
        ),
        DesktopExtensionRecord(
            id = "io.github.y1ad.soundcloud",
            name = "SoundCloud",
            version = "1.2.0",
            versionCode = 3,
            author = "y1ad",
            description = "Custom SoundCloud audio source.",
            enabled = true,
            builtin = false,
            sha256 = "fff",
            actions = listOf("audio.source", "network"),
            hasSettings = true,
        ),
    )

    @Test
    fun ranksExactNameMatchesAboveDescriptionMatches() {
        val qobuzResults = DesktopExtensionSearch.searchCatalog(catalogEntries, "qobuz")
        assertTrue(qobuzResults.size >= 2)
        assertEquals("io.github.you.qobuz", qobuzResults.first().id)

        val soundCloudResults = DesktopExtensionSearch.searchCatalog(catalogEntries, "soundcloud")
        assertEquals("io.github.y1ad.soundcloud", soundCloudResults.first().id)
    }

    @Test
    fun handlesPunctuationHyphensDotsEmDashAndCamelCase() {
        assertEquals("com.ullujan.multisource", DesktopExtensionSearch.searchCatalog(catalogEntries, "hires").first().id)
        assertEquals("com.ullujan.multisource", DesktopExtensionSearch.searchCatalog(catalogEntries, "hi res").first().id)
        assertEquals("com.ullujan.multisource", DesktopExtensionSearch.searchCatalog(catalogEntries, "24bit").first().id)
        assertEquals("github.ima.flow", DesktopExtensionSearch.searchCatalog(catalogEntries, "imaflow").first().id)
        assertEquals("io.github.prakha194.melzo.jiosaavn", DesktopExtensionSearch.searchCatalog(catalogEntries, "melzo - jiosaavn").first().id)
        assertEquals("dev.myspoti.lastfm", DesktopExtensionSearch.searchCatalog(catalogEntries, "lastfm").first().id)
        assertEquals("dev.myspoti.lastfm", DesktopExtensionSearch.searchCatalog(catalogEntries, "last fm").first().id)
        assertEquals("dev.myspoti.lastfm", DesktopExtensionSearch.searchCatalog(catalogEntries, "last-fm").first().id)
        assertEquals("io.github.y1ad.soundcloud", DesktopExtensionSearch.searchCatalog(catalogEntries, "sound cloud").first().id)
        assertTrue(DesktopExtensionSearch.searchCatalog(catalogEntries, "flac, qobuz").any { it.id == "io.github.you.qobuz" })
    }

    @Test
    fun supportsRussianAliasesKeyboardLayoutAndTransliteration() {
        // Russian "lirika" / "tekst" -> lyrics extensions
        val ruLyrics = DesktopExtensionSearch.searchCatalog(catalogEntries, "\u043B\u0438\u0440\u0438\u043A\u0430")
        assertTrue(ruLyrics.any { it.id == "io.github.illumye.romanizer" })
        assertTrue(ruLyrics.any { it.id == "com.ullujan.multisource" })

        // Russian "skachat" -> downloads extensions
        val ruDownloads = DesktopExtensionSearch.searchCatalog(catalogEntries, "\u0441\u043A\u0430\u0447\u0430\u0442\u044C")
        assertTrue(ruDownloads.any { it.id == "net.yexe.myspoti.youtubemusic" })

        // Russian "yutub" -> YouTube Music (and must NOT match unrelated Reysi Music)
        val ruYoutube = DesktopExtensionSearch.searchCatalog(catalogEntries, "\u044E\u0442\u0443\u0431")
        assertEquals("net.yexe.myspoti.youtubemusic", ruYoutube.first().id)
        assertFalse(ruYoutube.any { it.id == "io.github.reysi1804.reysimusic" })

        // English "ytm" must match YouTube Music and NOT unrelated "Reysi Music"
        val ytm = DesktopExtensionSearch.searchCatalog(catalogEntries, "ytm")
        assertEquals("net.yexe.myspoti.youtubemusic", ytm.first().id)
        assertFalse(ytm.any { it.id == "io.github.reysi1804.reysimusic" })

        // Russian "skrobbling" -> Last.fm Scrobbler
        val ruScrobble = DesktopExtensionSearch.searchCatalog(catalogEntries, "\u0441\u043A\u0440\u043E\u0431\u0431\u043B\u0438\u043D\u0433")
        assertEquals("dev.myspoti.lastfm", ruScrobble.first().id)

        // Mistyped Russian keyboard layout for "soundcloud" (ysgtvsdsgv) and "qobuz" (jshigya)
        val layoutSoundCloud = DesktopExtensionSearch.searchCatalog(
            catalogEntries,
            "\u044B\u0449\u0433\u0442\u0432\u0441\u0434\u0449\u0433\u0432",
        )
        assertEquals("io.github.y1ad.soundcloud", layoutSoundCloud.first().id)

        val layoutQobuz = DesktopExtensionSearch.searchCatalog(
            catalogEntries,
            "\u0439\u0449\u0438\u0433\u044F",
        )
        assertEquals("io.github.you.qobuz", layoutQobuz.first().id)

        // Cyrillic phonetic transliteration: "eklips" -> Eclipse, "melzo" -> Melzo
        val translitEclipse = DesktopExtensionSearch.searchCatalog(catalogEntries, "\u044D\u043A\u043B\u0438\u043F\u0441")
        assertTrue(translitEclipse.any { it.id == "dev.personal.eclipseflacbridge" })

        val translitMelzo = DesktopExtensionSearch.searchCatalog(catalogEntries, "\u043C\u0435\u043B\u044C\u0437\u043E")
        assertEquals("io.github.prakha194.melzo.jiosaavn", translitMelzo.first().id)
    }

    @Test
    fun toleratesTyposAndInitialsWithoutMatchingNoise() {
        assertEquals("io.github.y1ad.soundcloud", DesktopExtensionSearch.searchCatalog(catalogEntries, "soundclod").first().id)
        assertEquals("io.github.you.qobuz", DesktopExtensionSearch.searchCatalog(catalogEntries, "qobz").first().id)
        assertEquals("net.yexe.myspoti.youtubemusic", DesktopExtensionSearch.searchCatalog(catalogEntries, "youtbe").first().id)
        assertEquals("io.github.illumye.romanizer", DesktopExtensionSearch.searchCatalog(catalogEntries, "romanzier").first().id)
        assertTrue(DesktopExtensionSearch.searchCatalog(catalogEntries, "flca").any { it.id == "com.ullujan.multisource" })
        assertTrue(DesktopExtensionSearch.searchCatalog(catalogEntries, "losless").any { it.id == "com.ullujan.multisource" })

        // Acronym / initials match
        assertEquals("dev.personal.eclipseflacbridge", DesktopExtensionSearch.searchCatalog(catalogEntries, "efb").first().id)
        assertEquals("io.github.frasersimpson126.streambridge", DesktopExtensionSearch.searchCatalog(catalogEntries, "sb").first().id)

        // Unrelated noise must return empty
        assertTrue(DesktopExtensionSearch.searchCatalog(catalogEntries, "zzzzzzzz").isEmpty())
        assertTrue(DesktopExtensionSearch.searchCatalog(catalogEntries, "nonexistentplugin").isEmpty())
    }

    @Test
    fun matchesDirectReposAndSurfacesHiddenEntriesWhenSearched() {
        // Hidden stale entry is excluded when query is blank unless requested
        val defaultVisible = DesktopExtensionSearch.searchCatalog(catalogEntries, "")
        assertFalse(defaultVisible.any { it.id == "io.github.legacy.staleext" })

        val withHidden = DesktopExtensionSearch.searchCatalog(catalogEntries, "", includeHiddenWhenEmpty = true)
        assertTrue(withHidden.any { it.id == "io.github.legacy.staleext" })

        // Actively searching for a hidden entry finds it immediately
        val searchedHidden = DesktopExtensionSearch.searchCatalog(catalogEntries, "vinyl")
        assertEquals(listOf("io.github.legacy.staleext"), searchedHidden.map { it.id })

        // Direct GitHub/GitLab URLs and slugs resolve and match directly
        val byUrl = DesktopExtensionSearch.searchCatalog(catalogEntries, "https://github.com/y1ad/myspoti-soundcloud")
        assertEquals("io.github.y1ad.soundcloud", byUrl.first().id)

        val byGitLab = DesktopExtensionSearch.searchCatalog(catalogEntries, "gitlab:himanth_reddy/lastfm-myspoti")
        assertEquals("dev.myspoti.lastfm", byGitLab.first().id)

        assertNotNull(DesktopExtensionSearch.extractDirectRepoReference("Mehfooz123/EditVault"))
        assertNotNull(DesktopExtensionSearch.extractDirectRepoReference("https://github.com/owner/repo"))
        assertNull(DesktopExtensionSearch.extractDirectRepoReference("https://example.com/pkg.zip"))
        assertNull(DesktopExtensionSearch.extractDirectRepoReference("soundcloud"))
        assertTrue(DesktopExtensionSearch.isDirectZipUrl("https://example.com/ext.zip?dl=1"))
        assertTrue(DesktopExtensionSearch.isDirectIndexUrl("https://example.com/index.json"))
    }

    @Test
    fun filtersByCategoryAndComputesDynamicCounts() {
        val allCounts = DesktopExtensionSearch.countCatalogByCategory(catalogEntries, "")
        assertEquals(12, allCounts[DesktopExtensionCategoryFilter.ALL])
        assertEquals(7, allCounts[DesktopExtensionCategoryFilter.AUDIO])
        assertEquals(7, allCounts[DesktopExtensionCategoryFilter.DOWNLOADS])
        assertEquals(3, allCounts[DesktopExtensionCategoryFilter.LYRICS])
        assertEquals(2, allCounts[DesktopExtensionCategoryFilter.DISCOVERY])
        assertEquals(1, allCounts[DesktopExtensionCategoryFilter.TOOLS])

        val qobuzCounts = DesktopExtensionSearch.countCatalogByCategory(catalogEntries, "qobuz")
        assertEquals(2, qobuzCounts[DesktopExtensionCategoryFilter.ALL])
        assertEquals(2, qobuzCounts[DesktopExtensionCategoryFilter.AUDIO])
        assertEquals(2, qobuzCounts[DesktopExtensionCategoryFilter.LYRICS])
        assertEquals(0, qobuzCounts[DesktopExtensionCategoryFilter.DISCOVERY])
    }

    @Test
    fun searchesAndFiltersInstalledAndBuiltinExtensions() {
        assertEquals("app.revera.builtin.lyrics.lrclib", DesktopExtensionSearch.searchInstalled(installedRecords, "lrclib").first().id)
        assertEquals("app.revera.builtin.lyrics.lrcred", DesktopExtensionSearch.searchInstalled(installedRecords, "lrcred").first().id)
        assertEquals("app.revera.builtin.lyrics.betterlyrics", DesktopExtensionSearch.searchInstalled(installedRecords, "better lyrics").first().id)
        assertEquals("app.revera.builtin.lyrics.netease", DesktopExtensionSearch.searchInstalled(installedRecords, "net ease").first().id)
        assertEquals("app.revera.builtin.lyrics.genius", DesktopExtensionSearch.searchInstalled(installedRecords, "\u0433\u0435\u043D\u0438\u0443\u0441").first().id)

        val enabledOnly = DesktopExtensionSearch.searchInstalled(installedRecords, "", DesktopInstalledExtensionFilter.ENABLED)
        assertFalse(enabledOnly.any { it.id == "app.revera.builtin.lyrics.genius" })

        val customOnly = DesktopExtensionSearch.searchInstalled(installedRecords, "", DesktopInstalledExtensionFilter.CUSTOM)
        assertEquals(listOf("io.github.y1ad.soundcloud"), customOnly.map { it.id })

        val audioOnly = DesktopExtensionSearch.searchInstalled(installedRecords, "", DesktopInstalledExtensionFilter.AUDIO)
        assertEquals(listOf("io.github.y1ad.soundcloud"), audioOnly.map { it.id })
    }

    @Test
    fun translatesRemoteSearchTermsCleanly() {
        assertEquals("youtube", DesktopExtensionSearch.remoteSearchTerms("\u044E\u0442\u0443\u0431"))
        assertEquals("flac", DesktopExtensionSearch.remoteSearchTerms("\u0444\u043B\u0430\u043A"))
        assertEquals("soundcloud", DesktopExtensionSearch.remoteSearchTerms("\u044B\u0449\u0433\u0442\u0432\u0441\u0434\u0449\u0433\u0432"))
        assertEquals("Mehfooz123/EditVault", DesktopExtensionSearch.remoteSearchTerms("https://github.com/Mehfooz123/EditVault"))
    }
}
