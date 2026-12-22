// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

class PhonePortTest {

    private var waited = 0L
    private fun choose(isFree: (Int) -> Boolean) = PhonePort.choose(isFree) { waited += it }

    @Test
    fun theSamePortIsUsedEachTime() {
        assertEquals(8877, choose { true })
        assertEquals(0, waited)
    }

    @Test
    fun theOldServerHasTimeToStop() {
        assertEquals(8877, choose { waited >= 1000 })
    }

    @Test
    fun anotherApplicationKeepsItsPort() {
        assertEquals(8878, choose { it != 8877 })
        assertTrue(waited in 1000..5000)
        assertNull(choose { false })
    }

    @Test
    fun aTakenPortIsSeen() {
        val port = PhonePort.choose()!!
        ServerSocket(port).use { assertTrue(PhonePort.choose(wait = {})!! > port) }
    }
}
