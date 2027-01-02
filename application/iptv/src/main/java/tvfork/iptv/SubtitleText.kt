// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import java.io.File
import java.io.IOException

/**
 * A file of subtitles (.srt or .vtt). Only its times are read: the rest stays as it is.
 *
 * @param content read byte by byte (ISO-8859-1), whatever the encoding of the file is
 */
class SubtitleText(content: String) {

    /** @property start in seconds */
    class Cue(val start: Double, val end: Double)

    /** They are separated by empty lines. What is before the first one is a header */
    private val blocks = content.replace("\r\n", "\n").split(separators)

    /** When there is something to read. Nothing for the other kinds of files */
    val cues: List<Cue> = blocks.mapNotNull { block -> times.find(block)?.let { cueOf(it) } }

    /** Of a file with such a content */
    val extension = if (content.startsWith("WEBVTT") || content.startsWith(BYTE_ORDER_MARK + "WEBVTT")) "vtt" else "srt"

    /** @return the same content, where each time is multiplied by [scale] and then put off by [delay], in seconds */
    fun moved(scale: Double, delay: Double): String = blocks.mapNotNull { block ->
        val line = times.find(block) ?: return@mapNotNull block
        val cue = cueOf(line)
        val end = cue.end * scale + delay
        // Before the beginning of the video
        if (end <= 0) return@mapNotNull null
        val separator = line.groupValues[4]
        block.replaceRange(line.range, "${format(cue.start * scale + delay, separator)} --> ${format(end, separator)}")
    }.joinToString("\n\n")

    /** Saves it with the times that [moved] gives */
    @Throws(IOException::class)
    fun save(file: File, scale: Double, delay: Double) = file.writeBytes(moved(scale, delay).toByteArray(Charsets.ISO_8859_1))

    companion object {

        private const val MAX_SIZE = 2 * 1024 * 1024
        private const val TIMEOUT = 10_000

        private const val TIME = """(?:(\d+):)?(\d{1,2}):(\d{2})([.,])(\d{1,3})"""
        private val times = Regex("$TIME[ \t]*-->[ \t]*$TIME")

        /** Empty lines, or only the number of the next one */
        private val separators = Regex("\n[ \t]*\n\\s*|\n(?=\\d+[ \t]*\n[ \t]*$TIME[ \t]*-->)")

        /**
         * @param userAgent name given to the server
         * @throws IOException if the server doesn't give it
         */
        @Throws(IOException::class)
        fun download(address: String, userAgent: String): SubtitleText = IptvDownloader.open(address, userAgent, timeout = TIMEOUT).input.use {
            SubtitleText(String(it.readAtMost(MAX_SIZE) ?: throw DownloadException("The file is too large"), Charsets.ISO_8859_1))
        }

        private fun cueOf(line: MatchResult) = Cue(timeOf(line.groupValues.subList(1, 6)), timeOf(line.groupValues.subList(6, 11)))

        private fun timeOf(parts: List<String>): Double {
            val (hours, minutes, seconds, _, fraction) = parts
            return (hours.toIntOrNull() ?: 0) * 3600 + minutes.toInt() * 60 + seconds.toInt() + fraction.padEnd(3, '0').toInt() / 1000.0
        }

        private fun format(time: Double, separator: String): String {
            val milliseconds = Math.round(time * 1000).coerceAtLeast(0)
            fun Long.digits(count: Int) = toString().padStart(count, '0')
            return "${(milliseconds / 3_600_000).digits(2)}:${(milliseconds / 60_000 % 60).digits(2)}:${(milliseconds / 1000 % 60).digits(2)}" +
                    "$separator${(milliseconds % 1000).digits(3)}"
        }
    }
}
