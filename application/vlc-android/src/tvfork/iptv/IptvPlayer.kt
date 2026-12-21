// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.vlc.media.MediaUtils
import java.util.concurrent.ConcurrentHashMap

/**
 * Plays the IPTV channels with the VLC player. The channels around the played one are put in the
 * play queue, so that the channel and next / previous keys of the remote switch between them.
 */
object IptvPlayer {

    /** The whole play queue is saved at each change: thousands of channels would make it slow */
    private const val MAX_QUEUE_SIZE = 300

    private val mediaOptions = ConcurrentHashMap<String, List<String>>()

    fun play(context: Context, channels: List<IptvChannel>, index: Int) {
        if (index !in channels.indices) return
        val start = (index - MAX_QUEUE_SIZE / 2).coerceIn(0, (channels.size - MAX_QUEUE_SIZE).coerceAtLeast(0))
        val queue = channels.subList(start, (start + MAX_QUEUE_SIZE).coerceAtMost(channels.size))
        MediaUtils.openList(context, queue.map { it.toMedia() }, index - start)
    }

    /**
     * Finds the channel played at [location], and the channels of its group.
     */
    suspend fun find(context: Context, location: String): Pair<List<IptvChannel>, Int>? {
        val repository = IptvRepository.getInstance(context)
        if (repository.sources.value.isEmpty()) return null
        val state = repository.awaitLoaded()
        return withContext(Dispatchers.Default) {
            val channel = state.channels.firstOrNull { it.url == location || Tools.encodeVLCMrl(it.url) == location }
                ?: return@withContext null
            val group = state.groups.first { it.name == channel.group }.channels
            group to group.indexOf(channel)
        }
    }

    /** libVLC options needed to open this address, empty if it's not a channel */
    @JvmStatic
    fun optionsFor(uri: Uri): List<String> = mediaOptions[uri.toString()].orEmpty()

    private fun IptvChannel.toMedia(): MediaWrapper {
        val media = MLServiceLocator.getAbstractMediaWrapper(url.toUri())
        media.title = name
        media.artworkURL = logo
        // Opens the video player directly instead of waiting for the video track to be found
        if (!isRadio) media.type = MediaWrapper.TYPE_VIDEO
        if (options.isNotEmpty()) mediaOptions[media.uri.toString()] = options
        return media
    }
}
