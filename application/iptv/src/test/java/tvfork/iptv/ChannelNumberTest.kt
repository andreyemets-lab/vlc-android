// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelNumberTest {

    private val number = ChannelNumber()

    @Test
    fun waitsForTheNextDigitOnlyIfThereCanBeOne() {
        // With 43 channels, 4 can become 40 to 43 and 5 can't become anything
        assertFalse(number.add(4, 43))
        assertTrue(number.add(3, 43))
        assertEquals(43, number.value)
        number.clear()
        assertTrue(number.isEmpty)
        assertTrue(number.add(5, 43))
        assertEquals(5, number.value)
    }

    @Test
    fun theLastNumberWithMoreDigitsIsReachable() {
        assertFalse(number.add(1, 10))
        assertTrue(number.add(0, 10))
        assertEquals(10, number.value)
    }

    @Test
    fun aNumberAboveTheLastOneIsComplete() {
        assertFalse(number.add(4, 43))
        assertTrue(number.add(9, 43))
        assertEquals(49, number.value)
        number.clear()
        assertTrue(number.add(7, 3))
        assertEquals(7, number.value)
    }

    @Test
    fun longNumbers() {
        assertFalse(number.add(1, 12_000))
        assertFalse(number.add(2, 12_000))
        assertFalse(number.add(0, 12_000))
        assertFalse(number.add(0, 12_000))
        assertTrue(number.add(0, 12_000))
        assertEquals(12_000, number.value)
    }
}
