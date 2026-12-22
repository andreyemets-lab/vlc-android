// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.PlaybackServiceCallback
import org.videolan.vlc.media.PlayerController
import org.videolan.vlc.media.PlaylistOrchestrator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Plays the IPTV channels with the VLC player. The channels around the played one are put in the
 * play queue, so that the channel and next / previous keys of the remote switch between them.
 */
object IptvPlayer {

    /** The whole play queue is saved at each change: thousands of channels would make it slow */
    private const val MAX_QUEUE_SIZE = 300

    /** The keys can be pressed faster than the channels can be opened: only the last one is */
    private const val SWITCHING_DELAY = 400L

    /** Waiting times before opening again a channel which has stopped */
    private val RECONNECTION_DELAYS = longArrayOf(500L, 2_000L, 5_000L, 10_000L, 15_000L)

    /** The previous problems are over once a channel has been played for this time */
    private const val STABLE_PLAYBACK = 30_000L

    /** Some live channels have a length: the one of the part which can be watched again */
    private const val MAX_LIVE_LENGTH = 10 * 60_000L

    private val fileExtensions = setOf("mp4", "m4v", "mkv", "avi", "mov", "wmv", "webm", "mpg", "mpeg", "mp3", "m4a", "ogg", "flac")

    /** Channels put in the play queue, by address */
    private val queuedChannels = ConcurrentHashMap<String, IptvChannel>()

    /** Number of the first channel of the play queue in its group */
    private var firstNumber = 1

    private var switching: Job? = null
    private var switchingIndex = 0

    private var reconnection: Job? = null
    private var attempts = 0
    private var lastAttempt = 0L

    fun play(context: Context, channels: List<IptvChannel>, index: Int) {
        if (index !in channels.indices) return
        val start = (index - MAX_QUEUE_SIZE / 2).coerceIn(0, (channels.size - MAX_QUEUE_SIZE).coerceAtLeast(0))
        val queue = channels.subList(start, (start + MAX_QUEUE_SIZE).coerceAtMost(channels.size))
        firstNumber = start + 1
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

    fun isChannel(uri: Uri?): Boolean = uri != null && queuedChannels.containsKey(uri.toString())

    /** libVLC options needed to open this address, empty if it's not a channel */
    fun optionsFor(uri: Uri): List<String> = queuedChannels[uri.toString()]?.options.orEmpty()

    /**
     * Switches to another channel with the keys of the remote, even while the current one is loading.
     *
     * @param directionKeys true if the left and right keys can be used too. They do it only when there is nowhere to seek
     * @return true if the key has been used
     */
    @MainThread
    fun switchChannel(activity: Activity, service: PlaybackService, keyCode: Int, directionKeys: Boolean): Boolean {
        val queue = service.media
        if (queue.size < 2 || !isChannel(service.currentMediaWrapper?.uri)) return false
        val step = when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP -> 1
            KeyEvent.KEYCODE_CHANNEL_DOWN -> -1
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> when {
                !directionKeys || (service.isSeekable && service.length > 0L) -> return false
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                else -> -1
            }
            else -> return false
        }
        val index = ((if (switching?.isActive == true) switchingIndex else service.currentMediaPosition) + step).mod(queue.size)
        queuedChannels[queue[index].uri.toString()]?.let {
            activity.showChannelBanner(firstNumber + index, it, IptvRepository.getInstance(activity).state.value.guide)
        }
        reconnection?.cancel()
        attempts = 0
        switching?.cancel()
        switchingIndex = index
        switching = service.lifecycleScope.launch {
            delay(SWITCHING_DELAY)
            service.playIndex(index)
        }
        return true
    }

    /**
     * Opens again a live channel which has stopped: VLC goes to the next one as soon as the connection is lost.
     *
     * @param media the media which was being played
     * @return false if VLC must do what it usually does at the end of a media
     */
    @MainThread
    fun reconnect(service: PlaybackServiceCallback, playlistManager: PlaylistOrchestrator, player: PlayerController, media: MediaWrapper?): Boolean {
        if (media == null || !isChannel(media.uri) || canEnd(media.uri, player.getLength())) return false
        val current = playlistManager.getCurrentMedia()
        if (current !== media) {
            // The address was the one of a playlist, whose content has taken the place of the channel in the queue
            val channel = queuedChannels[media.uri.toString()]
            if (current != null && channel != null) {
                current.title = media.title
                current.artworkURL = media.artworkURL
                current.type = media.type
                queuedChannels[current.uri.toString()] = channel
            }
            return false
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastAttempt > STABLE_PLAYBACK) attempts = 0
        val waiting = RECONNECTION_DELAYS[attempts.coerceAtMost(RECONNECTION_DELAYS.lastIndex)]
        if (attempts > 0) service.showToast(service.getString(R.string.tvfork_channel_not_responding), Toast.LENGTH_SHORT)
        attempts++
        lastAttempt = now + waiting
        reconnection?.cancel()
        reconnection = playlistManager.launch {
            delay(waiting)
            // Another channel can have been chosen in the meantime
            if (playlistManager.getCurrentMedia() !== media) return@launch
            // Without its screen, the video player would open by itself
            if (media.type == MediaWrapper.TYPE_VIDEO && !player.isVideoPlaying() && !playlistManager.videoBackground) playlistManager.stop()
            else playlistManager.playIndex(playlistManager.currentIndex)
        }
        return true
    }

    /** The lists can have films and clips too */
    private fun canEnd(uri: Uri, length: Long) =
        length > MAX_LIVE_LENGTH || uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT) in fileExtensions

    private fun IptvChannel.toMedia(): MediaWrapper {
        val media = MLServiceLocator.getAbstractMediaWrapper(url.toUri())
        media.title = name
        media.artworkURL = logo
        // Opens the video player directly instead of waiting for the video track to be found
        if (!isRadio) media.type = MediaWrapper.TYPE_VIDEO
        queuedChannels[media.uri.toString()] = this
        return media
    }
}
