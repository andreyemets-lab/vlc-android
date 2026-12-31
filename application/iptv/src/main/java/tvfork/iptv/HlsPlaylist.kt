// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import java.io.IOException
import java.io.InputStream
import java.net.MalformedURLException
import java.net.URL

/**
 * Tells an episode from a live channel when both are streams made of small files (HLS). For libVLC both have a length:
 * the one of a live channel is the part which can be watched again. Only their playlist tells if they have an end.
 */
object HlsPlaylist {

    /** The files of ten minutes take a few kilobytes */
    private const val MAX_SIZE = 512 * 1024
    private const val TIMEOUT = 4_000
    private const val SIGNATURE = "#EXTM3U"

    /** The one of UTF-8, as it's read here */
    private const val BYTE_ORDER_MARK = "\u00EF\u00BB\u00BF"

    /**
     * Must only be called when the stream has stopped: many providers accept a single connection at a time.
     *
     * @param userAgent name given to the server, unless the channel has its own one
     * @return true if the stream has an end. False if it's a live channel, or if its server doesn't answer
     */
    fun isComplete(channel: IptvChannel, userAgent: String): Boolean = try {
        val name = channel.option("http-user-agent") ?: userAgent
        val referrer = channel.option("http-referrer")
        val (url, text) = read(channel.url, name, referrer)
        // The first playlist can only be the list of the qualities: they all have the same length
        val quality = text?.let { firstQuality(it) }
        hasEnd(if (quality == null) text else read(URL(url, quality).toString(), name, referrer).second)
    } catch (e: IOException) {
        false
    }

    internal fun hasEnd(playlist: String?): Boolean = playlist.orEmpty().lineSequence()
        .any { it.startsWith("#EXT-X-ENDLIST") || it.trimEnd() == "#EXT-X-PLAYLIST-TYPE:VOD" }

    /** @return the address of the first quality, null if the playlist is the one of the files */
    internal fun firstQuality(playlist: String): String? = playlist.lineSequence()
        .dropWhile { !it.startsWith("#EXT-X-STREAM-INF") }
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }

    /** @return the final address and its content, null instead of the content if it isn't a playlist */
    private fun read(address: String, userAgent: String, referrer: String?): Pair<URL, String?> {
        if (!address.isHttpUrl()) throw MalformedURLException()
        val answer = IptvDownloader.open(address, userAgent, referrer, TIMEOUT)
        return answer.url to answer.input.use { readPlaylist(it) }
    }

    private fun readPlaylist(input: InputStream): String? {
        val content = StringBuilder()
        val buffer = ByteArray(16 * 1024)
        while (content.length <= MAX_SIZE) {
            val read = input.read(buffer)
            if (read < 0) return if (isPlaylist(content)) content.toString() else null
            // Only the tags matter, they have no other characters
            content.append(String(buffer, 0, read, Charsets.ISO_8859_1))
            // Another kind of stream can have no end: only the beginning of it is read
            if (content.length >= BYTE_ORDER_MARK.length + SIGNATURE.length && !isPlaylist(content)) return null
        }
        return null
    }

    private fun isPlaylist(content: CharSequence) = content.startsWith(SIGNATURE) || content.startsWith(BYTE_ORDER_MARK + SIGNATURE)

    private fun IptvChannel.option(name: String) =
        options.firstOrNull { it.startsWith(":$name=") }?.substringAfter('=')
}
