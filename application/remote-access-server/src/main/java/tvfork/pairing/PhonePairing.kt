// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import java.net.InetAddress
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Secret shown in the QR code of the TV: a phone knowing it is accepted without typing a code.
 *
 * It's only valid while the screen with the code is open, and never for more than [LIFETIME].
 */
object PhonePairing {

    private const val LIFETIME = 10 * 60_000L
    private const val SECRET_SIZE = 16

    private class Secret(val value: String, val expiration: Long)

    private val random = SecureRandom()

    @Volatile
    private var secret: Secret? = null

    /** Called when a phone has been accepted, from any thread */
    @Volatile
    var onPaired: (() -> Unit)? = null

    fun open(now: Long = System.currentTimeMillis()): String {
        val value = ByteArray(SECRET_SIZE).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        secret = Secret(value, now + LIFETIME)
        return value
    }

    fun close() {
        secret = null
    }

    fun accepts(candidate: String?, now: Long = System.currentTimeMillis()): Boolean {
        val current = secret ?: return false
        if (candidate == null || now >= current.expiration) return false
        // Compares in constant time, to not tell how much of the secret is right
        return MessageDigest.isEqual(current.value.toByteArray(), candidate.toByteArray())
    }

    /**
     * Chooses the address that a phone of the same network can open. The other ones are often a VPN.
     */
    fun chooseAddress(addresses: List<InetAddress>): InetAddress? =
        addresses.filter { it.address.size == 4 && it.isSiteLocalAddress }
            .minByOrNull { if (it.hostAddress.orEmpty().startsWith("192.168.")) 0 else 1 }
}
