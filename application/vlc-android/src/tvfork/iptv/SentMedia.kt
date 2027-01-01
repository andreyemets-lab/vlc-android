// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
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
import tvfork.autoshow.AutoShow
import java.util.Locale

/**
 * What the other devices of the home ask to play, such as the episodes of a series found by another application.
 *
 * Their addresses rarely tell what they are ("index.m3u8"): the names sent with them are kept, and the addresses of their
 * subtitles. They are still needed after a restart, when the last play queue is opened again.
 */
object SentMedia {

    enum class Result { PLAYED, NO_SCREEN, NO_PLAYER }

    private const val TAG = "TV/SentMedia"
    private const val KEY_NAMES = "names"
    private const val KEY_WITHOUT_SUBTITLES = "without_subtitles"
    private const val MAX_NAMES = 500
    private const val MAX_NAME_LENGTH = 200
    private const val MAX_SUBTITLES = 20
    private const val SERVICE_TIMEOUT = 10_000L

    private val webSchemes = setOf("http", "https")

    private val preferences by lazy { AppContextProvider.appContext.getSharedPreferences("tvfork_sent", Context.MODE_PRIVATE) }

    private class Details(val name: String?, val subtitles: List<String>)

    /** By address, the last ones at the end */
    private val details by lazy { readDetails() }

    /**
     * Gives its name to a media, wherever it's shown. This can write to the media library: not for the main thread.
     */
    fun name(media: MediaWrapper, title: String) = describe(media, title, subtitlesOf(media.uri))

    /**
     * The same with its subtitles.
     *
     * @param subtitles addresses of their files, such as .vtt or .srt. The first one is shown
     */
    fun describe(media: MediaWrapper, title: String?, subtitles: List<String>) {
        val name = title.orEmpty().filterNot { it.isISOControl() }.trim().take(MAX_NAME_LENGTH).ifEmpty { null }
        val addresses = subtitles.map { it.trim() }.filter { it.toUri().scheme?.lowercase(Locale.ROOT) in webSchemes }.distinct().take(MAX_SUBTITLES)
        if (name == null && addresses.isEmpty()) return
        synchronized(details) {
            val lastName = details[media.uri.toString()]?.name
            // The media library can write the address in another way
            setOf(media.uri.toString(), Tools.encodeVLCMrl(media.uri.toString())).forEach {
                details.remove(it)
                details[it] = Details(name ?: lastName, addresses)
            }
            while (details.size > MAX_NAMES) details.remove(details.keys.first())
            saveDetails()
        }
        if (name == null) return
        // The history has the name of the last time
        if (media.id != 0L && media.title != name) media.rename(name)
        media.title = name
        media.setDisplayTitle(name)
    }

    fun nameOf(uri: Uri): String? = detailsOf(uri)?.name

    fun subtitlesOf(uri: Uri): List<String> = detailsOf(uri)?.subtitles.orEmpty()

    private fun detailsOf(uri: Uri) = synchronized(details) { details[uri.toString()] }

    /** What has been chosen for an episode is for the next ones too */
    var areSubtitlesShown: Boolean
        get() = !preferences.getBoolean(KEY_WITHOUT_SUBTITLES, false)
        set(value) = preferences.edit { putBoolean(KEY_WITHOUT_SUBTITLES, !value) }

    /**
     * VLC takes the streams made of small files (HLS) for playlists. It plays what it doesn't know without picture, then
     * goes to the video player when it finds a video track. With these streams the screen can stay black, without sound:
     * their tracks are replaced when the video player appears, while it still asks for the previous one.
     *
     * @return true for the streams to open in the video player at once. It goes to the audio player if there is nothing to see
     */
    fun isVideo(media: MediaWrapper): Boolean {
        if (media.hasFlag(MediaWrapper.MEDIA_FORCE_AUDIO) || media.uri.scheme?.lowercase(Locale.ROOT) !in webSchemes) return false
        return when (media.type) {
            MediaWrapper.TYPE_VIDEO -> true
            MediaWrapper.TYPE_ALL, MediaWrapper.TYPE_STREAM, MediaWrapper.TYPE_PLAYLIST ->
                nameOf(media.uri) != null || media.uri.lastPathSegment.orEmpty().endsWith(".m3u8", ignoreCase = true)
            else -> false
        }
    }

    /**
     * Puts media in the play queue. They are there when this function returns: a device which waits for the answer
     * before sending the next ones gets them in the same order.
     *
     * @param append false to play them now, instead of what is in the queue and on the screen of the TV
     * @param once true to leave out the ones which are already in the queue: the device can have sent them again
     */
    suspend fun play(context: Context, media: List<MediaWrapper>, append: Boolean, once: Boolean): Result = withContext(Dispatchers.Main) {
        if (PlaybackService.instance == null) PlaybackService.start(context)
        val service = withTimeoutOrNull(SERVICE_TIMEOUT) { PlaybackService.serviceFlow.filterNotNull().first() } ?: return@withContext Result.NO_PLAYER
        if (append && service.playlistManager.hasCurrentMedia()) {
            val queued = if (once) service.playlistManager.getMediaList().mapTo(HashSet()) { it.uri } else emptySet<Uri>()
            service.append(media.filter { it.uri !in queued }).join()
            return@withContext Result.PLAYED
        }
        media.forEach { IptvPlayer.prepare(it) }
        val first = media.first()
        // VLC only plays the sound of a video when none of its screens is visible
        val needsScreen = first.type == MediaWrapper.TYPE_VIDEO && !first.hasFlag(MediaWrapper.MEDIA_FORCE_AUDIO)
        if (needsScreen && !AutoShow.openScreen(context, first.title)) return@withContext Result.NO_SCREEN
        service.load(media, 0)
        if (needsScreen) LastVideo.isOffered = true
        Result.PLAYED
    }

    private fun saveDetails() {
        val array = JSONArray()
        details.forEach { (address, it) -> array.put(JSONObject().put("url", address).put("name", it.name).put("subtitles", JSONArray(it.subtitles))) }
        preferences.edit { putString(KEY_NAMES, array.toString()) }
    }

    private fun readDetails() = LinkedHashMap<String, Details>().also { details ->
        try {
            val array = JSONArray(preferences.getString(KEY_NAMES, "[]"))
            for (index in 0 until array.length()) with(array.getJSONObject(index)) {
                // The previous versions only kept the names
                val subtitles = optJSONArray("subtitles") ?: JSONArray()
                details[getString("url")] = Details(optString("name").ifEmpty { null }, (0 until subtitles.length()).map { subtitles.getString(it) })
            }
        } catch (e: JSONException) {
            Log.e(TAG, "Unable to read the names", e)
        }
    }
}
