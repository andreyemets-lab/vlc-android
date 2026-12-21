// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.OffsetDateTime
import java.util.zip.GZIPOutputStream

class XmltvParserTest {

    private fun time(iso: String) = OffsetDateTime.parse(iso).toInstant().toEpochMilli()

    private val from = time("2026-12-22T00:00:00+02:00")
    private val to = time("2026-12-23T00:00:00+02:00")

    private val byId = IptvChannel(name = "Перший", url = "http://a/1", tvgId = "First.UA")
    private val byName = IptvChannel(name = "1+1 HD", url = "http://a/2")
    private val unknown = IptvChannel(name = "Невідомий", url = "http://a/3", tvgId = "none")

    private val guide = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE tv SYSTEM "http://127.0.0.1:1/xmltv.dtd">
        <tv>
          <channel id="first.ua"><display-name lang="uk">Перший</display-name></channel>
          <channel id="77"><display-name>1+1</display-name><display-name>1+1 International</display-name></channel>
          <channel id="99"><display-name>Зайвий</display-name></channel>
          <programme start="20261221230000 +0200" stop="20261221235900 +0200" channel="first.ua"><title>Учора</title></programme>
          <programme start="20261222013000 +0200" stop="20261222020000 +0200" channel="first.ua"><title lang="uk">Кіно &amp; серіали</title><title lang="en">Movies</title><desc>Опис</desc></programme>
          <programme start="20261222020000 +0200" stop="20261222030000 +0200" channel="first.ua"><title>Далі</title></programme>
          <programme start="20261222030000 +0200" channel="77"><title>Друга</title></programme>
          <programme start="20261222010000 +0200" channel="77"><title>Без кінця</title></programme>
          <programme start="20261222010000 +0200" stop="20261222020000 +0200" channel="99"><title>Зайва</title></programme>
          <programme start="20261225010000 +0200" stop="20261225020000 +0200" channel="first.ua"><title>Пізно</title></programme>
        </tv>
    """.trimIndent()

    private fun parse(bytes: ByteArray) = XmltvParser.parse(bytes.inputStream(), listOf(byId, byName, unknown), from, to)

    @Test
    fun keepsTheWantedChannelsAndPeriod() {
        val epg = parse(guide.toByteArray())
        assertEquals(listOf("Кіно & серіали", "Далі"), epg.programs(byId).map { it.title })
        assertTrue(epg.programs(unknown).isEmpty())
    }

    @Test
    fun findsTheCurrentAndNextProgrammes() {
        val epg = parse(guide.toByteArray())
        val now = time("2026-12-22T01:45:00+02:00")
        assertEquals("Кіно & серіали", epg.current(byId, now)?.title)
        assertEquals(0.5f, epg.current(byId, now)!!.progress(now), 0.001f)
        assertEquals("Далі", epg.next(byId, now)?.title)
        assertNull(epg.current(byId, time("2026-12-22T12:00:00+02:00")))
    }

    @Test
    fun matchesByNameAndClosesOpenProgrammes() {
        val programs = parse(guide.toByteArray()).programs(byName)
        // The last one has no end and nothing after it
        assertEquals(listOf("Без кінця"), programs.map { it.title })
        assertEquals(time("2026-12-22T03:00:00+02:00"), programs.single().stop)
    }

    @Test
    fun readsGzip() {
        val zipped = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(guide.toByteArray()) } }.toByteArray()
        assertEquals(2, parse(zipped).programs(byId).size)
    }

    @Test
    fun aBrokenGuideKeepsWhatWasRead() {
        val broken = guide.replace("<title>Далі</title>", "<title>Далі\u0001</title>")
        assertEquals(listOf("Кіно & серіали"), parse(broken.toByteArray()).programs(byId).map { it.title })
    }

    @Test
    fun parsesTimes() {
        assertEquals(time("2026-12-22T01:30:15+02:00"), XmltvParser.parseTime("20261222013015 +0200"))
        assertEquals(time("2024-02-29T23:59:59-03:30"), XmltvParser.parseTime("20240229235959 -0330"))
        assertEquals(time("2026-01-01T00:00:00Z"), XmltvParser.parseTime("202601010000"))
        assertEquals(time("1970-01-01T00:00:00Z"), XmltvParser.parseTime("19700101"))
        assertEquals(-1L, XmltvParser.parseTime("tomorrow"))
        assertEquals(-1L, XmltvParser.parseTime(null))
    }

    @Test
    fun mergedGuidesPreferTheFirst() {
        val first = EpgGuide(mapOf("a" to listOf(EpgProgram(0, 1, "1"))), emptyMap())
        val second = EpgGuide(mapOf("a" to listOf(EpgProgram(0, 1, "2")), "b" to listOf(EpgProgram(0, 1, "3"))), emptyMap())
        val merged = first + second
        assertEquals("1", merged.programs(IptvChannel("x", "http://a", tvgId = "a")).single().title)
        assertEquals("3", merged.programs(IptvChannel("x", "http://a", tvgId = "b")).single().title)
    }
}
