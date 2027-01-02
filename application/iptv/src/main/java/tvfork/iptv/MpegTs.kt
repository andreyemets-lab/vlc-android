// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import java.io.ByteArrayOutputStream

/** Reads the files which most of the HLS streams are made of (MPEG-TS) */
internal object MpegTs {

    private const val PACKET_SIZE = 188
    private const val SYNC_BYTE = 0x47

    private const val UNIT_START = 0x40
    private const val UNIT_HEADER_SIZE = 9

    /** From the beginning of what a packet carries to the end of its time */
    private const val TIMED_HEADER_SIZE = 14

    private val pictures = 0xE0..0xEF
    private val sounds = 0xC0..0xDF

    /** AC-3 and E-AC-3 are sent as private data */
    private const val PRIVATE_SOUND = 0xBD

    /**
     * @param data the beginning of a file
     * @return when its first picture is shown, in microseconds of its clock. The first sound if there is no picture, null if
     * it isn't such a file
     */
    fun startOf(data: ByteArray, size: Int = data.size): Long? {
        var sound: Long? = null
        forEachPacket(data, size) { packet, unit ->
            if (startsUnit(data, packet, unit) && data.at(unit + 7) and 0x80 != 0) {
                val kind = data.at(unit + 3)
                if (kind in pictures) return timeAt(data, unit + 9)
                if (sound == null && (kind in sounds || kind == PRIVATE_SOUND)) sound = timeAt(data, unit + 9)
            }
        }
        return sound
    }

    /**
     * @property start when it starts, in microseconds of the clock of the file
     * @property data as it was before it has been cut in packets
     */
    class Sound(val start: Long, val data: ByteArray)

    /** @return the first sound of a file, null if it has none. AC-3 isn't read */
    fun soundOf(data: ByteArray): Sound? {
        var start: Long? = null
        var stream = -1
        val sound = ByteArrayOutputStream(data.size / 4)
        forEachPacket(data, data.size) { packet, content ->
            val id = data.at(packet + 1) and 0x1F shl 8 or data.at(packet + 2)
            val end = packet + PACKET_SIZE
            if (startsUnit(data, packet, content) && data.at(content + 3) in sounds && (stream == -1 || stream == id)) {
                if (start == null && data.at(content + 7) and 0x80 != 0) start = timeAt(data, content + 9)
                stream = id
                val first = content + UNIT_HEADER_SIZE + data.at(content + 8)
                if (first < end) sound.write(data, first, end - first)
            } else if (id == stream && data.at(packet + 1) and UNIT_START == 0) {
                sound.write(data, content, end - content)
            }
        }
        return start?.let { Sound(it, sound.toByteArray()) }
    }

    /** @param action gets the position of each packet which isn't encrypted, and the one of what it carries */
    private inline fun forEachPacket(data: ByteArray, size: Int, action: (Int, Int) -> Unit) {
        val first = (0 until PACKET_SIZE).firstOrNull { start ->
            start + 2 * PACKET_SIZE < size && (0..2).all { data.at(start + it * PACKET_SIZE) == SYNC_BYTE }
        } ?: return
        for (packet in first..size - PACKET_SIZE step PACKET_SIZE) {
            if (data.at(packet) != SYNC_BYTE) break
            val flags = data.at(packet + 3) shr 4
            if (flags and 0b1100 != 0 || flags and 0b0001 == 0) continue
            val content = packet + 4 + if (flags and 0b0010 != 0) 1 + data.at(packet + 4) else 0
            if (content < packet + PACKET_SIZE) action(packet, content)
        }
    }

    private fun startsUnit(data: ByteArray, packet: Int, content: Int) = data.at(packet + 1) and UNIT_START != 0 &&
            content + TIMED_HEADER_SIZE <= packet + PACKET_SIZE &&
            data.at(content) == 0 && data.at(content + 1) == 0 && data.at(content + 2) == 1

    /** It has 33 bits, in groups separated by markers. The clock has 90 000 ticks per second */
    private fun timeAt(data: ByteArray, position: Int): Long {
        val ticks = (data.at(position).toLong() shr 1 and 0x7 shl 30) or
                (data.at(position + 1).toLong() shl 22) or
                (data.at(position + 2).toLong() shr 1 shl 15) or
                (data.at(position + 3).toLong() shl 7) or
                (data.at(position + 4).toLong() shr 1)
        return ticks * 100 / 9
    }

    private fun ByteArray.at(index: Int) = this[index].toInt() and 0xFF
}
