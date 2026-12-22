// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.diagnostics

/**
 * Removes the addresses from a text about to leave the TV: the ones of the channels hold the credentials given by the
 * provider. Their parts are removed too, as the log can have them alone.
 *
 * @param lists the addresses of the channel lists and of the guides
 * @param channels the ones of the channels
 */
class Secrets(lists: Iterable<String>, channels: Iterable<String>) {

    private val parts = HashSet<String>()

    init {
        lists.forEach { address -> partsOf(address).forEach { parts.add(it) } }
        val channelParts = HashSet<String>()
        channels.forEach { address ->
            partsOf(address).toSet().forEach { part ->
                // The numbers of the channels are only there once, unlike the credentials. Hiding them would hide many
                // other numbers of the text
                val isSecret = part.length >= WORD_LENGTH && part.any { it.isLetter() }
                if (isSecret || !channelParts.add(part)) parts.add(part)
            }
        }
    }

    fun hide(text: String): String = text
        .replace(address) { "${it.groupValues[1]}://$HIDDEN" }
        .replace(ipAddress) { if (isLocal(it.groupValues[1].toInt(), it.groupValues[2].toInt())) it.value else HIDDEN }
        .replace(part) {
            val end = it.value.trimEnd('.')
            if (end in parts) HIDDEN + it.value.substring(end.length) else it.value
        }

    private fun partsOf(address: String): Sequence<String> =
        part.findAll(address.substringAfter("://")).map { it.value }.filter { it.length >= MIN_LENGTH && it.lowercase() !in commonWords }

    /** The ones of the home network tell nothing about the provider */
    private fun isLocal(first: Int, second: Int) =
        first == 10 || first == 127 || first == 0 || (first == 192 && second == 168) || (first == 172 && second in 16..31)

    private companion object {
        const val HIDDEN = "…"
        const val MIN_LENGTH = 3
        const val WORD_LENGTH = 5
        val address = Regex("""\b([a-zA-Z][a-zA-Z0-9+.-]*)://[^\s"'<>]+""")
        val ipAddress = Regex("""(?<![\w.])(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}(?![\w.])""")

        /** A host, a name of the path, or a parameter: they are between the characters which aren't here */
        val part = Regex("""[\p{L}\p{N}._~%$!*+-]+""")

        /** They are in many addresses, and keep the text readable */
        val commonWords = setOf(
            "live", "stream", "streams", "channel", "channels", "play", "video", "index", "playlist", "list", "iptv", "epg", "guide",
            "index.m3u8", "playlist.m3u8", "mono.m3u8", "video.m3u8", "get.php", "username", "password", "user", "pass", "token",
            "type", "output", "m3u", "m3u8", "m3u_plus", "mpegts", "hls", "http", "https", "www"
        )
    }
}
