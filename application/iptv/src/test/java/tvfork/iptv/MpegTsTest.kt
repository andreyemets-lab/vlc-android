// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** @param time in ticks of 1/90000 s, null for a unit which doesn't tell it */
internal fun tsPacket(kind: Int, time: Long?, padding: Int = 0, isStart: Boolean = true, isEncrypted: Boolean = false): ByteArray {
    val content = (if (padding > 0) 0x30 else 0x10) or (if (isEncrypted) 0x80 else 0)
    val header = listOf(0x47, if (isStart) 0x41 else 0x01, 0x00, content) + if (padding > 0) listOf(padding - 1) + List(padding - 1) { 0xFF } else emptyList()
    val timed = if (time == null) listOf(0x80, 0x00, 0x00) else listOf(0x80, 0x80, 0x05,
        0x21 or (time shr 30 and 0x7 shl 1).toInt(), (time shr 22 and 0xFF).toInt(), 0x01 or (time shr 15 and 0x7F shl 1).toInt(),
        (time shr 7 and 0xFF).toInt(), 0x01 or (time and 0x7F shl 1).toInt())
    val bytes = header + listOf(0x00, 0x00, 0x01, kind, 0x00, 0x00) + timed
    return ByteArray(188) { (bytes.getOrNull(it) ?: 0xFF).toByte() }
}

class MpegTsTest {

    private val picture = 0xE0
    private val sound = 0xC0

    /** The list of the programmes, which has no time */
    private val table = tsPacket(0x00, null, isStart = false)

    private fun startOf(vararg packets: ByteArray) = MpegTs.startOf(packets.fold(ByteArray(0)) { all, it -> all + it })

    @Test
    fun theFirstPictureTellsTheTime() {
        assertEquals(1_423_222L, startOf(table, table, tsPacket(sound, 126_000), tsPacket(picture, 128_090), tsPacket(picture, 131_690)))
        assertEquals(10_000_000L, startOf(tsPacket(picture, 900_000, padding = 8), table, table))
        assertEquals(0L, startOf(tsPacket(picture, 0), table, table))
    }

    @Test
    fun allTheBitsOfTheTimeAreRead() {
        for (time in listOf(1L, 0x7FL, 0x80L, 0x7FFFL, 0x8000L, 0x3FFFFFFFL, 0x40000000L, 0x1_5555_5555L, 0x1_FFFF_FFFFL))
            assertEquals(time * 100 / 9, startOf(tsPacket(picture, time), table, table))
    }

    @Test
    fun theSoundIsUsedWithoutPicture() {
        assertEquals(1_400_000L, startOf(table, tsPacket(sound, 126_000), tsPacket(sound, 130_000)))
        assertEquals(1_400_000L, startOf(table, tsPacket(0xBD, 126_000), table))
    }

    @Test
    fun whatTellsNoTimeIsSkipped() {
        assertEquals(2_000_000L, startOf(tsPacket(picture, null), tsPacket(picture, 90_000, isStart = false),
            tsPacket(picture, 90_000, isEncrypted = true), tsPacket(0xBF, 90_000), tsPacket(picture, 90_000, padding = 180), tsPacket(picture, 180_000)))
        assertNull(startOf(table, table, table))
    }

    @Test
    fun theFileCanStartInTheMiddleOfAPacket() {
        val data = tsPacket(picture, 90_000).drop(50).toByteArray() + tsPacket(picture, 180_000) + table + table
        assertEquals(2_000_000L, MpegTs.startOf(data))
        // Only a part of the buffer has been read
        assertNull(MpegTs.startOf(data, 300))
    }

    @Test
    fun otherFilesAreNotRead() {
        assertNull(MpegTs.startOf(ByteArray(0)))
        assertNull(MpegTs.startOf(ByteArray(4096)))
        assertNull(MpegTs.startOf("<html>GGGG</html>".repeat(200).toByteArray()))
        assertNull(MpegTs.startOf(ByteArray(188) { 0x47 }))
    }
}
