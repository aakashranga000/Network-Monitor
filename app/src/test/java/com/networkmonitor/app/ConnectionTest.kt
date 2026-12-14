package com.networkmonitor.app

import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionTest {
    @Test
    fun standaloneAndNonStandaloneBothAllowTraffic() {
        val standalone = Connection.mobile(
            TelephonyManager.NETWORK_TYPE_NR,
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED,
        )
        val nonStandalone = Connection.mobile(
            TelephonyManager.NETWORK_TYPE_LTE,
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
        )

        assertEquals(Connection.FIVE_G_SA, standalone)
        assertEquals(Connection.FIVE_G_NSA, nonStandalone)
        assertTrue(standalone.allowsInternet(allowWifi = false))
        assertTrue(nonStandalone.allowsInternet(allowWifi = false))
    }

    @Test
    fun carrierAdvancedLabelDoesNotTurnEveryLteConnectionInto5g() {
        val lte = Connection.mobile(
            TelephonyManager.NETWORK_TYPE_LTE,
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO,
        )
        val nonStandaloneAdvanced = Connection.mobile(
            TelephonyManager.NETWORK_TYPE_LTE,
            TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED,
        )

        assertEquals(Connection.LTE, lte)
        assertFalse(lte.allowsInternet(allowWifi = true))
        assertEquals(Connection.FIVE_G_NSA, nonStandaloneAdvanced)
    }

    @Test
    fun wifiExceptionDoesNotAllowOtherTransportsOrUnknownStates() {
        assertFalse(Connection.WIFI.allowsInternet(allowWifi = false))
        assertTrue(Connection.WIFI.allowsInternet(allowWifi = true))
        val disallowed = listOf(Connection.LTE, Connection.THREE_G, Connection.TWO_G,
            Connection.OTHER, Connection.UNKNOWN, Connection.UNKNOWN_MOBILE, Connection.OFFLINE)
        disallowed.forEach { connection -> assertFalse(connection.allowsInternet(allowWifi = true)) }
    }
}
