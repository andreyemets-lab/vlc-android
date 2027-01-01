// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uParserTest {

    private fun parse(text: String, url: String? = null, name: String = "") =
        M3uParser.parse(text.trimIndent().reader().buffered(), url, name)

    @Test
    fun readsChannelsWithTheirAttributes() {
        val playlist = parse(
            """
            #EXTM3U url-tvg="http://epg.example/a.xml.gz,https://epg.example/b.xml" refresh="3600"
            #EXTINF:-1 tvg-id="1plus1.ua" tvg-name="1+1" tvg-logo="http://logo.example/1.png" group-title="Українські, ефірні",1+1 HD
            http://tv.example/1/index.m3u8
            #EXTINF:0,Без атрибутів
            #EXTGRP:Новини
            http://tv.example/2.ts
            """
        )
        assertEquals(listOf("http://epg.example/a.xml.gz", "https://epg.example/b.xml"), playlist.epgUrls)
        assertEquals(2, playlist.channels.size)
        with(playlist.channels[0]) {
            assertEquals("1+1 HD", name)
            assertEquals("http://tv.example/1/index.m3u8", url)
            assertEquals("Українські, ефірні", group)
            assertEquals("http://logo.example/1.png", logo)
            assertEquals("1plus1.ua", tvgId)
            assertEquals("1+1", tvgName)
        }
        with(playlist.channels[1]) {
            assertEquals("Без атрибутів", name)
            assertEquals("Новини", group)
            assertNull(tvgId)
        }
    }

    @Test
    fun aChannelDoesNotInheritFromThePreviousOne() {
        val playlist = parse(
            """
            #EXTM3U
            #EXTINF:-1 tvg-id="a" group-title="G",A
            #EXTVLCOPT:http-user-agent=Agent/1.0
            http://tv.example/a
            #EXTINF:-1,B
            http://tv.example/b
            """
        )
        assertEquals(listOf(":http-user-agent=Agent/1.0"), playlist.channels[0].options)
        assertEquals(emptyList<String>(), playlist.channels[1].options)
        assertEquals("", playlist.channels[1].group)
    }

    @Test
    fun onlySafeOptionsAreKept() {
        val channel = parse(
            """
            #EXTM3U
            #EXTINF:-1,A
            #EXTVLCOPT:sout=#file{dst=/sdcard/x}
            #EXTVLCOPT:http-referrer=http://site.example/
            http://tv.example/a|User-Agent=Some%20Agent&Cookie=1
            """
        ).channels.single()
        assertEquals("http://tv.example/a", channel.url)
        assertEquals(listOf(":http-referrer=http://site.example/", ":http-user-agent=Some Agent"), channel.options)
    }

    @Test
    fun anEpisodeCanHaveItsSubtitles() {
        val channels = parse(
            """
            #EXTM3U
            #EXTINF:-1,Episode 1
            #EXTVLCOPT:sub-file=https://site.example/1.vtt?a=b&c=d
            #EXTVLCOPT:sub-file=https://site.example/1_en.vtt#English (all)
            https://site.example/1.m3u8
            #EXTINF:-1,Episode 2
            https://site.example/2.m3u8
            #EXTINF:-1,Episode 3
            #EXTVLCOPT:sub-file=/data/data/secret.srt
            https://site.example/3.m3u8
            """
        ).channels
        assertEquals(listOf(listOf("https://site.example/1.vtt?a=b&c=d", "https://site.example/1_en.vtt#English (all)"), emptyList(), emptyList()), channels.map { it.subtitles })
        assertTrue(channels.all { it.options.isEmpty() })
    }

    @Test
    fun handlesByteOrderMarkWindowsLinesAndMissingTitle() {
        val playlist = parse("\uFEFF#EXTM3U\r\n#EXTINF:-1 tvg-name=\"ICTV\",\r\nhttp://tv.example/ictv.m3u8\r\n\r\nhttp://tv.example/dir/other.m3u8?token=1\r\n")
        assertEquals(listOf("ICTV", "other.m3u8"), playlist.channels.map { it.name })
    }

    @Test
    fun unbalancedQuotesKeepTheTitle() {
        assertEquals("Канал", parse("#EXTINF:-1 tvg-id=\"x group-title=\"G\",Канал\nhttp://tv.example/a").channels.single().name)
    }

    @Test
    fun relativeAddressesAreResolvedAndUnknownOnesSkipped() {
        val text = "#EXTM3U\n#EXTINF:-1,A\nlive/a.ts\n"
        assertEquals("http://tv.example/lists/live/a.ts", parse(text, "http://tv.example/lists/all.m3u").channels.single().url)
        assertTrue(parse(text).channels.isEmpty())
    }

    @Test
    fun anHlsStreamIsASingleChannel() {
        val playlist = parse(
            """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-STREAM-INF:BANDWIDTH=1280000
            low.m3u8
            """, "http://tv.example/live.m3u8", "Мій канал"
        )
        assertEquals(listOf(IptvChannel(name = "Мій канал", url = "http://tv.example/live.m3u8")), playlist.channels)
    }

    @Test
    fun radioIsRecognised() {
        assertTrue(parse("#EXTINF:-1 radio=\"true\",FM\nhttp://radio.example/fm").channels.single().isRadio)
    }

    @Test
    fun groupsKeepThePlaylistOrder() {
        val groups = parse("#EXTINF:-1 group-title=\"Б\",1\nhttp://a/1\n#EXTINF:-1 group-title=\"А\",2\nhttp://a/2\n#EXTINF:-1 group-title=\"Б\",3\nhttp://a/3").channels.toGroups()
        assertEquals(listOf("Б", "А"), groups.map { it.name })
        assertEquals(listOf("1", "3"), groups[0].channels.map { it.name })
    }

    @Test
    fun namesAreNormalized() {
        assertEquals("1+1", normalizeChannelName("1+1 HD"))
        assertEquals("1+1", normalizeChannelName("1+1 [UA] (резерв)"))
        assertEquals("новийканал", normalizeChannelName("Новий канал FHD"))
        assertEquals("тет+1", normalizeChannelName("ТЕТ +1"))
    }
}
