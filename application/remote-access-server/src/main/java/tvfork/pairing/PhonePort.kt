// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import java.io.IOException
import java.net.ServerSocket

/**
 * The port of the pages for the phone. It has to stay the same, as the phone keeps their address.
 *
 * VLC uses 8443, or a different port each time when this one is taken. It's the case on most of the TVs: Chromecast is
 * there.
 */
object PhonePort {
    /** The first one is used, unless another application of the TV has it */
    private val ports = 8877..8879

    /** Time given to the previous server to stop, in milliseconds */
    private const val PATIENCE = 3000L
    private const val PERIOD = 250L

    /** Null when all of them are taken */
    fun choose(isFree: (Int) -> Boolean = ::isFree, wait: (Long) -> Unit = Thread::sleep): Int? {
        repeat((PATIENCE / PERIOD).toInt()) {
            if (isFree(ports.first)) return ports.first
            wait(PERIOD)
        }
        return ports.firstOrNull(isFree)
    }

    private fun isFree(port: Int) = try {
        ServerSocket(port).close()
        true
    } catch (e: IOException) {
        false
    }
}
