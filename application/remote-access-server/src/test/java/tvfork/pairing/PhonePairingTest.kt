// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class PhonePairingTest {

    @After
    fun close() = PhonePairing.close()

    @Test
    fun onlyTheShownCodeIsAccepted() {
        assertFalse(PhonePairing.accepts(""))
        val code = PhonePairing.open(now = 0)
        assertEquals(32, code.length)
        assertTrue(PhonePairing.accepts(code, now = 1))
        assertFalse(PhonePairing.accepts(null, now = 1))
        assertFalse(PhonePairing.accepts("", now = 1))
        assertFalse(PhonePairing.accepts(code.dropLast(1), now = 1))
        assertFalse(PhonePairing.accepts(code + "0", now = 1))
    }

    @Test
    fun aCodeExpires() {
        val code = PhonePairing.open(now = 0)
        assertTrue(PhonePairing.accepts(code, now = 10 * 60_000L - 1))
        assertFalse(PhonePairing.accepts(code, now = 10 * 60_000L))
    }

    @Test
    fun aNewCodeReplacesThePreviousOne() {
        val first = PhonePairing.open(now = 0)
        val second = PhonePairing.open(now = 0)
        assertNotEquals(first, second)
        assertFalse(PhonePairing.accepts(first, now = 1))
        assertTrue(PhonePairing.accepts(second, now = 1))
        PhonePairing.close()
        assertFalse(PhonePairing.accepts(second, now = 1))
    }

    @Test
    fun theLocalNetworkAddressIsChosen() {
        fun choose(vararg addresses: String) = PhonePairing.chooseAddress(addresses.map { InetAddress.getByName(it) })?.hostAddress
        assertEquals("192.168.1.20", choose("fe80::1", "10.8.0.2", "192.168.1.20"))
        assertEquals("10.0.0.5", choose("8.8.8.8", "10.0.0.5"))
        assertNull(choose("fe80::1", "8.8.8.8"))
    }
}
