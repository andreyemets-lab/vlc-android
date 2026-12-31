// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import tvfork.iptv.ChannelGroups
import tvfork.iptv.IptvChannel
import tvfork.iptv.IptvState
import java.security.MessageDigest

/**
 * The channels as the phone knows them. Their addresses hold the credentials given by the provider:
 * they stay on the TV, the phone only gets identifiers made from them.
 */
internal class PhoneChannels(val channels: List<IptvChannel>) {

    private val ids: List<String>
    private val positions = HashMap<String, Int>()

    init {
        val digest = MessageDigest.getInstance("SHA-1")
        ids = channels.map { digest.idOf(it.url) }
        // The same channel can be several times in the lists
        ids.forEachIndexed { index, id -> positions.getOrPut(id) { index } }
    }

    operator fun get(id: String?): IptvChannel? = positions[id]?.let { channels[it] }

    /**
     * @param favorites addresses of the favorite channels
     * @param now current time, in milliseconds since the epoch
     */
    fun toJson(state: IptvState, favorites: Set<String>, lists: Int, version: String, now: Long) = buildString {
        val groups = state.groups.withIndex().associate { (index, group) -> group.name to index }
        append("{\"version\":").appendText(version)
        append(",\"lists\":").append(lists)
        append(",\"loading\":").append(state.loading || !state.loaded)
        append(",\"failed\":").appendArray(state.failedSources) { appendText(it) }
        append(",\"groups\":").appendArray(state.groups) {
            append("{\"key\":").appendText(ChannelGroups.keyOf(it)).append(",\"name\":").appendText(it.name).append('}')
        }
        append(",\"channels\":").appendArray(channels.indices) { index ->
            val channel = channels[index]
            append("{\"id\":\"").append(ids[index]).append("\",\"name\":").appendText(channel.name)
            append(",\"group\":").append(groups[channel.group] ?: -1)
            if (channel.logo != null) append(",\"logo\":true")
            if (channel.url in favorites) append(",\"favorite\":true")
            state.guide.current(channel, now)?.let {
                append(",\"program\":{\"title\":").appendText(it.title).append(",\"start\":").append(it.start).append(",\"stop\":").append(it.stop).append('}')
            }
            append('}')
        }
        append('}')
    }

    companion object {

        private const val ID_BYTES = 6
        private const val HEX = "0123456789abcdef"

        /** What changes while the page is open */
        fun nowJson(version: String, playing: IptvChannel?) = buildString {
            append("{\"version\":").appendText(version).append(",\"playing\":")
            if (playing == null) append("null") else appendText(idOf(playing.url))
            append('}')
        }

        /** @param address the one of a channel */
        fun idOf(address: String) = MessageDigest.getInstance("SHA-1").idOf(address)

        private fun MessageDigest.idOf(address: String): String {
            val hash = digest(address.toByteArray())
            return buildString(2 * ID_BYTES) {
                for (index in 0 until ID_BYTES) {
                    val byte = hash[index].toInt()
                    append(HEX[byte shr 4 and 0xF]).append(HEX[byte and 0xF])
                }
            }
        }

        private inline fun <T> StringBuilder.appendArray(items: Iterable<T>, appendItem: (T) -> Unit): StringBuilder {
            append('[')
            items.forEachIndexed { index, item ->
                if (index > 0) append(',')
                appendItem(item)
            }
            return append(']')
        }

        private fun StringBuilder.appendText(text: String): StringBuilder {
            append('"')
            text.forEach { char ->
                when {
                    char == '"' || char == '\\' -> append('\\').append(char)
                    char < ' ' -> append("\\u00").append(HEX[char.code shr 4]).append(HEX[char.code and 0xF])
                    else -> append(char)
                }
            }
            return append('"')
        }
    }
}
