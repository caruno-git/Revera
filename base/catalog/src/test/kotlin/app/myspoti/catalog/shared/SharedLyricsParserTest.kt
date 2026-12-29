/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.catalog.shared

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream

class SharedLyricsParserTest {

    @Test
    fun parseTtmlHandlesHeadTablesWordSpansBackingVocalsInlineExtrasAndRtl() {
        val xml = "\uFEFF" + """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:lrc="http://lrc.red/lyric-ttml-internal" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" itunes:timing="Word">
              <head>
                <metadata>
                  <translations>
                    <translation xml:lang="en-US">
                      <text for="L1">If it were a dream</text>
                      <text for="L2">Still now</text>
                    </translation>
                  </translations>
                  <transliterations>
                    <transliteration xml:lang="ja-Latn">
                      <text for="L1"><span begin="0.0" end="1.0">yume</span> <span begin="1.0" end="2.0">naraba</span><span ttm:role="x-bg"><span begin="2.0" end="3.0">(ah)</span></span></text>
                      <text for="L3">Hello there</text>
                    </transliteration>
                  </transliterations>
                </metadata>
              </head>
              <body>
                <div>
                  <p begin="0:01.000" end="0:03.000" lrc:key="L1" ttm:agent="v1">
                    <span begin="0:01.000" end="0:02.000">夢</span><span begin="0:02.000" end="0:03.000">ならば</span>
                    <span ttm:role="x-bg"><span begin="0:02.500" end="0:02.800">(Woo-</span><span begin="0:02.800" end="0:03.000">hoo)</span></span>
                  </p>
                  <p begin="0:04.000" end="0:06.000" lrc:key="L2" ttm:agent="v2">
                    <span begin="0:04.000" end="0:05.000">I'm</span> <span begin="0:05.000" end="0:06.000">ready</span>
                  </p>
                  <p begin="0:07.000" end="0:08.500" lrc:key="L3" ttm:agent="v1000">
                    <span begin="0:07.000" end="0:08.500">Hello there</span>
                  </p>
                  <p begin="0:09.000" end="0:10.000">
                    <span ttm:role="x-bg" begin="0:09.000" end="0:10.000">(Solo echo)</span>
                  </p>
                  <p begin="0:11.000" end="0:12.000">
                    <span begin="0:11.000" end="0:12.000">مرحبا بالعالم</span>
                    <span ttm:role="x-translation" xml:lang="en">Hello world</span>
                    <span ttm:role="x-roman">marhaban</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val parsed = SharedLyricsParser.parseTtml(xml)
        assertNotNull(parsed)
        val result = requireNotNull(parsed)
        assertEquals("en-US", result.translationLanguage)
        assertEquals(5, result.lines.size)

        val l1 = result.lines[0]
        assertEquals(1000L, l1.startMs)
        assertEquals(3000L, l1.endMs)
        assertEquals("夢ならば", l1.text)
        assertEquals("If it were a dream", l1.translation)
        assertEquals("yume naraba", l1.romanization)
        assertEquals(1, l1.voice)
        assertEquals("Woo-hoo", l1.background)
        assertEquals(listOf(2500L to 2800L, 2800L to 3000L), l1.backgroundWords.map { it.startMs to it.endMs })

        val l2 = result.lines[1]
        assertEquals("I'm ready", l2.text)
        assertEquals(2, l2.words.size)
        assertEquals("I'm ", l2.words[0].text)
        assertEquals("ready", l2.words[1].text.trimEnd())
        assertEquals(2, l2.voice)
        assertEquals("Still now", l2.translation)
        assertNull(l2.romanization)

        // Identical romanization is dropped; v1000 maps to voice 0.
        val l3 = result.lines[2]
        assertNull(l3.romanization)
        assertEquals(0, l3.voice)

        // Backing-vocals-only line is promoted to foreground with its timed words.
        val l4 = result.lines[3]
        assertEquals("Solo echo", l4.text)
        assertNull(l4.background)
        assertEquals(1, l4.words.size)
        assertEquals(9000L, l4.words[0].startMs)
        assertEquals(10000L, l4.words[0].endMs)

        // RTL text and inline translation/roman spans preserved.
        val l5 = result.lines[4]
        assertEquals("مرحبا بالعالم", l5.text)
        assertEquals("Hello world", l5.translation)
        assertEquals("marhaban", l5.romanization)
    }

    @Test
    fun parseTtmlRejectsDoctypeAndXxe() {
        val xxe = """<!DOCTYPE foo [<!ENTITY xxe "secret">]><tt><body><p begin="1s">&xxe;</p></body></tt>"""
        assertNull(SharedLyricsParser.parseTtml(xxe))
        assertNull(SharedLyricsParser.parseTtml("   "))
        assertNull(SharedLyricsParser.parseTtml("<not-xml"))
    }

    @Test
    fun parseClockAndLrcFormatsMatchPrecisionRules() {
        assertEquals(11859L, SharedLyricsParser.parseClockMs("11.859"))
        assertEquals(11859L, SharedLyricsParser.parseClockMs("11.859s"))
        assertEquals(62345L, SharedLyricsParser.parseClockMs("1:02.345"))
        assertEquals(3662345L, SharedLyricsParser.parseClockMs("01:01:02.345"))
        assertEquals(-1L, SharedLyricsParser.parseClockMs("not-a-clock"))
        assertEquals(-1L, SharedLyricsParser.parseClockMs(null))
        assertEquals("01:02.34", SharedLyricsParser.formatLrcClock(62_349L))

        val standard = SharedLyricsParser.parseLrc(
            "[01:02.50][00:01.2] Refrain\n[00:02]\n[00:03] \n[00:04.234] End",
            parseEnhancedWords = false,
        )
        assertEquals(listOf(1200L, 2000L, 4234L, 62500L), standard.map { it.startMs })
        assertEquals(listOf("Refrain", "♪", "End", "Refrain"), standard.map { it.text })

        val enhanced = SharedLyricsParser.parseLrc(
            "[00:05.00] <00:05.00>One <00:05.50>two <00:06.00>",
            parseEnhancedWords = true,
        )
        assertEquals(1, enhanced.size)
        assertEquals("One two", enhanced[0].text)
        assertEquals(2, enhanced[0].words.size)
        assertEquals(5000L, enhanced[0].words[0].startMs)
        assertEquals(5500L, enhanced[0].words[0].endMs)
    }

    @Test
    fun parseYrcKrcAndGeniusHelpersWorkOnPureJvm() {
        val yrc = """{"t":0,"c":[{"tx":"credit"}]}
            |[1000,2000](1000,500,0)One (1500,500,0)more
            |[4000,500](4000,500,0)作词 : Someone""".trimMargin()
        val yrcLines = SharedLyricsParser.parseYrc(yrc)
        assertEquals(1, yrcLines.size)
        assertEquals("One more", yrcLines[0].text)
        assertEquals(3000L, yrcLines[0].endMs)

        val rawKrc = "[1000,1000]<0,500,0>Hi <500,500,0>one\n[2000,1000]<0,500,0>Hi <500,500,0>two\n[3000,1000]<0,500,0>Hi <500,500,0>three\n"
        val krcLines = SharedLyricsParser.parseKrc(encodeKrc(rawKrc))
        assertNotNull(krcLines)
        assertEquals(3, requireNotNull(krcLines).size)
        assertEquals("Hi one", krcLines[0].text)

        val html = """<div data-lyrics-container="true"><div data-exclude-from-selection="true"><div>Header</div></div>Hello &amp; &#x27;World&#x27;<br/>Line 2</div>"""
        val containers = SharedLyricsParser.extractGeniusContainers(html)
        assertEquals(1, containers.size)
        val stripped = SharedLyricsParser.withoutGeniusHeader(containers[0])
        assertEquals("Hello & 'World'\nLine 2", SharedLyricsParser.htmlToPlainText(stripped))
    }

    @Test
    fun matchingHelpersFoldAccentsAndValidateDuration() {
        assertEquals("beyonce", SharedLyricsParser.matchKey("Beyoncé"))
        assertEquals("strasse", SharedLyricsParser.matchKey("Straße"))
        assertEquals("Starlight", SharedLyricsParser.cleanTitle("Starlight (feat. Guest) - 2020 Remaster"))
        assertTrue(SharedLyricsParser.sameArtist("Lee Hi", "Hi Lee"))
        assertFalse(SharedLyricsParser.sameArtist("Cher", "Cherry"))
        assertTrue(SharedLyricsParser.isPlausibleMatch("Hello - 2011 Remaster", "Adele", 203, "Hello", "Adele", 200))
        assertFalse(SharedLyricsParser.isPlausibleMatch("Hello", "Adele", 205, "Hello", "Adele", 200))
        assertTrue(SharedLyricsParser.sameSong("Déjà Vu", "Beyoncé, Jay-Z", 241_000L, "Deja Vu", "Beyonce", 240_000L))
        assertTrue(SharedLyricsParser.geniusMatch("夜に駆ける (Yoru Ni Kakeru)", "YOASOBI", "YOASOBI", "夜に駆ける", "YOASOBI"))
        assertEquals(1, SharedLyricsParser.voiceOf("v1"))
        assertEquals(0, SharedLyricsParser.voiceOf("v1000"))
        assertEquals("Woo-hoo", SharedLyricsParser.backingText(" (Woo-hoo) "))
    }

    private fun encodeKrc(text: String): String {
        val key = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
        val deflated = ByteArrayOutputStream().use { out ->
            DeflaterOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
            out.toByteArray()
        }
        val full = ByteArray(4 + deflated.size)
        full[0] = 'k'.code.toByte()
        full[1] = 'r'.code.toByte()
        full[2] = 'c'.code.toByte()
        full[3] = '1'.code.toByte()
        for (i in deflated.indices) {
            full[i + 4] = (deflated[i].toInt() xor key[i % key.size]).toByte()
        }
        return Base64.getEncoder().encodeToString(full)
    }
}
