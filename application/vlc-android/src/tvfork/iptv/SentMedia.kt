// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.AppContextProvider
import org.videolan.vlc.PlaybackService

/**
 * What the other devices of the home ask to play, such as the episodes of a series found by another application.
 *
 * Their addresses rarely tell what they are ("index.m3u8"): the names sent with them are kept. They are still needed
 * after a restart, when the last play queue is opened again.
 */
object SentMedia {

    private const val TAG = "TV/SentMedia"
    private const val KEY_NAMES = "names"
    private const val MAX_NAMES = 500
    private const val MAX_NAME_LENGTH = 200
    private const val SERVICE_TIMEOUT = 10_000L

    private val preferences by lazy { AppContextProvider.appContext.getSharedPreferences("tvfork_sent", Context.MODE_PRIVATE) }

    /** By address, the last ones at the end */
    private val names by lazy { readNames() }

    /**
     * Gives its name to a media, wherever it's shown. This can write to the media library: not for the main thread.
     */
    fun name(media: MediaWrapper, title: String) {
        val name = title.filterNot { it.isISOControl() }.trim().take(MAX_NAME_LENGTH)
        if (name.isEmpty()) return
        synchronized(names) {
            // The media library can write the address in another way
            setOf(media.uri.toString(), Tools.encodeVLCMrl(media.uri.toString())).forEach {
                names.remove(it)
                names[it] = name
            }
            while (names.size > MAX_NAMES) names.remove(names.keys.first())
            saveNames()
        }
        // The history has the name of the last time
        if (media.id != 0L && media.title != name) media.rename(name)
        media.title = name
        media.setDisplayTitle(name)
    }

    fun nameOf(uri: Uri): String? = synchronized(names) { names[uri.toString()] }

    /**
     * Puts media in the play queue. They are there when this function returns: a device which waits for the answer
     * before sending the next ones gets them in the same order.
     *
     * @param append false to play them now, instead of what is in the queue
     * @param once true to leave out the ones which are already in the queue: the device can have sent them again
     * @return false if the player can't be started
     */
    suspend fun play(context: Context, media: List<MediaWrapper>, append: Boolean, once: Boolean): Boolean = withContext(Dispatchers.Main) {
        if (PlaybackService.instance == null) PlaybackService.start(context)
        val service = withTimeoutOrNull(SERVICE_TIMEOUT) { PlaybackService.serviceFlow.filterNotNull().first() } ?: return@withContext false
        if (append && service.playlistManager.hasCurrentMedia()) {
            val queued = if (once) service.playlistManager.getMediaList().mapTo(HashSet()) { it.uri } else emptySet<Uri>()
            service.append(media.filter { it.uri !in queued }).join()
        } else service.load(media, 0)
        true
    }

    private fun saveNames() {
        val array = JSONArray()
        names.forEach { (address, name) -> array.put(JSONObject().put("url", address).put("name", name)) }
        preferences.edit { putString(KEY_NAMES, array.toString()) }
    }

    private fun readNames() = LinkedHashMap<String, String>().also { names ->
        try {
            val array = JSONArray(preferences.getString(KEY_NAMES, "[]"))
            for (index in 0 until array.length()) with(array.getJSONObject(index)) { names[getString("url")] = getString("name") }
        } catch (e: JSONException) {
            Log.e(TAG, "Unable to read the names", e)
        }
    }
}
