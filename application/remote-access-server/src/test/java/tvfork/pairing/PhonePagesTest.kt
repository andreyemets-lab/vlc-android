// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePagesTest {

    private val texts = PhonePages.ChannelTexts("Списки", "Назва", "Адреса", "Телепрограма", "Додати", "Видалити", "Назад")

    @Test
    fun namesCannotInjectHtml() {
        val html = PhonePages.channels("uk", texts, listOf(PhonePages.ChannelList("1", "<script>alert(1)</script>", "http://a/")), "\"><b>")
        assertFalse(html.contains("<script>"))
        assertFalse(html.contains("\"><b>"))
        assertTrue(html.contains("&lt;script&gt;"))
    }

    @Test
    fun credentialsAreHidden() {
        assertEquals("http://tv.example:8080/…", PhonePages.hideCredentials("http://tv.example:8080/get.php?username=me&password=secret"))
        assertEquals("https://tv.example/…", PhonePages.hideCredentials("https://me:secret@tv.example/list.m3u"))
        assertEquals("https://tv.example/…", PhonePages.hideCredentials("https://tv.example?token=secret"))
        val html = PhonePages.channels("uk", texts, listOf(PhonePages.ChannelList("1", "TV", "http://tv.example/get.php?password=secret")), null)
        assertFalse(html.contains("secret"))
    }

    @Test
    fun messagesHaveTheirLinks() {
        val html = PhonePages.message("uk", "Телефон підключено", listOf("Пульт" to "/index.html"))
        assertTrue(html.contains("<html lang=\"uk\">"))
        assertTrue(html.contains("href=\"/index.html\">Пульт</a>"))
    }
}
