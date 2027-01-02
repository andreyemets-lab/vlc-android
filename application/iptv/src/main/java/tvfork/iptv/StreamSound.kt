// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import java.io.IOException
import kotlin.math.abs

/**
 * The sound of a stream, read file after file, see [HlsPlaylist.soundOf].
 *
 * @param files their addresses
 * @param read gives the content of one of them
 */
class StreamSound internal constructor(files: List<String>, private val read: (String) -> ByteArray) {

    /**
     * @property start when it starts, in microseconds of the clock of the stream
     * @property frames where they are in [data]
     */
    class Part(val start: Long, val data: ByteArray, val frames: List<AacFrame>) {
        internal val end: Long get() = start + frames.size * AacFrame.LENGTH * 1_000_000L / frames.first().rate
    }

    private val remaining = files.iterator()
    private var size = 0L
    private var end: Long? = null

    /** @return what follows, null at the end of the stream or when nothing more can be read */
    fun next(): Part? {
        if (!remaining.hasNext() || size > MAX_SIZE) return null
        val file = remaining.next()
        val content = readOrNull(file) ?: readOrNull(file) ?: return null
        size += content.size
        val sound = MpegTs.soundOf(content) ?: return null
        val part = Part(sound.start, sound.data, AacFrame.of(sound.data).ifEmpty { return null })
        // Something else has been put in the stream, or is missing: what follows wouldn't be at its place
        if (abs(part.start - (end ?: part.start)) > MAX_GAP) return null
        end = part.end
        return part
    }

    private fun readOrNull(file: String): ByteArray? = try {
        read(file)
    } catch (e: IOException) {
        null
    }

    private companion object {
        /** Ten minutes have 50 MB in the lowest quality */
        private const val MAX_SIZE = 120L * 1024 * 1024
        private const val MAX_GAP = 250_000L
    }
}
