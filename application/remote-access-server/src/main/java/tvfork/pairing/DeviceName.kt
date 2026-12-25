// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

/**
 * Name of a device for the question shown on the TV, such as "Chrome, Windows".
 *
 * Only known names are used, never the text sent by the device: it isn't accepted yet and could write anything.
 */
internal object DeviceName {

    // Most browsers also pretend to be the ones after them
    private val BROWSERS = listOf(
        "SamsungBrowser/" to "Samsung Internet",
        "OPR/" to "Opera",
        "Vivaldi/" to "Vivaldi",
        "YaBrowser/" to "Yandex",
        "Edg/" to "Edge",
        "EdgA/" to "Edge",
        "EdgiOS/" to "Edge",
        "FxiOS/" to "Firefox",
        "Firefox/" to "Firefox",
        "CriOS/" to "Chrome",
        "Chrome/" to "Chrome",
        "Safari/" to "Safari"
    )
    private val SYSTEMS = listOf(
        "iPhone" to "iPhone",
        "iPad" to "iPad",
        "Android" to "Android",
        "Windows" to "Windows",
        "CrOS" to "ChromeOS",
        "Macintosh" to "Mac",
        "Linux" to "Linux"
    )

    fun of(userAgent: String?): String? {
        if (userAgent == null) return null
        return listOfNotNull(BROWSERS.nameIn(userAgent), SYSTEMS.nameIn(userAgent)).joinToString(", ").ifEmpty { null }
    }

    private fun List<Pair<String, String>>.nameIn(userAgent: String) = firstOrNull { it.first in userAgent }?.second
}
