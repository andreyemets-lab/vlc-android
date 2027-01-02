// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SubtitleTextTest {

    private val film = "1\r\n00:00:01,000 --> 00:00:03,500\r\nFirst\r\n<i>line</i>\r\n\r\n2\r\n00:00:04,250 --> 00:00:05,000\r\nSecond\r\n\r\n" +
            "3\r\n01:02:03,004 --> 01:02:04,000\r\nLast\r\n"

    private fun SubtitleText.times() = cues.map { it.start to it.end }

    @Test
    fun readsTheTimes() {
        assertEquals(listOf(1.0 to 3.5, 4.25 to 5.0, 3_723.004 to 3_724.0), SubtitleText(film).times())
        assertEquals("srt", SubtitleText(film).extension)
        val web = SubtitleText("WEBVTT - Names\n\nNOTE Made by hand\n\n00:01.000 --> 00:03.500 line:0 align:start\nFirst\n\nsecond\n100:00:04.250 --> 100:00:05.000\nSecond\n")
        assertEquals(listOf(1.0 to 3.5, 360_004.25 to 360_005.0), web.times())
        assertEquals("vtt", web.extension)
        assertEquals("vtt", SubtitleText("\u00EF\u00BB\u00BFWEBVTT\n\n00:01.000 --> 00:03.500\nFirst\n").extension)
    }

    @Test
    fun movesTheTimes() {
        assertEquals("1\n00:00:03,500 --> 00:00:06,000\nFirst\n<i>line</i>\n\n2\n00:00:06,750 --> 00:00:07,500\nSecond\n\n3\n01:02:05,504 --> 01:02:06,500\nLast\n",
            SubtitleText(film).moved(1.0, 2.5))
        assertEquals("WEBVTT\nKind: captions\n\n00:00:01.500 --> 00:00:05.250 line:0\n- 00:05 - Hey",
            SubtitleText("WEBVTT\nKind: captions\n\n00:01.000 --> 00:03.500 line:0\n- 00:05 - Hey").moved(1.5, 0.0))
    }

    @Test
    fun whatIsBeforeTheVideoIsRemoved() {
        // The first one would stay until the second one
        assertEquals("2\n00:00:00,250 --> 00:00:01,000\nSecond\n\n3\n01:01:59,004 --> 01:02:00,000\nLast\n", SubtitleText(film).moved(1.0, -4.0))
        assertEquals("2\n00:00:00,000 --> 00:00:00,500\nSecond\n\n3\n01:01:58,504 --> 01:01:59,500\nLast\n", SubtitleText(film).moved(1.0, -4.5))
        assertEquals("WEBVTT", SubtitleText("WEBVTT\n\n00:01.000 --> 00:03.500\nFirst\n").moved(1.0, -60.0))
    }

    @Test
    fun theEmptyLinesCanBeMissing() {
        val text = SubtitleText("1\n00:00:01,000 --> 00:00:03,500\nIn\n1984\n2\n00:00:04,250 --> 00:00:05,000\nSecond\n \n\n\n3\n0:00:06,5 --> 0:00:07,25\nLast")
        assertEquals(listOf(1.0 to 3.5, 4.25 to 5.0, 6.5 to 7.25), text.times())
        assertEquals("1\n00:00:00,000 --> 00:00:02,500\nIn\n1984\n\n2\n00:00:03,250 --> 00:00:04,000\nSecond\n\n3\n00:00:05,500 --> 00:00:06,250\nLast", text.moved(1.0, -1.0))
    }

    @Test
    fun theOtherFilesHaveNoTimes() {
        assertTrue(SubtitleText("[Events]\nDialogue: 0,0:00:01.00,0:00:03.50,Default,,0,0,0,,First").cues.isEmpty())
        assertTrue(SubtitleText("<html>-->\n\n</html>").cues.isEmpty())
        assertTrue(SubtitleText("").cues.isEmpty())
    }

    @Test
    fun theTextStaysAsItIs() {
        val file = File.createTempFile("text", ".srt")
        try {
            for (encoding in listOf("UTF-8", "windows-1251")) {
                val source = "1\n00:00:01,000 --> 00:00:03,500\nЇжак і ґава"
                SubtitleText(String(source.toByteArray(charset(encoding)), Charsets.ISO_8859_1)).save(file, 1.0, 1.0)
                assertEquals(source.replace("01,000", "02,000").replace("03,500", "04,500"), file.readText(charset(encoding)))
            }
        } finally {
            file.delete()
        }
    }
}
