// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tvfork.pairing.DeviceRequests.Answer

class DeviceRequestsTest {

    private val computer = "Chrome, Windows" to "192.168.1.2"
    private val phone = "Chrome, Android" to "192.168.1.3"

    @After
    fun reset() = DeviceRequests.reset()

    private fun ask(device: Pair<String, String>, now: Long) = DeviceRequests.ask(device.first, device.second, now)

    @Test
    fun theDeviceGetsTheAnswerOfTheTvOnce() {
        val asked = ask(computer, 0)!!
        assertTrue(asked.isNew)
        assertEquals(32, asked.id.length)
        assertEquals(Answer.WAITING, DeviceRequests.take(asked.id, 1))
        DeviceRequests.answer(asked.question.number, true, 2)
        assertFalse(DeviceRequests.isWaiting(asked.question.number, 3))
        assertEquals(Answer.ACCEPTED, DeviceRequests.take(asked.id, 3))
        assertEquals("the answer can't be used again", Answer.NONE, DeviceRequests.take(asked.id, 4))
    }

    @Test
    fun aRefusedDeviceKnowsIt() {
        val asked = ask(computer, 0)!!
        DeviceRequests.answer(asked.question.number, false, 1)
        DeviceRequests.answer(asked.question.number, true, 2)
        assertEquals("the first answer counts", Answer.REFUSED, DeviceRequests.take(asked.id, 3))
    }

    @Test
    fun anotherDeviceCannotTakeTheAnswer() {
        val asked = ask(computer, 0)!!
        DeviceRequests.answer(asked.question.number, true, 1)
        for (id in listOf(null, "", "1", asked.id.dropLast(1), asked.id + "0", "0".repeat(32))) assertEquals(Answer.NONE, DeviceRequests.take(id, 2))
        assertEquals(Answer.ACCEPTED, DeviceRequests.take(asked.id, 2))
    }

    @Test
    fun theQuestionDisappears() {
        val asked = ask(computer, 0)!!
        val end = DeviceRequests.LIFETIME
        assertTrue(DeviceRequests.isWaiting(asked.question.number, end - 1))
        assertFalse(DeviceRequests.isWaiting(asked.question.number, end))
        DeviceRequests.answer(asked.question.number, true, end)
        assertEquals("too late", Answer.NONE, DeviceRequests.take(asked.id, end))
    }

    @Test
    fun anAnswerIsNotKeptForLong() {
        val asked = ask(computer, 0)!!
        val end = DeviceRequests.LIFETIME
        DeviceRequests.answer(asked.question.number, true, end - 1)
        assertEquals(Answer.NONE, DeviceRequests.take(asked.id, end + 30_000))
        val again = ask(computer, end + 40_000)!!
        DeviceRequests.answer(again.question.number, true, 2 * end + 39_999)
        assertEquals("accepted at the last moment", Answer.ACCEPTED, DeviceRequests.take(again.id, 2 * end + 41_000))
    }

    @Test
    fun oneQuestionAtATime() {
        val asked = ask(computer, 0)!!
        assertNull(ask(phone, 1))
        assertNull("another browser of the same computer", ask("Firefox, Windows" to computer.second, 1))
        DeviceRequests.answer(asked.question.number, true, 2)
        val next = ask(phone, 3)
        assertNotNull("the TV shows nothing anymore", next)
        assertNotEquals(asked.question.number, next!!.question.number)
        assertEquals("the computer hasn't come in time", Answer.NONE, DeviceRequests.take(asked.id, 4))
        assertEquals(Answer.WAITING, DeviceRequests.take(next.id, 4))
    }

    @Test
    fun openingThePageAgainKeepsTheQuestion() {
        val first = ask(computer, 0)!!
        val second = ask(computer, 1)!!
        assertFalse(second.isNew)
        assertEquals(first.question.number, second.question.number)
        assertNotEquals(first.id, second.id)
        assertEquals(Answer.NONE, DeviceRequests.take(first.id, 2))
        DeviceRequests.answer(second.question.number, true, 2)
        assertEquals(Answer.ACCEPTED, DeviceRequests.take(second.id, 3))
    }

    @Test
    fun aDeviceCannotAskAllTheTime() {
        var now = 0L
        repeat(DeviceRequests.MAX_QUESTIONS) {
            val asked = ask(computer, now)!!
            // The answers and the silence count
            if (it % 2 == 0) {
                DeviceRequests.answer(asked.question.number, false, now + 1)
                assertEquals(Answer.REFUSED, DeviceRequests.take(asked.id, now + 2))
            }
            now += DeviceRequests.LIFETIME
        }
        assertNull(ask(computer, now))
        assertNotNull("the other ones still can", ask(phone, now))
        assertNotNull("and this one later", ask(computer, DeviceRequests.QUESTIONS_PERIOD + now))
    }

    @Test
    fun anAcceptedDeviceStartsAgainFromZero() {
        repeat(3 * DeviceRequests.MAX_QUESTIONS) {
            val asked = ask(computer, it.toLong())!!
            DeviceRequests.answer(asked.question.number, true, it.toLong())
            assertEquals(Answer.ACCEPTED, DeviceRequests.take(asked.id, it.toLong()))
        }
    }
}
