// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeviceNameTest {

    @Test
    fun usualBrowsers() {
        val windows = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36"
        val android = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36"
        val iphone = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_7 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko)"
        assertEquals("Chrome, Windows", DeviceName.of(windows))
        assertEquals("Edge, Windows", DeviceName.of("$windows Edg/143.0.0.0"))
        assertEquals("Opera, Windows", DeviceName.of("$windows OPR/126.0.0.0"))
        assertEquals("Chrome, Android", DeviceName.of(android))
        assertEquals("Samsung Internet, Android", DeviceName.of("Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/29.0 Chrome/136.0.0.0 Mobile Safari/537.36"))
        assertEquals("Safari, iPhone", DeviceName.of("$iphone Version/26.0 Mobile/15E148 Safari/604.1"))
        assertEquals("Chrome, iPhone", DeviceName.of("$iphone CriOS/143.0.0.0 Mobile/15E148 Safari/604.1"))
        assertEquals("Firefox, Linux", DeviceName.of("Mozilla/5.0 (X11; Linux x86_64; rv:146.0) Gecko/20100101 Firefox/146.0"))
        assertEquals("Safari, Mac", DeviceName.of("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15"))
    }

    @Test
    fun theTextOfTheDeviceIsNeverShown() {
        assertNull(DeviceName.of(null))
        assertNull(DeviceName.of(""))
        assertNull(DeviceName.of("My TV asks you to choose Allow"))
        assertEquals("Windows", DeviceName.of("Choose Allow! Windows"))
    }

    @Test
    fun onlyPagesOfTheTvAreOpenedAfterwards() {
        for (page in listOf("/iptv", "/iptv/lists", "/index.html", "/pair/done")) assertEquals(page, pageAfterConnection(page))
        for (page in listOf(null, "", "/", "//evil.example", "/\\evil.example", "https://evil.example", "javascript:alert(1)", "/iptv?a=1", "/iptv//evil", "/connect", "/connect/ask", "/..", "/a\nb"))
            assertEquals("/iptv", pageAfterConnection(page))
    }
}
