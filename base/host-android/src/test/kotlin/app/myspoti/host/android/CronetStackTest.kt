package app.myspoti.host.android

import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GooglePlayServicesNotAvailableException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CronetStackTest {
    @Test fun aPhoneWithoutPlayServicesIsToldApart() {
        for (code in listOf(ConnectionResult.SERVICE_MISSING, ConnectionResult.SERVICE_DISABLED, ConnectionResult.SERVICE_INVALID))
            assertTrue(CronetStack.saysNoPlayServices(GooglePlayServicesNotAvailableException(code)))
    }

    @Test fun anotherFailureIsNotTakenForIt() {
        assertFalse(CronetStack.saysNoPlayServices(GooglePlayServicesNotAvailableException(ConnectionResult.INTERNAL_ERROR)))
        assertFalse(CronetStack.saysNoPlayServices(java.io.IOException("no native provider")))
        assertFalse(CronetStack.saysNoPlayServices(null))
    }
}
