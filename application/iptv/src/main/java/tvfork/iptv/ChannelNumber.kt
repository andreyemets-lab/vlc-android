// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

/**
 * Number of a channel being typed with the digits of the remote.
 */
class ChannelNumber {

    /** 0 if nothing is being typed */
    var value = 0
        private set

    val isEmpty: Boolean get() = value == 0

    /**
     * Adds a digit at the end. The number can't start with 0.
     *
     * @param count number of channels
     * @return true if the number is complete: with another digit, it would be higher than the one of the last channel
     */
    fun add(digit: Int, count: Int): Boolean {
        value = value * 10 + digit
        return value * 10L > count
    }

    fun clear() {
        value = 0
    }
}
