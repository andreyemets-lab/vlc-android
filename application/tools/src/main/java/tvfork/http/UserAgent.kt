// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.http

import org.videolan.tools.HTTP_USER_AGENT
import org.videolan.tools.Settings

/**
 * Name of the player in its requests for the channel lists, the guides, the logos and the channels.
 *
 * It doesn't say that this is VLC. The one of the advanced settings is used instead when there is one, as some
 * providers only answer to the players that they know.
 */
object UserAgent {

    /** Put in libVLC too by application/app/build.gradle.kts */
    const val DEFAULT = "Player/1.0"

    val current: String
        get() = clean(Settings.instance?.getString(HTTP_USER_AGENT, null))

    /** The other characters aren't allowed in a header: they would make the requests fail */
    internal fun clean(value: String?): String = value.orEmpty().filter { it in ' '..'~' }.trim().ifEmpty { DEFAULT }
}
