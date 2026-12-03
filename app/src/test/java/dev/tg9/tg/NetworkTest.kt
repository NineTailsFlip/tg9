package dev.tg9.tg

import org.drinkless.tdlib.TdApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkTest {
    @Test
    fun kinds() {
        assertEquals(NetKind.WIFI, NetKind.of(wifi = true, cellular = false, roaming = false))
        assertEquals(NetKind.MOBILE, NetKind.of(wifi = false, cellular = true, roaming = false))
        assertEquals(NetKind.ROAMING, NetKind.of(wifi = false, cellular = true, roaming = true))
        // A VPN over Wi-Fi lists both; Wi-Fi isn't roaming however the flag reads.
        assertEquals(NetKind.WIFI, NetKind.of(wifi = true, cellular = true, roaming = true))
        assertEquals(NetKind.OTHER, NetKind.of(wifi = false, cellular = false, roaming = false))
        assertTrue(NetKind.MOBILE.isMobile)
        assertTrue(NetKind.ROAMING.isMobile)
        assertFalse(NetKind.WIFI.isMobile)
        assertFalse(NetKind.OTHER.isMobile)
        assertTrue(NetKind.MOBILE.toTd() is TdApi.NetworkTypeMobile)
        assertTrue(NetKind.ROAMING.toTd() is TdApi.NetworkTypeMobileRoaming)
        assertTrue(NetKind.NONE.toTd() is TdApi.NetworkTypeNone)
    }

    @Test
    fun capabilityUpdatesOnTheSameNetworkSendNothing() {
        val changes = NetworkChanges()
        assertEquals(NetKind.MOBILE, changes.onAvailable(100, NetKind.MOBILE))
        // Android repeats onCapabilitiesChanged on every signal-strength change: each would
        // otherwise reopen every TDLib connection.
        repeat(5) { assertNull(changes.onAvailable(100, NetKind.MOBILE)) }
        assertEquals(NetKind.MOBILE, changes.kind)
    }

    @Test
    fun anotherNetworkIsSentEvenOfTheSameKind() {
        val changes = NetworkChanges()
        changes.onAvailable(1, NetKind.WIFI)
        assertEquals(NetKind.WIFI, changes.onAvailable(2, NetKind.WIFI))
        assertEquals(NetKind.MOBILE, changes.onAvailable(3, NetKind.MOBILE))
        assertEquals(NetKind.ROAMING, changes.onAvailable(3, NetKind.ROAMING))
    }

    @Test
    fun losingTheDefaultNetworkMeansNone() {
        val changes = NetworkChanges()
        changes.onAvailable(1, NetKind.WIFI)
        changes.onAvailable(2, NetKind.MOBILE)
        // The old Wi-Fi going away after the switch changes nothing.
        assertNull(changes.onLost(1))
        assertEquals(NetKind.MOBILE, changes.kind)
        assertEquals(NetKind.NONE, changes.onLost(2))
        assertEquals(NetKind.NONE, changes.kind)
        assertNull(changes.onNone())
        // And back.
        assertEquals(NetKind.MOBILE, changes.onAvailable(2, NetKind.MOBILE))
    }

    @Test
    fun noNetworkAtStart() {
        val changes = NetworkChanges()
        assertNull(changes.kind)
        assertEquals(NetKind.NONE, changes.onNone())
        assertEquals(NetKind.WIFI, changes.onAvailable(7, NetKind.WIFI))
    }
}
