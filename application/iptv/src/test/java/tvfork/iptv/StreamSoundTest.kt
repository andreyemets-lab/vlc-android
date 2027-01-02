// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import kotlin.math.roundToLong

class StreamSoundTest {

    /** 43 parts last one second, less 1.5 ms */
    private fun file(start: Double, content: Int): ByteArray {
        val sound = (1..43).fold(ByteArray(0)) { all, _ -> all + adtsFrame(content) }
        val time = (start * 90_000).roundToLong()
        val packets = tsPackets(0xE0, time + 4_000, ByteArray(300)) + tsPackets(0xC0, time, sound, program = 0x102)
        return packets.fold(ByteArray(0)) { all, it -> all + it }
    }

    private fun readAll(sound: StreamSound) = generateSequence { sound.next() }.map { it.data[it.frames.last().offset].toInt() to it.frames.size }.toList()

    @Test
    fun theFilesAreReadOneAfterTheOther() {
        val asked = ArrayList<String>()
        val sound = StreamSound(listOf("1.4", "2.4", "3.4")) { asked.add(it); file(it.toDouble(), asked.size) }
        val first = sound.next()!!
        assertEquals(1_400_000L, first.start)
        assertEquals(listOf("1.4"), asked)
        assertEquals(listOf(2 to 43, 3 to 43), readAll(sound))
        assertNull(sound.next())
    }

    @Test
    fun aFileIsAskedTwice() {
        var failures = 1
        val sound = StreamSound(listOf("1", "2")) { if (it == "2" && failures-- > 0) throw IOException() else file(it.toDouble(), 1) }
        assertEquals(2, readAll(sound).size)
        val lost = StreamSound(listOf("1", "2", "3")) { if (it == "2") throw IOException() else file(it.toDouble(), 1) }
        assertEquals(1, readAll(lost).size)
    }

    @Test
    fun itEndsWhereTheClockIsAnotherOne() {
        assertEquals(2, readAll(StreamSound(listOf("1", "2", "0", "1")) { file(it.toDouble(), 1) }).size)
        assertEquals(2, readAll(StreamSound(listOf("1", "2", "4")) { file(it.toDouble(), 1) }).size)
    }

    @Test
    fun theOtherFilesHaveNoSound() {
        assertNull(StreamSound(listOf("a")) { "<html></html>".repeat(100).toByteArray() }.next())
        assertNull(StreamSound(listOf("a")) { tsPackets(0xC0, 90_000, ByteArray(2_000)).fold(ByteArray(0)) { all, it -> all + it } }.next())
        assertNull(StreamSound(emptyList()) { ByteArray(0) }.next())
    }
}
