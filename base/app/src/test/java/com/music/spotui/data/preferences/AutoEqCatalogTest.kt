package com.music.spotui.data.preferences

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AutoEqCatalogTest {
    @Test fun bundledProfilesAreUniqueAndFitTheProcessor() {
        val entries = readAutoEqCatalog(File("src/main/assets/autoeq/profiles.tsv").bufferedReader())
        assertTrue(entries.size > 8000)
        assertEquals(entries.size, entries.distinctBy { it.model to it.source }.size)
        entries.forEach {
            val p = it.tuning()
            assertTrue(p.fixedBands)
            assertEquals(10, p.gains.size)
            assertTrue(p.gains.all { gain -> gain in -12f..12f })
            assertTrue(p.preamp in -30f..0f)
        }
        assertSame(entries, entries.searchAutoEq(" "))
        val hd600 = entries.searchAutoEq("  Sennheiser HD-600 oratory1990 ")
            .single { it.model == "Sennheiser HD 600" }.tuning()
        assertEquals(-7.5f, hd600.preamp, 0f)
        assertEquals(6.9f, hd600.gains.first(), 0f)
    }

    @Test fun fileWithBomIsAcceptedAndMalformedDataIsRejected() {
        val p = AutoEqProfileParser.parse("Example", "\uFEFFGraphicEQ: 31 -4; 125 0; 16000 2;")!!
        assertFalse(p.fixedBands)
        assertEquals(-2f, p.gains[1], 0.01f)
        for (bad in listOf("31 0; 31 1", "31 0; Infinity 1", "31 0; typo; 100 2"))
            assertNull(AutoEqProfileParser.parse("Example", "GraphicEQ: $bad"))
    }
}
