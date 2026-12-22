// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JournalFileTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `the events are read in their order, with their time`() {
        val file = File(folder.root, "journal.txt")
        JournalFile(file).add(0L, "first")
        // The application has been closed in the meantime
        JournalFile(file).add(60_000L, "second\nline")
        val events = JournalFile(file).read()
        assertEquals(2, events.size)
        assertTrue(events[0], events[0].matches(Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d first""")))
        assertTrue(events[1], events[1].endsWith(" second line"))
    }

    @Test
    fun `the oldest events are removed when there are too many of them`() {
        val file = File(folder.root, "journal.txt")
        val journal = JournalFile(file, maxSize = 1_000L)
        repeat(500) { journal.add(0L, "event $it") }
        assertTrue("${file.length()}", file.length() < 1_100L)
        val events = journal.read().map { it.substringAfter("event ").toInt() }
        assertEquals(499, events.last())
        assertEquals((events.first()..499).toList(), events)
    }

    @Test
    fun `a file which can't be written is ignored`() {
        val journal = JournalFile(File(folder.root, "missing/journal.txt"))
        journal.add(0L, "event")
        assertEquals(emptyList<String>(), journal.read())
    }
}
