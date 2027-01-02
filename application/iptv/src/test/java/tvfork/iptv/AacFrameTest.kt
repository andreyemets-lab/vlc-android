// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AacFrameTest {

    private fun contents(data: ByteArray) = AacFrame.of(data).map { frame ->
        val content = data.copyOfRange(frame.offset, frame.offset + frame.size)
        content.first().toInt() to content.size.also { assertTrue(content.all { it == content.first() }) }
    }

    @Test
    fun theyAreSeparatedByTheirHeaders() {
        val data = adtsFrame(1) + adtsFrame(2, size = 1_500) + adtsFrame(3, size = 6)
        assertEquals(listOf(1 to 200, 2 to 1_500, 3 to 6), contents(data))
        val frame = AacFrame.of(data).first()
        assertEquals(44_100, frame.rate)
        assertEquals(2, frame.channels)
        assertArrayEquals(byteArrayOf(0x12, 0x10), frame.configuration)
    }

    @Test
    fun whatIsNotWholeIsSkipped() {
        assertEquals(listOf(2 to 200), contents(adtsFrame(1).drop(50).toByteArray() + adtsFrame(2) + adtsFrame(3).dropLast(1)))
    }

    @Test
    fun theHeaderCanHaveAChecksum() {
        val frame = adtsFrame(5, size = 102)
        frame[1] = 0xF0.toByte()
        frame[7] = 0x11
        frame[8] = 0x22
        assertEquals(listOf(5 to 100), contents(frame))
    }

    @Test
    fun theOtherSoundsAreNotRead() {
        // MP3
        assertTrue(AacFrame.of(ByteArray(2_000) { (if (it % 417 == 0) 0xFF else if (it % 417 == 1) 0xFB else 0x50).toByte() }).isEmpty())
        assertTrue(AacFrame.of(ByteArray(2_000)).isEmpty())
        assertTrue(AacFrame.of(ByteArray(3) { 0xFF.toByte() }).isEmpty())
    }
}
