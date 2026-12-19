package app.myspoti.engine.android

import org.junit.Assert.*
import org.junit.Test

class PackageHeaderTest {
    @Test fun blocksOnlyPackageValues() {
        val pkg = "app.revera.dev.debug"
        assertTrue(isAppPackageHeader("x-ReQuEsTeD-wItH", " $pkg ", pkg))
        assertTrue(isAppPackageHeader("X-Requested-With", "XMLHttpRequest, $pkg", pkg))
        assertFalse(isAppPackageHeader("X-Requested-With", "XMLHttpRequest", pkg))
        assertFalse(isAppPackageHeader("X-Requested-With", "$pkg.other", pkg))
        assertFalse(isAppPackageHeader("Authorization", pkg, pkg))
    }
}
