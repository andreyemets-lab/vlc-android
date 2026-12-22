// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.http

import org.junit.Assert.assertEquals
import org.junit.Test

class UserAgentTest {

    @Test
    fun usesTheChosenName() {
        assertEquals("TiviMate/5.0 (Android)", UserAgent.clean(" TiviMate/5.0 (Android) "))
    }

    @Test
    fun usesTheDefaultNameWithoutAnyChoice() {
        listOf(null, "", "  ", "Плеєр").forEach { assertEquals("Player/1.0", UserAgent.clean(it)) }
    }

    @Test
    fun removesTheForbiddenCharacters() {
        assertEquals("Player/2X-Header: 1", UserAgent.clean("Player/2\r\nX-Header: 1"))
        assertEquals("/3", UserAgent.clean("Плеєр/3"))
    }
}
