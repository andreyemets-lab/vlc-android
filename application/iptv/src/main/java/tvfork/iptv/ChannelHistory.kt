// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

/**
 * Remembers which channel to come back to: the last one which has really been watched, not the ones
 * passed through while looking for something. The times are in milliseconds, from any origin.
 *
 * @param watchingTime a channel has been watched once it has been playing for this time
 */
class ChannelHistory<T : Any>(private val watchingTime: Long = 5_000L) {

    private var current: T? = null

    /** When the current channel has started to play, null while it's being opened */
    private var playingSince: Long? = null

    /** The most recent one first. Two of them are enough, as the current one is never the previous one */
    private val watched = ArrayDeque<T>()

    /** The channel that [back] would open */
    val previous: T? get() = watched.firstOrNull { it != current }

    /**
     * A channel has been chosen, or is being opened again.
     *
     * @param channel null if something else is going to be played
     */
    fun open(channel: T?, now: Long) {
        if (channel != current) {
            val since = playingSince
            if (since != null && now - since >= watchingTime) current?.let { remember(it) }
            playingSince = null
        }
        current = channel
    }

    /** The current channel is playing. Only the first call after its opening matters */
    fun playing(now: Long) {
        if (current != null && playingSince == null) playingSince = now
    }

    /**
     * Goes back to the previous channel. The one which is left takes its place, even if it has just
     * been opened: the same key switches between both.
     */
    fun back(): T? {
        val channel = previous ?: return null
        current?.let { remember(it) }
        current = channel
        playingSince = null
        return channel
    }

    private fun remember(channel: T) {
        watched.remove(channel)
        watched.addFirst(channel)
        while (watched.size > 2) watched.removeLast()
    }
}
