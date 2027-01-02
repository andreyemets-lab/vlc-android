// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertArrayEquals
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

/**
 * A unit as big as needed, cut in packets.
 *
 * @param program what tells its packets from the ones of the other units: 256 for [tsPacket]
 */
internal fun tsPackets(kind: Int, time: Long, content: ByteArray, program: Int = 0x101): List<ByteArray> {
    // The header is the same, except for the program
    val unit = tsPacket(kind, time).copyOfRange(4, 4 + 14) + content
    return unit.toList().chunked(184).mapIndexed { index, part ->
        val padding = 184 - part.size
        val start = listOf(0x47, (if (index == 0) 0x40 else 0) or (program shr 8), program and 0xFF, if (padding > 0) 0x30 else 0x10) +
                if (padding > 0) listOf(padding - 1) + List(padding - 1) { if (it == 0) 0 else 0xFF } else emptyList()
        (start.map { it.toByte() } + part).toByteArray()
    }
}

/** A sound of the most common kind (AAC of 44 100 Hz, two channels) in which each part has this content, repeated */
internal fun adtsFrame(content: Int, size: Int = 200): ByteArray {
    val total = size + 7
    return listOf(0xFF, 0xF1, 0x50, 0x80 or (total shr 11), total shr 3 and 0xFF, total and 7 shl 5 or 0x1F, 0xFC).map { it.toByte() }.toByteArray() +
            ByteArray(size) { content.toByte() }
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
    fun theSoundIsPutTogether() {
        val first = ByteArray(500) { it.toByte() }
        val second = ByteArray(170) { (it * 3).toByte() }
        val pictures = tsPackets(picture, 128_090, ByteArray(600) { 0x47 }, program = 0x100)
        val sounds = tsPackets(sound, 126_000, first) + tsPackets(sound, 130_000, second)
        // Another language: only the first one is read
        val others = tsPackets(0xC1, 90_000, ByteArray(400), program = 0x102)
        val packets = listOf(table) + pictures.take(2) + sounds.take(1) + others + pictures.drop(2) + sounds.drop(1) + table
        val found = MpegTs.soundOf(packets.fold(ByteArray(0)) { all, it -> all + it })!!
        assertEquals(1_400_000L, found.start)
        assertArrayEquals(first + second, found.data)
    }

    @Test
    fun aFileCanHaveNoSound() {
        assertNull(MpegTs.soundOf(tsPackets(picture, 128_090, ByteArray(900)).fold(ByteArray(0)) { all, it -> all + it }))
        // AC-3
        assertNull(MpegTs.soundOf(tsPackets(0xBD, 128_090, ByteArray(900)).fold(ByteArray(0)) { all, it -> all + it }))
        assertNull(MpegTs.soundOf("<html></html>".repeat(100).toByteArray()))
    }

    @Test
    fun otherFilesAreNotRead() {
        assertNull(MpegTs.startOf(ByteArray(0)))
        assertNull(MpegTs.startOf(ByteArray(4096)))
        assertNull(MpegTs.startOf("<html>GGGG</html>".repeat(200).toByteArray()))
        assertNull(MpegTs.startOf(ByteArray(188) { 0x47 }))
    }
}
