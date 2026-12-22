// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Collections
import kotlin.concurrent.thread

class IptvDownloaderTest {

    private lateinit var server: ServerSocket
    private lateinit var directory: File
    private val file by lazy { File(directory, "list.m3u") }
    private val root get() = "http://127.0.0.1:${server.localPort}"
    private val headers = Collections.synchronizedList(ArrayList<String>())

    // The JDK HTTP server isn't available when compiling against the Android API
    private fun answer(path: String) = when (path.substringBefore('?')) {
        "/list" -> response("200 OK", "#EXTM3U")
        "/moved" -> response("302 Found", location = "/list?a=1")
        "/loop" -> response("302 Found", location = "/loop")
        "/file" -> response("302 Found", location = "file:///etc/hostname")
        "/denied" -> response("403 Forbidden", "secret")
        else -> response("200 OK")
    }

    private fun response(status: String, body: String = "", location: String? = null) = buildString {
        append("HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n")
        location?.let { append("Location: $it\r\n") }
        append("\r\n").append(body)
    }

    @Before
    fun setup() {
        directory = File.createTempFile("iptv", "").apply {
            delete()
            mkdirs()
        }
        server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            try {
                while (true) server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    val path = reader.readLine().split(' ')[1]
                    headers.addAll(generateSequence { reader.readLine().ifEmpty { null } })
                    socket.getOutputStream().write(answer(path).toByteArray())
                }
            } catch (e: SocketException) {
                // The test is finished
            }
        }
    }

    @After
    fun cleanup() {
        server.close()
        directory.deleteRecursively()
    }

    @Test
    fun followsRedirections() {
        IptvDownloader.download("$root/moved", file, 100, "Test/1.0")
        assertEquals("#EXTM3U", file.readText())
        assertEquals(listOf("list.m3u"), directory.list()!!.toList())
        // The name is sent to both addresses, and nothing else tells who is asking
        assertEquals(List(2) { "User-Agent: Test/1.0" }, headers.filter { it.startsWith("User-Agent", ignoreCase = true) })
    }

    @Test
    fun aFailureKeepsThePreviousFile() {
        file.writeText("previous")
        listOf("denied", "loop", "file", "empty").forEach { path ->
            assertThrows(path, IOException::class.java) { IptvDownloader.download("$root/$path", file, 100, "Test/1.0") }
        }
        assertThrows(IOException::class.java) { IptvDownloader.download("$root/list", file, 3, "Test/1.0") }
        assertEquals("previous", file.readText())
        assertFalse(File("${file.path}.tmp").exists())
    }

    @Test
    fun errorsDoNotShowTheAddress() {
        val error = assertThrows(IOException::class.java) { IptvDownloader.download("$root/denied?password=1234", file, 100, "Test/1.0") }
        assertFalse(error.message!!.contains("1234"))
    }

    @Test
    fun detectsTheCharset() {
        fun detect(bytes: ByteArray) = detectCharset(bytes.inputStream()).name()
        assertEquals("UTF-8", detect("Канал".toByteArray()))
        assertEquals("UTF-8", detect("Channel".toByteArray()))
        assertEquals("UTF-8", detect(ByteArray(0)))
        assertEquals("windows-1251", detect("Канал".toByteArray(charset("windows-1251"))))
        // A character cut at the end of the file isn't valid
        assertEquals("windows-1251", detect("Канал".toByteArray().dropLast(1).toByteArray()))
    }

    @Test
    fun detectsTheCharsetWhateverTheReadSizes() {
        val bytes = "Українські канали €".repeat(9_000).toByteArray()
        listOf(1, 3, 7, 4096, 65_535).forEach { size ->
            val slow = object : InputStream() {
                private val source = bytes.inputStream()
                override fun read() = source.read()
                override fun read(target: ByteArray, offset: Int, length: Int) = source.read(target, offset, minOf(length, size))
            }
            assertEquals("UTF-8", detectCharset(slow).name())
        }
    }
}
