// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SecretsTest {

    private val secrets = Secrets(
        lists = listOf("http://tv.example.com:8080/get.php?username=ann&password=4321&type=m3u_plus", "https://guide.example.org/epg.xml.gz"),
        channels = (1..50).map { "http://tv.example.com:8080/live/ann/4321/10$it.ts" } + "https://bob:s3cret@cdn.example.net/hls/Q1w2E3/index.m3u8"
    )

    @Test
    fun `the addresses are hidden`() {
        assertEquals("Can't open http://…", secrets.hide("Can't open http://tv.example.com:8080/live/ann/4321/7.ts"))
        assertEquals("can't open 'rtsp://…'.", secrets.hide("can't open 'rtsp://10.0.0.1/unknown?key=value'."))
    }

    @Test
    fun `their parts are hidden without the rest of the address`() {
        assertEquals("GET /live/…/…/… HTTP/1.1", secrets.hide("GET /live/ann/4321/1012.ts HTTP/1.1"))
        assertEquals("Unable to resolve host \"…\"", secrets.hide("Unable to resolve host \"tv.example.com\""))
        assertEquals("connected to ….", secrets.hide("connected to tv.example.com."))
        assertEquals("username=…&password=…", secrets.hide("username=ann&password=4321"))
        val text = secrets.hide("user bob, password s3cret, token Q1w2E3, file epg.xml.gz")
        listOf("s3cret", "Q1w2E3", "epg.xml.gz").forEach { assertFalse(text, it in text) }
    }

    @Test
    fun `the servers are hidden, but not the home network`() {
        assertEquals("connection to … port 80, TV at 192.168.1.20, 10.0.2.2 and 172.16.0.3",
            secrets.hide("connection to 91.198.174.192 port 80, TV at 192.168.1.20, 10.0.2.2 and 172.16.0.3"))
    }

    @Test
    fun `the rest of the text stays readable`() {
        val text = """
            Мій плеєр 14 (VLC 3.80.0 Alpha 7), libVLC 3.7.8
            Channel 12: Перший канал, playing after 1.3 s, 1920x1080, 50 fps
            12-23 07:15:02.123  1012  1034 W VLC     : live stream, 1033 channels
        """.trimIndent()
        assertEquals(text, secrets.hide(text))
    }
}
