// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import java.io.BufferedReader
import java.net.URI
import java.net.URLDecoder

data class M3uPlaylist(val channels: List<IptvChannel>, val epgUrls: List<String>)

/**
 * Reads the extended M3U playlists used by the IPTV providers.
 */
object M3uParser {

    /**
     * The playlists come from the network: only the options needed to open a stream are accepted,
     * as others could make libVLC write files or open other resources.
     */
    private val allowedOptions = setOf("http-user-agent", "http-referrer", "network-caching")
    private const val SUBTITLES_OPTION = "sub-file"

    private val guideAttributes = listOf("url-tvg", "x-tvg-url", "tvg-url")
    private val attributeRegex = Regex("""([\w-]+)=(?:"([^"]*)"|([^\s",]+))""")
    private val schemeRegex = Regex("""^[a-zA-Z][a-zA-Z0-9+.-]*://.+""")

    /**
     * @param playlistUrl address of the playlist, used to resolve relative addresses
     * @param defaultName channel name to use when the address is a stream and not a channel list
     */
    fun parse(reader: BufferedReader, playlistUrl: String? = null, defaultName: String = ""): M3uPlaylist {
        val channels = ArrayList<IptvChannel>()
        val epgUrls = LinkedHashSet<String>()
        var pending = PendingChannel()

        reader.lineSequence().forEach { rawLine ->
            val line = rawLine.trim().removePrefix("\uFEFF").trim()
            when {
                line.isEmpty() -> Unit
                // An HLS stream is an M3U file too: the address is the channel itself
                line.startsWith("#EXT-X-") ->
                    return M3uPlaylist(singleStream(playlistUrl, defaultName), emptyList())
                line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    val attributes = readAttributes(line)
                    guideAttributes.mapNotNull { attributes[it] }
                        .flatMap { it.split(',') }
                        .map { it.trim() }
                        .filterTo(epgUrls) { it.isHttpUrl() }
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> pending.readInfo(line)
                line.startsWith("#EXTGRP:", ignoreCase = true) -> pending.group = line.substringAfter(':').trim()
                line.startsWith("#EXTVLCOPT:", ignoreCase = true) ->
                    pending.addOption(line.substringAfter(':').substringBefore('=').trim(), line.substringAfter('=', "").trim())
                line.startsWith("#") -> Unit
                else -> {
                    pending.toChannel(line, playlistUrl)?.let { channels.add(it) }
                    pending = PendingChannel()
                }
            }
        }
        return M3uPlaylist(channels, epgUrls.toList())
    }

    private fun singleStream(playlistUrl: String?, defaultName: String): List<IptvChannel> {
        if (playlistUrl == null) return emptyList()
        return listOf(IptvChannel(name = defaultName.ifBlank { nameFromUrl(playlistUrl) }, url = playlistUrl))
    }

    private fun readAttributes(text: String): Map<String, String> =
        attributeRegex.findAll(text).associate { match ->
            match.groupValues[1].lowercase() to match.groupValues[2].ifEmpty { match.groupValues[3] }.trim()
        }

    /** The title is after the first comma which isn't in a quoted attribute. */
    private fun titleStart(line: String): Int {
        var quoted = false
        line.forEachIndexed { index, char ->
            if (char == '"') quoted = !quoted
            else if (char == ',' && !quoted) return index + 1
        }
        // Unbalanced quotes: the title has no way to be separated properly, take the end of the line
        return if (quoted) line.lastIndexOf(',') + 1 else -1
    }

    private fun nameFromUrl(url: String) =
        url.substringBefore('?').trimEnd('/').substringAfterLast('/').ifEmpty { url }

    private fun resolve(address: String, playlistUrl: String?): String? = when {
        schemeRegex.matches(address) -> address
        playlistUrl == null -> null
        else -> runCatching { URI(playlistUrl).resolve(address).toString() }.getOrNull()?.takeIf { schemeRegex.matches(it) }
    }

    private class PendingChannel {
        var title = ""
        var group = ""
        val subtitles = ArrayList<String>()
        var attributes: Map<String, String> = emptyMap()
        val options = LinkedHashMap<String, String>()

        /** Some playlists put the group or the options before the EXTINF line: they are kept */
        fun readInfo(line: String) {
            val start = titleStart(line)
            attributes = readAttributes(if (start > 0) line.substring(0, start) else line)
            title = if (start > 0) line.substring(start).trim() else ""
        }

        fun addOption(name: String, value: String) {
            val key = name.lowercase().removePrefix(":")
            if (key in allowedOptions && value.isNotEmpty()) options[key] = value
            if (key == SUBTITLES_OPTION && value.isHttpUrl()) subtitles.add(value)
        }

        fun toChannel(line: String, playlistUrl: String?): IptvChannel? {
            // Kodi style: address|User-Agent=...&Referer=...
            val url = resolve(line.substringBefore('|').trim(), playlistUrl) ?: return null
            line.substringAfter('|', "").split('&').forEach { header ->
                val value = runCatching { URLDecoder.decode(header.substringAfter('=', ""), "UTF-8") }.getOrDefault("")
                when (header.substringBefore('=').trim().lowercase()) {
                    "user-agent" -> addOption("http-user-agent", value)
                    "referer", "referrer" -> addOption("http-referrer", value)
                }
            }
            attributes["user-agent"]?.let { addOption("http-user-agent", it) }
            val tvgName = attributes["tvg-name"].nullIfBlank()
            return IptvChannel(
                name = title.ifBlank { tvgName ?: nameFromUrl(url) },
                url = url,
                group = attributes["group-title"].nullIfBlank() ?: group,
                logo = attributes["tvg-logo"].nullIfBlank()?.takeIf { it.isHttpUrl() },
                tvgId = attributes["tvg-id"].nullIfBlank(),
                tvgName = tvgName,
                isRadio = attributes["radio"].equals("true", ignoreCase = true),
                options = options.map { (key, value) -> ":$key=$value" },
                subtitles = subtitles
            )
        }
    }
}

internal fun String?.nullIfBlank(): String? = if (isNullOrBlank()) null else this

internal fun String.isHttpUrl() = startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true)
