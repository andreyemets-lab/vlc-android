// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelHistoryTest {

    private val history = ChannelHistory<String>()
    private var now = 1_000L

    /** Opens a channel, which plays for some time */
    private fun watch(channel: String, seconds: Int) {
        history.open(channel, now)
        now += 1_000L
        history.playing(now)
        now += seconds * 1_000L
    }

    @Test
    fun nothingToComeBackToAtFirst() {
        assertNull(history.previous)
        assertNull(history.back())
        watch("a", 60)
        assertNull(history.back())
    }

    @Test
    fun switchesBetweenTwoChannels() {
        watch("a", 60)
        watch("b", 60)
        assertEquals("a", history.back())
        assertEquals("b", history.back())
        assertEquals("a", history.back())
    }

    @Test
    fun channelsPassedThroughAreForgotten() {
        watch("a", 60)
        watch("b", 1)
        watch("c", 2)
        watch("d", 60)
        assertEquals("a", history.back())
        assertEquals("d", history.back())
    }

    @Test
    fun aChannelJustOpenedCanBeLeftAndFoundAgain() {
        watch("a", 60)
        watch("b", 1)
        assertEquals("a", history.back())
        assertEquals("b", history.back())
    }

    @Test
    fun comingBackByAnotherWayKeepsTheOneBefore() {
        watch("z", 60)
        watch("a", 60)
        watch("b", 1)
        watch("a", 1)
        assertEquals("z", history.back())
    }

    @Test
    fun aChannelWhichNeverPlaysIsForgotten() {
        watch("a", 60)
        history.open("dead", now)
        now += 60_000L
        watch("b", 60)
        assertEquals("a", history.back())
    }

    @Test
    fun openingAgainTheSameChannelIsNotAChange() {
        watch("a", 60)
        watch("b", 3)
        // The connection has been lost
        history.open("b", now)
        history.playing(now)
        now += 3_000L
        watch("c", 60)
        assertEquals("b", history.back())
    }

    @Test
    fun otherMediaAreNotInTheHistory() {
        watch("a", 60)
        history.open(null, now)
        history.playing(now)
        now += 60_000L
        assertEquals("a", history.previous)
        watch("b", 60)
        assertEquals("a", history.back())
        assertEquals("b", history.back())
    }

    @Test
    fun theListWhereAChannelWasChosenLastIsUsed() {
        class Choice(val url: String, val list: String) {
            override fun equals(other: Any?) = other is Choice && other.url == url
            override fun hashCode() = url.hashCode()
        }
        val choices = ChannelHistory<Choice>(watchingTime = 0L)
        choices.open(Choice("a", "all"), 0L)
        choices.playing(0L)
        choices.open(Choice("a", "favorites"), 10L)
        choices.open(Choice("b", "favorites"), 20L)
        assertEquals("favorites", choices.back()?.list)
    }
}
