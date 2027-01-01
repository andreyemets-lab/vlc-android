// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

/** Reads the clock of the files which most of the HLS streams are made of (MPEG-TS) */
internal object MpegTs {

    private const val PACKET_SIZE = 188
    private const val SYNC_BYTE = 0x47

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
        val first = (0 until PACKET_SIZE).firstOrNull { start ->
            start + 2 * PACKET_SIZE < size && (0..2).all { data.at(start + it * PACKET_SIZE) == SYNC_BYTE }
        } ?: return null
        var sound: Long? = null
        for (packet in first..size - PACKET_SIZE step PACKET_SIZE) {
            if (data.at(packet) != SYNC_BYTE) break
            val startsUnit = data.at(packet + 1) and 0x40 != 0
            val content = data.at(packet + 3) shr 4
            // Encrypted, or without anything but its own header
            if (!startsUnit || content and 0b1100 != 0 || content and 0b0001 == 0) continue
            val unit = packet + 4 + if (content and 0b0010 != 0) 1 + data.at(packet + 4) else 0
            if (unit + TIMED_HEADER_SIZE > packet + PACKET_SIZE) continue
            if (data.at(unit) != 0 || data.at(unit + 1) != 0 || data.at(unit + 2) != 1 || data.at(unit + 7) and 0x80 == 0) continue
            val kind = data.at(unit + 3)
            if (kind in pictures) return timeAt(data, unit + 9)
            if (sound == null && (kind in sounds || kind == PRIVATE_SOUND)) sound = timeAt(data, unit + 9)
        }
        return sound
    }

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
