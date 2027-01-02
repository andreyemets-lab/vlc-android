// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

/** Tells what is wrong without giving the address, unlike the exceptions of Android */
internal class DownloadException(message: String) : IOException(message)

/** @property url where the content really is, once the redirections have been followed */
internal class Answer(val url: URL, val input: InputStream)

/**
 * Saves the playlists and guides to files, so that the channels are still there without network.
 *
 * The addresses often hold the user's credentials: they must never be logged or put in an error message.
 */
internal object IptvDownloader {

    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT = 15_000
    private const val READ_TIMEOUT = 30_000

    @Throws(IOException::class)
    fun download(address: String, destination: File, maxBytes: Long, userAgent: String) {
        val temporary = File("${destination.path}.tmp")
        try {
            open(address, userAgent).input.use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > maxBytes) throw DownloadException("The file is too large")
                        output.write(buffer, 0, read)
                    }
                    if (total == 0L) throw DownloadException("The file is empty")
                }
            }
            if (!temporary.renameTo(destination)) throw DownloadException("Unable to save the file")
        } finally {
            temporary.delete()
        }
    }

    /** HttpURLConnection doesn't follow the redirections between http and https by itself */
    @Throws(IOException::class)
    fun open(address: String, userAgent: String, referrer: String? = null, timeout: Int? = null): Answer {
        var url = URL(address)
        repeat(MAX_REDIRECTS + 1) {
            if (url.protocol != "http" && url.protocol != "https") throw DownloadException("Unsupported address")
            val connection = url.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = timeout ?: CONNECT_TIMEOUT
            connection.readTimeout = timeout ?: READ_TIMEOUT
            connection.setRequestProperty("User-Agent", userAgent)
            referrer?.let { connection.setRequestProperty("Referer", it) }
            when (val code = connection.responseCode) {
                in 200..299 -> return Answer(url, connection.inputStream)
                301, 302, 303, 307, 308 -> {
                    val location = connection.getHeaderField("Location")
                    connection.disconnect()
                    url = URL(url, location ?: throw DownloadException("Redirection without address"))
                }
                else -> {
                    connection.disconnect()
                    throw DownloadException("HTTP error $code")
                }
            }
        }
        throw DownloadException("Too many redirections")
    }
}

/** The mark of UTF-8 at the beginning of some files, when they are read byte by byte */
internal const val BYTE_ORDER_MARK = "\u00EF\u00BB\u00BF"

/** @return null if there is more than that */
@Throws(IOException::class)
internal fun InputStream.readAtMost(maxBytes: Int): ByteArray? {
    val content = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = read(buffer)
        if (read < 0) return content.toByteArray()
        if (content.size() + read > maxBytes) return null
        content.write(buffer, 0, read)
    }
}

/** Name of the file keeping what is at this address */
internal fun sha1(address: String) =
    MessageDigest.getInstance("SHA-1").digest(address.toByteArray()).joinToString("") { "%02x".format(it) }

/**
 * Many local playlists are still in windows-1251: it's used when the content isn't valid UTF-8.
 */
internal fun detectCharset(input: InputStream): Charset {
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    val bytes = ByteArray(64 * 1024)
    val characters = CharBuffer.allocate(bytes.size)
    // Bytes of a character cut by the end of the previous read
    var kept = 0
    while (true) {
        val read = input.read(bytes, kept, bytes.size - kept)
        val end = read < 0
        val buffer = ByteBuffer.wrap(bytes, 0, kept + read.coerceAtLeast(0))
        characters.clear()
        if (decoder.decode(buffer, characters, end).isError) return Charset.forName("windows-1251")
        if (end) return Charsets.UTF_8
        kept = buffer.remaining()
        buffer.compact()
    }
}
