// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.AppContextProvider
import org.videolan.resources.util.getFromMl
import org.videolan.tools.AppScope
import org.videolan.tools.KEY_INCOGNITO
import org.videolan.tools.KEY_MEDIA_LAST_PLAYLIST
import org.videolan.tools.PLAYBACK_HISTORY
import org.videolan.tools.POSITION_IN_MEDIA_LIST
import org.videolan.tools.Settings
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.PlaylistManager
import tvfork.diagnostics.Journal
import tvfork.http.UserAgent

/**
 * The film or the episode which has been left before its end: the first screen of the TV offers to go back to it, with
 * the next episodes after it. The live channels watched in the meantime don't take its place.
 *
 * Each season of the lists also keeps the episode where it has been left, to watch several series at the same time.
 *
 * The media library knows where each video has been left: only the play queue is kept here.
 */
object LastVideo {

    /**
     * @property title name of the video
     * @property queue addresses of the play queue, the video is at [index]
     * @property group list where the video has been chosen, see [ChannelGroups]: its [queue] is this list. Null if it doesn't come from the lists
     */
    data class Saved(val title: String, val queue: List<String>, val index: Int, val group: String? = null)

    private const val TAG = "TV/LastVideo"
    private const val KEY_VIDEO = "video"

    /** Followed by the key of a list */
    private const val KEY_EPISODE = "episode:"

    /** After this part of a video, there are only its credits: the next one is offered */
    private const val END = 0.95

    /** The player needs it to close its connections */
    private const val CLOSING_TIME = 1_000L

    private val preferences by lazy { AppContextProvider.appContext.getSharedPreferences("tvfork_last", Context.MODE_PRIVATE) }

    private val _saved by lazy { MutableStateFlow(read()) }
    val saved: StateFlow<Saved?> by lazy { _saved.asStateFlow() }

    /**
     * True when the first screen has to put the focus on its button: when the application starts, and when a video which
     * hasn't been chosen on one of its screens is left. It can be the one after the chosen one.
     */
    @get:MainThread
    @set:MainThread
    var isOffered = true

    /** A stream of the lists which may be a live channel */
    private class Unknown(val choice: ChannelChoice, val group: String, val isOver: Boolean)

    private var unknown: Unknown? = null

    /** What the servers have told about the streams of the lists, by address */
    private val haveEnd = HashMap<String, Boolean>()

    /** Called every few seconds while something is played, and when it's left */
    @MainThread
    fun onProgress(playlistManager: PlaylistManager, time: Long, length: Long, isEnded: Boolean) {
        unknown = null
        val media = playlistManager.getCurrentMedia() ?: return
        // Another application doesn't let its files be opened again later
        if (media.type != MediaWrapper.TYPE_VIDEO || media.uri.scheme == "content" || !isHistoryKept()) return
        val isOver = isEnded || length > 0L && time > length * END
        if (!IptvPlayer.isChannel(media.uri)) {
            val queue = playlistManager.getMediaList()
            val index = if (isOver) playlistManager.nextIndex else playlistManager.currentIndex
            save(queue.getOrNull(index)?.let { Saved(titleOf(it), queue.map { media -> media.uri.toString() }, index) }, media.uri.toString())
            return
        }
        val choice = IptvPlayer.choiceOf(media.uri) ?: return
        val group = IptvRepository.getInstance(AppContextProvider.appContext).lastGroup
        if (choice.channel.isEpisode || length > 0L && (IptvPlayer.isFile(media.uri) || haveEnd[choice.channel.url] == true)) {
            save(choice, group, isOver)
            if (choice.channel.url != IptvPlayer.startedWith) isOffered = true
        } else if (length > 0L && choice.channel.url !in haveEnd) unknown = Unknown(choice, group, isOver)
    }

    /** The player has been closed: the server of a stream can be asked if it has an end, see [HlsPlaylist.isComplete] */
    @MainThread
    fun onStopped() {
        val stream = unknown ?: return
        unknown = null
        AppScope.launch(Dispatchers.Main) {
            delay(CLOSING_TIME)
            val hasEnd = withContext(Dispatchers.IO) { HlsPlaylist.isComplete(stream.choice.channel, UserAgent.current) }
            haveEnd[stream.choice.channel.url] = hasEnd
            if (hasEnd) save(stream.choice, stream.group, stream.isOver)
        }
    }

    private fun save(choice: ChannelChoice, group: String, isOver: Boolean) {
        val channel = choice.channel
        // In the list of all the channels, what comes after the last episode is something else
        val next = if (isOver) choice.channels.getOrNull(choice.index + 1)?.takeIf { it.group == channel.group } else channel
        save(next?.let { Saved(titleOf(it), listOf(it.url), 0, group) }, channel.url)
        if (channel.isEpisode) keepEpisode(ChannelGroups.keyOf(channel.group), next?.name)
    }

    /**
     * @param group key of a list, see [ChannelGroups]
     * @return name of the episode where this season has been left, null if it's not one or if it has been watched until its
     * end. Its address can change when the season is sent again
     */
    fun episodeOf(group: String): String? = preferences.getString(KEY_EPISODE + group, null)

    private fun keepEpisode(group: String, name: String?) {
        if (name != episodeOf(group)) preferences.edit { putString(KEY_EPISODE + group, name) }
    }

    /** Without a name, a stream has the one of its address, whose parameters can be a password */
    private fun titleOf(media: MediaWrapper) = SentMedia.nameOf(media.uri) ?: media.title.orEmpty().substringBefore('?')

    /** "Episode 2" can be the one of any season */
    private fun titleOf(channel: IptvChannel) =
        if (channel.group.isEmpty() || channel.group in channel.name) channel.name else "${channel.name} · ${channel.group}"

    /** Goes back to it. A screen of the application must be visible */
    @MainThread
    fun play(context: Context) {
        val video = _saved.value ?: return
        isOffered = true
        AppScope.launch(Dispatchers.Main) {
            // Its list can have been removed
            if (video.group != null && IptvPlayer.playAgain(context, addressOf(context, video), video.group)) return@launch
            val queue = context.getFromMl { video.queue.map { it.toUri() }.map { getMedia(it) ?: MLServiceLocator.getAbstractMediaWrapper(it) } }
            val media = queue[video.index]
            if (video.group != null) withContext(Dispatchers.IO) { SentMedia.name(media, video.title) }
            media.type = MediaWrapper.TYPE_VIDEO
            MediaUtils.openList(context, queue, video.index)
        }
    }

    /** The season can have been sent again since, with other addresses */
    private suspend fun addressOf(context: Context, video: Saved): String {
        val address = video.queue[video.index]
        val episodes = IptvRepository.getInstance(context).awaitLoaded().channels.filter { it.isEpisode }
        return (episodes.firstOrNull { it.url == address } ?: episodes.firstOrNull { titleOf(it) == video.title })?.url ?: address
    }

    /** @param played address of what is being played */
    private fun save(video: Saved?, played: String) {
        val last = _saved.value
        // Something else can have been played until its end, such as a live channel sent by a phone
        if (video == last || video == null && last?.run { queue[index] } != played) return
        _saved.value = video
        Journal.add(if (video == null) "Nothing to continue anymore" else "To continue: ${video.title}")
        val text = video?.run { JSONObject().put("title", title).put("queue", JSONArray(queue)).put("index", index).put("group", group) }
        preferences.edit { putString(KEY_VIDEO, text?.toString().orEmpty()) }
    }

    private fun isHistoryKept(): Boolean {
        val settings = Settings.getInstance(AppContextProvider.appContext)
        return settings.getBoolean(PLAYBACK_HISTORY, true) && !settings.getBoolean(KEY_INCOGNITO, false)
    }

    private fun read(): Saved? {
        val text = preferences.getString(KEY_VIDEO, null) ?: return readPlayQueue()
        if (text.isEmpty()) return null
        return try {
            with(JSONObject(text)) {
                val addresses = getJSONArray("queue")
                val queue = (0 until addresses.length()).map { addresses.getString(it) }
                Saved(getString("title"), queue, getInt("index").takeIf { it in queue.indices } ?: return null, optString("group").ifEmpty { null })
            }
        } catch (e: JSONException) {
            Log.e(TAG, "Unable to read the last video", e)
            null
        }
    }

    /** The one of the version 21, which didn't keep the last video: it can be a series sent by a phone */
    private fun readPlayQueue(): Saved? {
        val settings = Settings.getInstance(AppContextProvider.appContext)
        val queue = settings.getString(KEY_MEDIA_LAST_PLAYLIST, null).orEmpty().split(' ').filter { it.isNotEmpty() }
        val index = settings.getInt(POSITION_IN_MEDIA_LIST, 0)
        val title = queue.getOrNull(index)?.let { SentMedia.nameOf(it.toUri()) } ?: return null
        return Saved(title, queue, index)
    }
}
