// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Collections
import kotlin.concurrent.thread

class HlsPlaylistTest {

    private lateinit var server: ServerSocket
    private lateinit var answering: Thread
    private val root get() = "http://127.0.0.1:${server.localPort}"
    private val requests = Collections.synchronizedList(ArrayList<String>())

    private val episode = "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\n000.ts\n#EXTINF:2.0,\n001.ts\n#EXT-X-ENDLIST\n"
    private val live = "#EXTM3U\r\n#EXT-X-TARGETDURATION:6\r\n#EXT-X-MEDIA-SEQUENCE:250\r\n#EXTINF:6.0,\r\n250.ts\r\n"
    private fun qualities(address: String) = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=300000\n$address\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nhigh.m3u8\n"

    private fun answer(path: String) = when (path) {
        "/episode.m3u8" -> response(episode)
        "/marked.m3u8" -> response("\u00EF\u00BB\u00BF$episode")
        "/live.m3u8" -> response(live)
        "/a/master.m3u8" -> response(qualities("low/episode.m3u8?q=1"))
        "/a/low/episode.m3u8?q=1" -> response(episode)
        "/live/master.m3u8" -> response(qualities("/live.m3u8"))
        "/moved" -> "HTTP/1.1 302 Found\r\nLocation: /a/master.m3u8\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        "/film" -> response("GTS".repeat(1_000_000))
        "/files/master.m3u8" -> response(qualities("low/index.m3u8"))
        "/files/low/index.m3u8" -> response(episode.replace("000.ts", "../000.ts?part=1"))
        "/files/000.ts?part=1" -> response(String(tsPacket(0xC0, 126_000) + tsPacket(0xE0, 128_090) + ByteArray(1_000_000) { 0x47 }, Charsets.ISO_8859_1))
        "/other.m3u8" -> response(episode.replace("000.ts", "/film"))
        "/lost.m3u8" -> response(episode.replace("000.ts", "/missing.ts"))
        "/sound/master.m3u8" -> response("#EXTM3U\n#EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=100,BANDWIDTH=900000,RESOLUTION=1920x1080\nhigh.m3u8\n" +
                "#EXT-X-STREAM-INF:PROGRAM-ID=1,BANDWIDTH=300000\nlow/index.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=600000\nmiddle.m3u8\n")
        "/sound/low/index.m3u8" -> response(episode)
        "/sound/low/000.ts", "/sound/low/001.ts" -> {
            val sound = (1..43).fold(ByteArray(0)) { all, _ -> all + adtsFrame(7) }
            response(String(tsPackets(0xC0, if ("000" in path) 90_000 else 180_000, sound).fold(ByteArray(0)) { all, it -> all + it }, Charsets.ISO_8859_1))
        }
        else -> "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
    }

    private fun response(body: String) = "HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"

    @Before
    fun setup() {
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        answering = thread(isDaemon = true) {
            while (true) try {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val path = reader.readLine().split(' ')[1]
                    requests.add(path)
                    requests.addAll(generateSequence { reader.readLine().ifEmpty { null } })
                    socket.getOutputStream().write(answer(path).toByteArray(Charsets.ISO_8859_1))
                }
            } catch (e: SocketException) {
                // The end of the test, or an answer which isn't read until its end
                if (server.isClosed) return@thread
            }
        }
    }

    @After
    fun cleanup() = server.close()

    private fun isComplete(path: String, vararg options: String) =
        HlsPlaylist.isComplete(IptvChannel(name = path, url = root + path, options = options.toList()), "Test/1.0")

    @Test
    fun anEpisodeHasAnEnd() {
        assertTrue(isComplete("/episode.m3u8"))
        assertTrue(isComplete("/marked.m3u8"))
        // The qualities are found next to the place where the server has sent the player
        assertTrue(isComplete("/moved"))
        assertTrue(HlsPlaylist.hasEnd("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:6.0,\n000.ts"))
    }

    @Test
    fun aLiveChannelHasNone() {
        assertFalse(isComplete("/live.m3u8"))
        assertFalse(isComplete("/live/master.m3u8"))
        assertFalse(HlsPlaylist.hasEnd("#EXTM3U\n#EXT-X-PLAYLIST-TYPE:EVENT\n#EXTINF:6.0,\n000.ts"))
    }

    @Test
    fun whatIsNotKnownIsTakenForAChannel() {
        assertFalse(isComplete("/film"))
        assertFalse(isComplete("/missing.m3u8"))
        assertFalse(HlsPlaylist.isComplete(IptvChannel(name = "", url = "rtsp://127.0.0.1/1"), "Test/1.0"))
        server.close()
        // Until then, it can still accept one more connection
        answering.join()
        assertFalse(isComplete("/episode.m3u8"))
    }

    @Test
    fun theServerIsAskedAsByThePlayer() {
        assertTrue(isComplete("/a/master.m3u8", ":http-user-agent=Box/2", ":http-referrer=http://site.example/", ":network-caching=1000"))
        assertEquals(listOf("/a/master.m3u8", "/a/low/episode.m3u8?q=1"), requests.filter { it.startsWith("/") })
        assertEquals(List(2) { "User-Agent: Box/2" }, requests.filter { it.startsWith("User-Agent:", ignoreCase = true) })
        assertEquals(List(2) { "Referer: http://site.example/" }, requests.filter { it.startsWith("Referer:", ignoreCase = true) })
        requests.clear()
        isComplete("/episode.m3u8")
        assertEquals(listOf("User-Agent: Test/1.0"), requests.filter { it.startsWith("User-Agent:", ignoreCase = true) })
    }

    private fun startOf(path: String, vararg options: String) =
        HlsPlaylist.startOf(IptvChannel(name = path, url = root + path, options = options.toList()), "Test/1.0")

    @Test
    fun theFirstFileHasTheClockOfTheStream() {
        assertEquals(1_423_222L, startOf("/files/master.m3u8", ":http-user-agent=Box/2"))
        assertEquals(listOf("/files/master.m3u8", "/files/low/index.m3u8", "/files/000.ts?part=1"), requests.filter { it.startsWith("/") })
        assertEquals(List(3) { "User-Agent: Box/2" }, requests.filter { it.startsWith("User-Agent:", ignoreCase = true) })
    }

    @Test
    fun theOtherFilesHaveNoClock() {
        assertEquals(0L, startOf("/other.m3u8"))
        assertEquals(0L, startOf("/film"))
        assertNull(startOf("/lost.m3u8"))
        assertNull(startOf("/missing.m3u8"))
    }

    @Test
    fun theSoundComesFromTheSmallestFiles() {
        val channel = IptvChannel(name = "", url = "$root/sound/master.m3u8", options = listOf(":http-user-agent=Box/2"))
        val sound = HlsPlaylist.soundOf(channel, "Test/1.0")!!
        assertEquals(listOf(1_000_000L, 2_000_000L), generateSequence { sound.next() }.map { it.start }.toList())
        assertEquals(listOf("/sound/master.m3u8", "/sound/low/index.m3u8", "/sound/low/000.ts", "/sound/low/001.ts"), requests.filter { it.startsWith("/") })
        assertEquals(List(4) { "User-Agent: Box/2" }, requests.filter { it.startsWith("User-Agent:", ignoreCase = true) })
    }

    @Test
    fun theSoundOfTheOtherStreamsIsNotRead() {
        fun soundOf(path: String) = HlsPlaylist.soundOf(IptvChannel(name = "", url = root + path), "Test/1.0")
        assertNull(soundOf("/film"))
        assertNull(soundOf("/missing.m3u8"))
        assertNull(soundOf("/lost.m3u8")!!.next())
        assertNull(HlsPlaylist.files("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:6.0,\na.ts"))
        assertNull(HlsPlaylist.files("#EXTM3U\n#EXTINF:6.0,\n#EXT-X-BYTERANGE:1000@0\na.ts\n#EXTINF:6.0,\n#EXT-X-BYTERANGE:1000@1000\na.ts"))
        assertEquals(listOf("000.ts", "001.ts"), HlsPlaylist.files(episode))
    }

    @Test
    fun readsTheAddressOfTheFirstFile() {
        assertEquals("000.ts", HlsPlaylist.firstFile(episode))
        assertEquals("250.ts", HlsPlaylist.firstFile(live))
        assertEquals("a.ts", HlsPlaylist.firstFile("#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXTINF:6.0,\n#EXT-X-BYTERANGE:1000@0\n\na.ts\nb.ts"))
        assertNull(HlsPlaylist.firstFile("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"k\"\n#EXTINF:6.0,\na.ts"))
        assertNull(HlsPlaylist.firstFile("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:6.0,\na.m4s"))
        assertNull(HlsPlaylist.firstFile("#EXTM3U\n"))
    }

    @Test
    fun readsTheAddressOfTheFirstQuality() {
        assertEquals("low/index.m3u8", HlsPlaylist.firstQuality(qualities("low/index.m3u8")))
        assertEquals("low.m3u8", HlsPlaylist.firstQuality("#EXTM3U\r\n#EXT-X-STREAM-INF:BANDWIDTH=1\r\n\r\n# a comment\r\nlow.m3u8\r\n"))
        assertNull(HlsPlaylist.firstQuality(episode))
    }
}
