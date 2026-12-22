// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelGroupsTest {

    private val channels = listOf(
        IptvChannel("One", "http://tv.example/1", "News"),
        IptvChannel("Two", "http://tv.example/2", "Films"),
        IptvChannel("Three", "http://tv.example/3", "News"),
        IptvChannel("Two again", "http://tv.example/2", "New films")
    )
    private val state = IptvState(channels = channels, groups = channels.toGroups())

    private fun names(key: String, vararg favorites: String) = state.channelsOf(key, favorites.toSet()).map { it.name }

    @Test
    fun selectsTheChannels() {
        assertEquals(listOf("One", "Two", "Three", "Two again"), names(ChannelGroups.ALL))
        assertEquals(listOf("One", "Three"), names(ChannelGroups.keyOf(state.groups[0])))
        assertEquals(listOf("Two", "Three"), names(ChannelGroups.FAVORITES, channels[2].url, channels[1].url))
    }

    @Test
    fun showsAllTheChannelsInsteadOfNothing() {
        assertEquals(4, names(ChannelGroups.FAVORITES).size)
        assertEquals(4, names("group:Removed").size)
        assertEquals(4, names("").size)
    }
}
