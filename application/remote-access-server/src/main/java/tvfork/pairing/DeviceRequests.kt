// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Devices asking to be accepted without scanning the code: the question is shown on the TV and answered with its remote.
 *
 * There is one question at a time. The device only knows a secret identifier, which gives it the answer once.
 */
object DeviceRequests {

    enum class Answer { WAITING, ACCEPTED, REFUSED, NONE }

    /** @property number tells the TV which question it's answering */
    class Question internal constructor(val number: Int, val device: String, val address: String, internal val expiration: Long) {
        internal var id = ""
        internal var answer = Answer.WAITING
    }

    /** @property isNew false if the question is already on the screen */
    class Asked internal constructor(val id: String, val question: Question, val isNew: Boolean)

    internal const val LIFETIME = 60_000L

    /** Time left to an accepted device to come for the answer */
    private const val ANSWER_LIFETIME = 30_000L

    /** Nobody must be able to fill the screen of the TV with questions */
    internal const val MAX_QUESTIONS = 5
    internal const val QUESTIONS_PERIOD = 10 * 60_000L

    private const val ID_SIZE = 16

    private val random = SecureRandom()
    private val asked = ArrayList<Pair<String, Long>>()
    private var question: Question? = null
    private var lastNumber = 0

    /**
     * @return null if the device has to wait: the TV is showing the question of another one, or this one has asked too
     * many times
     */
    @Synchronized
    fun ask(device: String, address: String, now: Long = System.currentTimeMillis()): Asked? {
        val shown = question?.takeIf { it.answer == Answer.WAITING && now < it.expiration }
        if (shown != null) {
            // The page has been opened again
            if (shown.device != device || shown.address != address) return null
            shown.id = newId()
            return Asked(shown.id, shown, false)
        }
        asked.removeAll { now - it.second >= QUESTIONS_PERIOD }
        if (asked.count { it.first == address } >= MAX_QUESTIONS) return null
        asked.add(address to now)
        return Question(++lastNumber, device, address, now + LIFETIME).let {
            it.id = newId()
            question = it
            Asked(it.id, it, true)
        }
    }

    @Synchronized
    fun isWaiting(number: Int, now: Long = System.currentTimeMillis()) =
        question.let { it != null && it.number == number && it.answer == Answer.WAITING && now < it.expiration }

    /** Called by the TV */
    @Synchronized
    fun answer(number: Int, isAccepted: Boolean, now: Long = System.currentTimeMillis()) {
        if (isWaiting(number, now)) question?.answer = if (isAccepted) Answer.ACCEPTED else Answer.REFUSED
    }

    /** Called by the device until it gets something else than [Answer.WAITING] */
    @Synchronized
    fun take(id: String?, now: Long = System.currentTimeMillis()): Answer {
        val current = question ?: return Answer.NONE
        if (id == null || !MessageDigest.isEqual(current.id.toByteArray(), id.toByteArray())) return Answer.NONE
        val isWaiting = current.answer == Answer.WAITING
        if (isWaiting && now < current.expiration) return Answer.WAITING
        question = null
        if (isWaiting || now >= current.expiration + ANSWER_LIFETIME) return Answer.NONE
        if (current.answer == Answer.ACCEPTED) asked.removeAll { it.first == current.address }
        return current.answer
    }

    @Synchronized
    internal fun reset() {
        question = null
        asked.clear()
    }

    private fun newId() = ByteArray(ID_SIZE).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
}
