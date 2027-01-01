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

    @Test
    fun theSeasonsAreTheFirstGroupsButTheChannelsKeepTheirNumbers() {
        val live = listOf(IptvChannel("1", "http://tv/1", group = "News"), IptvChannel("2", "http://tv/2", group = "Movies"))
        val seasons = listOf("A", "B").flatMap { name -> (1..2).map { IptvChannel("$it", "http://tv/$name$it", group = name, isEpisode = true) } }
        val state = IptvState(channels = live + seasons, groups = (live + seasons).toGroups())
        assertEquals(listOf("A", "B", "News", "Movies"), state.groups.map { it.name })
        assertEquals(live, state.channelsOf(ChannelGroups.ALL, emptySet()).take(2))
        assertEquals(seasons.drop(2), state.channelsOf(ChannelGroups.keyOf("B"), emptySet()))
    }
}
