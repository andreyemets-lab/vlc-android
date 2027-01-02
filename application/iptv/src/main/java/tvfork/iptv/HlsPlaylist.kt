// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import java.io.IOException
import java.io.InputStream
import java.net.MalformedURLException
import java.net.URL

/**
 * What libVLC doesn't tell about the streams made of small files (HLS): their playlists have it.
 */
object HlsPlaylist {

    /** The files of ten minutes take a few kilobytes */
    private const val MAX_SIZE = 512 * 1024
    private const val TIMEOUT = 4_000

    /** The time of the first picture is at the beginning of its file */
    private const val BEGINNING_SIZE = 64 * 1024
    private const val SIGNATURE = "#EXTM3U"

    /** A file has a few seconds of the stream */
    private const val MAX_FILE_SIZE = 16 * 1024 * 1024

    private val bandwidth = Regex("[:,]\\s*BANDWIDTH=(\\d+)")

    /**
     * Tells an episode from a live channel. For libVLC both have a length: the one of a live channel is the part which can be
     * watched again.
     *
     * Must only be called when the stream has stopped: many providers accept a single connection at a time.
     *
     * @param userAgent name given to the server, unless the channel has its own one
     * @return true if the stream has an end. False if it's a live channel, or if its server doesn't answer
     */
    fun isComplete(channel: IptvChannel, userAgent: String): Boolean = try {
        hasEnd(readFiles(channel, userAgent).second)
    } catch (e: IOException) {
        false
    }

    /**
     * The files of a stream have their own clock: it starts at 1.4 s with the most common programs, at 10 s with others.
     * libVLC follows it, whereas the clock of the subtitles which come from somewhere else starts with the video: without this
     * delay, they are shown too early.
     *
     * @param userAgent name given to the server, unless the channel has its own one
     * @return when the first picture is shown, in microseconds of this clock. 0 for the other kinds of files and for the encrypted
     * ones, null if the server doesn't answer
     */
    fun startOf(channel: IptvChannel, userAgent: String): Long? = try {
        val (url, playlist) = readFiles(channel, userAgent)
        val file = playlist?.let { firstFile(it) }
        if (file == null) 0L else open(URL(url, file).toString(), channel, userAgent).input.use { input ->
            val data = ByteArray(BEGINNING_SIZE)
            var size = 0
            while (size < data.size) {
                val read = input.read(data, size, data.size - size)
                if (read < 0) break
                size += read
            }
            MpegTs.startOf(data, size) ?: 0L
        }
    } catch (e: IOException) {
        null
    }

    /**
     * Gives the sound of a stream without playing it. All the qualities have the same one: it's taken from the smallest files.
     *
     * @param userAgent name given to the server, unless the channel has its own one
     * @return null if the files of this stream can't be read
     */
    fun soundOf(channel: IptvChannel, userAgent: String): StreamSound? = try {
        val (url, playlist) = readFiles(channel, userAgent, ::smallestQuality)
        playlist?.let { files(it) }?.let { files ->
            StreamSound(files) { file ->
                open(URL(url, file).toString(), channel, userAgent).input.use { it.readAtMost(MAX_FILE_SIZE) } ?: throw DownloadException("The file is too large")
            }
        }
    } catch (e: IOException) {
        null
    }

    /**
     * @param choose gives the address of one of the qualities: they have the same length and the same clock
     * @return address and content of the playlist of the files
     */
    private fun readFiles(channel: IptvChannel, userAgent: String, choose: (String) -> String? = ::firstQuality): Pair<URL, String?> {
        val first = read(channel.url, channel, userAgent)
        val quality = first.second?.let { choose(it) } ?: return first
        return read(URL(first.first, quality).toString(), channel, userAgent)
    }

    internal fun hasEnd(playlist: String?): Boolean = playlist.orEmpty().lineSequence()
        .any { it.startsWith("#EXT-X-ENDLIST") || it.trimEnd() == "#EXT-X-PLAYLIST-TYPE:VOD" }

    /** @return the address of the first quality, null if the playlist is the one of the files */
    internal fun firstQuality(playlist: String): String? = addressesAfter("#EXT-X-STREAM-INF", playlist).firstOrNull()?.second

    /** @return the address of the quality which needs the slowest connection, null if the playlist is the one of the files */
    internal fun smallestQuality(playlist: String): String? = addressesAfter("#EXT-X-STREAM-INF", playlist)
        .minByOrNull { (tag, _) -> bandwidth.find(tag)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE }?.second

    /** @return the address of the first file, null if its content can't be read: encrypted, or in fragments of another kind (MP4) */
    internal fun firstFile(playlist: String): String? = if (isReadable(playlist)) addressesAfter("#EXTINF", playlist).firstOrNull()?.second else null

    /** @return the addresses of the files, null if their content can't be read, see [firstFile], or if they aren't separated */
    internal fun files(playlist: String): List<String>? =
        if (isReadable(playlist) && "#EXT-X-BYTERANGE" !in playlist) addressesAfter("#EXTINF", playlist).map { it.second } else null

    private fun isReadable(playlist: String) =
        playlist.lineSequence().none { it.startsWith("#EXT-X-MAP") || it.startsWith("#EXT-X-KEY") && "METHOD=NONE" !in it }

    /** @return each line having this [tag], with the address which follows it */
    private fun addressesAfter(tag: String, playlist: String): List<Pair<String, String>> {
        val addresses = ArrayList<Pair<String, String>>()
        var last: String? = null
        for (line in playlist.lineSequence().map { it.trim() }) {
            if (line.startsWith(tag)) last = line
            else if (line.isNotEmpty() && !line.startsWith("#")) {
                last?.let { addresses.add(it to line) }
                last = null
            }
        }
        return addresses
    }

    private fun open(address: String, channel: IptvChannel, userAgent: String): Answer {
        if (!address.isHttpUrl()) throw MalformedURLException()
        return IptvDownloader.open(address, channel.option("http-user-agent") ?: userAgent, channel.option("http-referrer"), TIMEOUT)
    }

    /** @return the final address and its content, null instead of the content if it isn't a playlist */
    private fun read(address: String, channel: IptvChannel, userAgent: String): Pair<URL, String?> {
        val answer = open(address, channel, userAgent)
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
