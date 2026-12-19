package app.myspoti.host.android

import org.junit.Assert.*
import org.junit.Test

class BrowserLanguageTest {
    @Test fun retainsLocaleOrderAndValidWeights() {
        assertEquals("fr-CH,fr;q=0.9,en;q=0.8", BrowserLanguage.header(listOf("fr-CH", "fr", "en")))
        assertEquals("en", BrowserLanguage.header(listOf("", "en")))
        assertFalse(BrowserLanguage.header(List(12) { "l$it" }).contains(";q=0.0"))
    }
}
