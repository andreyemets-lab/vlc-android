// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

/**
 * A part of a sound in AAC, as the streams have it: each one has a header (ADTS).
 *
 * @property offset where it is in the data, after its header
 */
class AacFrame(val offset: Int, val size: Int, private val profile: Int, private val frequency: Int, val channels: Int) {

    val rate: Int get() = RATES[frequency]

    /** What a decoder has to know before the first one (AudioSpecificConfig) */
    val configuration: ByteArray
        get() {
            val bits = (profile + 1 shl 11) or (frequency shl 7) or (channels shl 3)
            return byteArrayOf((bits shr 8).toByte(), bits.toByte())
        }

    companion object {

        /** In samples of each channel */
        const val LENGTH = 1024

        private val RATES = intArrayOf(96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000, 22_050, 16_000, 12_000, 11_025, 8_000, 7_350)
        private const val HEADER_SIZE = 7

        /** @return the whole ones. Nothing for the other kinds of sounds */
        fun of(data: ByteArray): List<AacFrame> {
            val frames = ArrayList<AacFrame>()
            var position = 0
            while (position + HEADER_SIZE <= data.size) {
                // The layer tells it from MP3, which starts in the same way
                val isHeader = data.at(position) == 0xFF && data.at(position + 1) and 0xF6 == 0xF0
                val size = data.at(position + 3) and 0x3 shl 11 or (data.at(position + 4) shl 3) or (data.at(position + 5) shr 5)
                val header = if (data.at(position + 1) and 1 == 0) HEADER_SIZE + 2 else HEADER_SIZE
                val frequency = data.at(position + 2) shr 2 and 0xF
                if (!isHeader || size <= header || frequency !in RATES.indices) {
                    position++
                    continue
                }
                if (position + size > data.size) break
                val channels = data.at(position + 2) and 1 shl 2 or (data.at(position + 3) shr 6)
                frames.add(AacFrame(position + header, size - header, data.at(position + 2) shr 6, frequency, channels))
                position += size
            }
            return frames
        }

        private fun ByteArray.at(index: Int) = this[index].toInt() and 0xFF
    }
}
