package app.myspoti.host.android

import org.junit.Assert.*
import org.junit.Test

class GeckoScopePolicyTest {
    @Test fun distinctNamespacesAndOwners() {
        assertNotEquals(GeckoScopePolicy.key("spotify", "Default"), GeckoScopePolicy.key("extension-auth", "Default"))
        assertNotEquals(GeckoScopePolicy.key("spotify", "Default"), GeckoScopePolicy.key("spotify", "account-1"))
        assertNotEquals(GeckoScopePolicy.key("extension-auth", "a/b"), GeckoScopePolicy.key("extension-auth", "a_b"))
        assertEquals(GeckoScopePolicy.key("spotify", "Default"), GeckoScopePolicy.key("spotify", "Default"))
    }
    @Test fun rejectsUnsafeNavigation() {
        listOf("http://example.org", "file:///etc/passwd", "intent://test", "javascript:alert(1)", "https://user@example.org/", "about:blank", "https:/oops", "").forEach { assertFalse(it, GeckoScopePolicy.webUrl(it)) }
        listOf("https://example.org", "HTTPS://example.org/path?q=1", "https://example.org:443/").forEach { assertTrue(it, GeckoScopePolicy.webUrl(it)) }
    }
}
