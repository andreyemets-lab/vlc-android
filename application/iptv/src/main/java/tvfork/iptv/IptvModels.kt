// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

/**
 * A channel list added by the user.
 *
 * @property url address of the list. Empty if another device has sent what is in it, such as the episodes of a season
 * @property epgUrl address of the XMLTV guide, or null to use the one given by the playlist
 */
data class IptvSource(val id: String, val name: String, val url: String, val epgUrl: String? = null) {
    val isSent: Boolean get() = url.isEmpty()
}

/**
 * A channel read from an M3U playlist.
 *
 * @property options libVLC media options needed by this channel (user agent, referrer)
 * @property isEpisode true if it's known to have an end, unlike a live channel
 * @property subtitles addresses of its files of subtitles, the first one is shown. Their names can follow, encoded as in an
 * address: "https://site.example/1.srt#English"
 */
data class IptvChannel(
    val name: String,
    val url: String,
    val group: String = "",
    val logo: String? = null,
    val tvgId: String? = null,
    val tvgName: String? = null,
    val isRadio: Boolean = false,
    val options: List<String> = emptyList(),
    val isEpisode: Boolean = false,
    val subtitles: List<String> = emptyList()
)

data class IptvGroup(val name: String, val channels: List<IptvChannel>)

/** A programme of the TV guide. [start] and [stop] are in milliseconds since the epoch. */
data class EpgProgram(val start: Long, val stop: Long, val title: String) {
    fun isOn(now: Long) = now in start until stop

    fun progress(now: Long): Float =
        if (stop <= start) 0f else ((now - start).toFloat() / (stop - start)).coerceIn(0f, 1f)
}

/**
 * Splits the channels by group, keeping the playlist order for both the groups and their channels. The seasons sent by
 * another device are the first ones, without having to go through the groups of the channels.
 */
fun List<IptvChannel>.toGroups(): List<IptvGroup> =
    groupBy { it.group }.map { (name, channels) -> IptvGroup(name, channels) }.sortedByDescending { it.channels.first().isEpisode }

private val bracketsRegex = Regex("""\[[^]]*]|\([^)]*\)""")
private val separatorsRegex = Regex("""[^\p{L}\p{N}+]+""")
private val qualityTokens = setOf("hd", "fhd", "uhd", "sd", "4k", "8k", "hevc", "h264", "h265", "50fps", "orig")

/**
 * Reduces a channel name to what identifies the channel, so that "1+1 HD" matches "1+1 [UA]".
 * The plus sign is kept: it's part of names such as 1+1, and it marks the time shifted channels.
 */
fun normalizeChannelName(name: String): String =
    name.lowercase()
        .replace(bracketsRegex, " ")
        .split(separatorsRegex)
        .filter { it.isNotEmpty() && it !in qualityTokens }
        .joinToString("")
