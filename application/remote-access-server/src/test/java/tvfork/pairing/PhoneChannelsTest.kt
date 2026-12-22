// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tvfork.iptv.EpgGuide
import tvfork.iptv.EpgProgram
import tvfork.iptv.IptvChannel
import tvfork.iptv.IptvState
import tvfork.iptv.toGroups

class PhoneChannelsTest {

    private val channels = listOf(
        IptvChannel("1+1 \"HD\"", "http://tv.example/me/secret/1", "Загальні", logo = "http://logo.example/me/1.png", tvgId = "one"),
        IptvChannel("Back\\slash\tand\u0001control", "http://tv.example/me/secret/2", ""),
        IptvChannel("The first one again", "http://tv.example/me/secret/1", "Інша група")
    )
    private val guide = EpgGuide(mapOf("one" to listOf(EpgProgram(1_000L, 5_000L, "Новини </script>"))), emptyMap())
    private val state = IptvState(loaded = true, channels = channels, groups = channels.toGroups(), failedSources = listOf("Old"), guide = guide)
    private val phone = PhoneChannels(channels)

    private fun json(now: Long = 2_000L) = phone.toJson(state, setOf(channels[1].url), 1, "v", now)

    /** Identifiers of the channels, in the order of the lists */
    private fun ids() = Regex("\"id\":\"(\\w+)\"").findAll(json()).map { it.groupValues[1] }.toList()

    @Test
    fun theAddressesStayOnTheTv() {
        val answers = json() + PhoneChannels.nowJson("v", channels[0])
        listOf("http", "secret", "example").forEach { assertFalse(it, answers.contains(it)) }
    }

    @Test
    fun theIdentifiersFindTheChannels() {
        val ids = ids()
        assertEquals(3, ids.size)
        assertEquals(2, ids.distinct().size)
        assertSame(channels[0], phone[ids[0]])
        assertSame(channels[1], phone[ids[1]])
        assertNull(phone["unknown"])
        assertNull(phone[null])
        assertEquals("{\"version\":\"v\",\"playing\":\"${ids[1]}\"}", PhoneChannels.nowJson("v", channels[1]))
        assertEquals("{\"version\":\"v\",\"playing\":null}", PhoneChannels.nowJson("v", null))
    }

    @Test
    fun theWholeAnswer() {
        val (first, second) = ids()
        assertEquals(
            "{\"version\":\"v\",\"lists\":1,\"loading\":false,\"failed\":[\"Old\"]," +
                "\"groups\":[{\"key\":\"group:Загальні\",\"name\":\"Загальні\"},{\"key\":\"group:\",\"name\":\"\"},{\"key\":\"group:Інша група\",\"name\":\"Інша група\"}]," +
                "\"channels\":[" +
                "{\"id\":\"$first\",\"name\":\"1+1 \\\"HD\\\"\",\"group\":0,\"logo\":true,\"program\":{\"title\":\"Новини </script>\",\"start\":1000,\"stop\":5000}}," +
                "{\"id\":\"$second\",\"name\":\"Back\\\\slash\\u0009and\\u0001control\",\"group\":1,\"favorite\":true}," +
                "{\"id\":\"$first\",\"name\":\"The first one again\",\"group\":2}]}",
            json()
        )
    }

    @Test
    fun onlyTheCurrentProgrammeIsGiven() {
        assertTrue(json(4_999L).contains("program"))
        assertFalse(json(5_000L).contains("program"))
    }

    @Test
    fun nothingLoadedYet() {
        val json = PhoneChannels(emptyList()).toJson(IptvState(), emptySet(), 2, "v", 0L)
        assertEquals("{\"version\":\"v\",\"lists\":2,\"loading\":true,\"failed\":[],\"groups\":[],\"channels\":[]}", json)
    }
}
