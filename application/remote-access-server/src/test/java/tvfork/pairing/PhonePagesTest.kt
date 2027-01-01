// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePagesTest {

    private val texts = PhonePages.ListTexts("Списки", "Назва", "Адреса", "Телепрограма", "Додати", "Видалити", "Надіслано", "Канали", "Назад", "Діагностика")

    @Test
    fun namesCannotInjectHtml() {
        val html = PhonePages.lists("uk", texts, listOf(PhonePages.ChannelList("1", "<script>alert(1)</script>", "http://a/")), "\"><b>")
        assertFalse(html.contains("<script>"))
        assertFalse(html.contains("\"><b>"))
        assertTrue(html.contains("&lt;script&gt;"))
    }

    @Test
    fun credentialsAreHidden() {
        assertEquals("http://tv.example:8080/…", PhonePages.hideCredentials("http://tv.example:8080/get.php?username=me&password=secret"))
        assertEquals("https://tv.example/…", PhonePages.hideCredentials("https://me:secret@tv.example/list.m3u"))
        assertEquals("https://tv.example/…", PhonePages.hideCredentials("https://tv.example?token=secret"))
        val html = PhonePages.lists("uk", texts, listOf(PhonePages.ChannelList("1", "TV", "http://tv.example/get.php?password=secret")), null)
        assertFalse(html.contains("secret"))
    }

    @Test
    fun theSentListsHaveNoAddress() {
        val html = PhonePages.lists("uk", texts, listOf(PhonePages.ChannelList("1", "Ззовні 2 сезон", "")), null)
        assertTrue(html.contains("<b>Ззовні 2 сезон</b><small>Надіслано</small>"))
    }

    @Test
    fun messagesHaveTheirLinks() {
        val html = PhonePages.message("uk", "Телефон підключено", listOf("Пульт" to "/index.html"))
        assertTrue(html.contains("<html lang=\"uk\">"))
        assertTrue(html.contains("href=\"/index.html\">Пульт</a>"))
    }

    @Test
    fun theListsLeadToTheChannelsOnceThereAreSome() {
        val list = PhonePages.ChannelList("1", "TV", "http://tv.example/")
        assertTrue(PhonePages.lists("uk", texts, listOf(list), null).contains("href=\"/iptv\">Канали</a>"))
        assertTrue(PhonePages.lists("uk", texts, emptyList(), null).contains("href=\"/pair/done\">Назад</a>"))
    }

    @Test
    fun theReportIsShownAsItIs() {
        val texts = PhonePages.DiagnosticTexts("Діагностика", "Пояснення", "Скопіювати", "Скопійовано", "Поділитися", "Назад")
        val html = PhonePages.diagnostics("uk", texts, "Channel </textarea><script>alert(1)</script>", "/script.js?1")
        assertTrue(html.contains("readonly>Channel &lt;/textarea&gt;&lt;script&gt;alert(1)&lt;/script&gt;</textarea>"))
        assertEquals("only the script of the application", 1, Regex("<script").findAll(html).count())
        assertFalse("the other pages have no script", PhonePages.message("uk", "Телефон підключено").contains("<script"))
    }

    @Test
    fun theTextsOfTheChannelPageAreEscaped() {
        val text = "\"><script>'&"
        val html = PhonePages.channels("uk", PhonePages.ChannelTexts(text, text, text, text, text, text, text, text, text, text, text, text, text), "/script.js?1")
        assertEquals("only the script of the application", 1, Regex("<script").findAll(html).count())
        assertFalse(html.contains(text))
        assertTrue(html.contains("<script src=\"/script.js?1\" defer></script>"))
    }

    @Test
    fun theTextsOfTheQuestionAreEscaped() {
        val text = "\"><script>'&"
        val html = PhonePages.connect("uk", PhonePages.ConnectTexts(text, text, text, text, text), "/iptv", "/connect/ask.js?1")
        assertEquals("only the script of the application", 1, Regex("<script").findAll(html).count())
        assertFalse(html.contains(text))
        assertTrue(html.contains("data-next=\"/iptv\""))
        assertTrue(html.contains("<script src=\"/connect/ask.js?1\" defer></script>"))
    }

    @Test
    fun thePageOfVlcGetsTheScriptLeavingItsCode() {
        val html = "<!doctype html><html lang=\"en\"><head><title>VLC</title></head><body><div id=\"app\"></div></body></html>"
        assertEquals(
            "<!doctype html><html lang=\"en\"><head><title>VLC</title><script src=\"/connect/vlc.js\" defer></script></head><body><div id=\"app\"></div></body></html>",
            PhonePages.withoutCode(html, "/connect/vlc.js")
        )
    }
}
