// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

/**
 * Keys of the lists of channels which can be chosen on the TV and on the phone. A channel has the
 * same number everywhere: its position in the chosen list.
 */
object ChannelGroups {
    const val ALL = "all"
    const val FAVORITES = "favorites"
    private const val GROUP_PREFIX = "group:"

    fun keyOf(group: IptvGroup) = keyOf(group.name)

    fun keyOf(groupName: String) = GROUP_PREFIX + groupName
}

/**
 * Channels of the list having this [key], or all of them if it doesn't exist anymore.
 *
 * @param favorites addresses of the favorite channels
 */
fun IptvState.channelsOf(key: String, favorites: Set<String>): List<IptvChannel> = when (key) {
    ChannelGroups.ALL -> channels
    // The providers often put the same channel in several groups
    ChannelGroups.FAVORITES -> channels.filter { it.url in favorites }.distinctBy { it.url }.ifEmpty { channels }
    else -> groups.firstOrNull { ChannelGroups.keyOf(it) == key }?.channels ?: channels
}
