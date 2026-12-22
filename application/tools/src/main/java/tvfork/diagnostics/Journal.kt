// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.diagnostics

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors

private const val TAG = "TV/Journal"

/**
 * What the application has done lately. It's still there when the application has been closed or the TV turned off, and
 * the phone shows it with the other diagnostics: there is no handy way to read the log of a TV.
 *
 * The addresses of the channels hold the credentials of the user: they must never be written here.
 */
object Journal {

    private val writer = Executors.newSingleThreadExecutor()

    // Only used by the writer
    private var file: JournalFile? = null

    /** Two processes can't write in the same file: it's only for the main one */
    fun open(context: Context) {
        val location = File(context.filesDir, "journal.txt")
        writer.execute { file = JournalFile(location) }
    }

    fun add(event: String) {
        Log.i(TAG, event)
        val time = System.currentTimeMillis()
        writer.execute { file?.add(time, event) }
    }

    /** From the oldest event to the last one. Not on the main thread: it waits for the ones being written */
    fun read(): List<String> = writer.submit(Callable { file?.read() }).get().orEmpty()
}

/**
 * @param maxSize in bytes. The oldest half is removed when the file is larger
 */
internal class JournalFile(private val file: File, private val maxSize: Long = 64 * 1024L) {

    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)

    fun add(time: Long, event: String) {
        try {
            if (file.length() > maxSize) {
                val lines = read()
                file.writeText(lines.drop(lines.size / 2).joinToString("") { "$it\n" })
            }
            file.appendText("${timeFormat.format(Date(time))} ${event.replace('\n', ' ')}\n")
        } catch (e: IOException) {
            // The storage of a TV is often full. It's not worth disturbing anything else
        }
    }

    fun read(): List<String> = try {
        file.readLines()
    } catch (e: IOException) {
        emptyList()
    }
}
