// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.videolan.medialibrary.MLServiceLocator
import org.videolan.medialibrary.Tools
import org.videolan.medialibrary.interfaces.media.MediaWrapper
import org.videolan.resources.AppContextProvider
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.gui.dialogs.adapters.VlcTrack
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.media.MediaUtils
import org.videolan.vlc.media.PlaybackServiceCallback
import org.videolan.vlc.media.PlayerController
import org.videolan.vlc.media.PlaylistOrchestrator
import tvfork.diagnostics.Journal
import tvfork.http.UserAgent
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * A channel with the list where it has been chosen: the keys of the remote go to its neighbours,
 * or to the ones having the typed number.
 */
internal class ChannelChoice(val channels: List<IptvChannel>, val index: Int) {
    val channel: IptvChannel get() = channels[index]
    val number: Int get() = index + 1

    /** After the last channel comes the first one */
    fun move(step: Int) = ChannelChoice(channels, (index + step).mod(channels.size))

    override fun equals(other: Any?) = other is ChannelChoice && other.channel.url == channel.url
    override fun hashCode() = channel.url.hashCode()
}

/**
 * Plays the IPTV channels with the VLC player. The channels around the played one are put in the
 * play queue, so that the next / previous keys of the remote switch between them.
 */
object IptvPlayer {

    /** What VLC has to do when a media has ended */
    enum class Next { PLAY_NEXT, STOP, NOTHING }

    /** The whole play queue is saved at each change: thousands of channels would make it slow */
    private const val MAX_QUEUE_SIZE = 300

    /** The keys can be pressed faster than the channels can be opened: only the last one is */
    private const val SWITCHING_DELAY = 400L

    /** A chosen channel is said to be playing during this time, even if the player hasn't got it yet */
    private const val OPENING_TIME = 8_000L
    private const val SERVICE_TIMEOUT = 10_000L

    /** Waiting times before opening again a channel which has stopped */
    private val RECONNECTION_DELAYS = longArrayOf(500L, 2_000L, 5_000L, 10_000L, 15_000L)

    /** The previous problems are over once a channel has been played for this time */
    private const val STABLE_PLAYBACK = 30_000L

    /** Some live channels have a length: the one of the part which can be watched again */
    private const val MAX_LIVE_LENGTH = 10 * 60_000L

    /** What VLC lists with the subtitles to disable them */
    private const val NO_TRACK = "-1"

    private val fileExtensions = setOf("mp4", "m4v", "mkv", "avi", "mov", "wmv", "webm", "mpg", "mpeg", "mp3", "m4a", "ogg", "flac")

    /** Channels put in the play queue, by address */
    private val queuedChannels = ConcurrentHashMap<String, IptvChannel>()

    /** List whose channels are in the play queue, and position in this list of the first one of the queue */
    private var queuedList = emptyList<IptvChannel>()
    private var queueStart = 0

    /** Last chosen channel. It can still be loading, or something else can have been played since */
    private var choice: ChannelChoice? = null
    private var chosenAt = 0L
    private val history = ChannelHistory<ChannelChoice>()

    /** Address of the channel chosen on the first screen, where it keeps the focus. Others can have been played since */
    internal var startedWith: String? = null
        private set

    /** Opening of the last chosen channel: it waits for the end of the [currentOpening] */
    private var opening: Job? = null
    private var currentOpening: Job? = null

    /** The player can't open two channels at the same time */
    private val openingLock = Mutex()

    /** When the player has been asked for the channel which isn't on the screen yet, 0 when there isn't any */
    private var waitingSince = 0L

    private var reconnection: Job? = null
    private var attempts = 0
    private var lastAttempt = 0L

    /**
     * Plays a channel of the list shown on the TV.
     *
     * @param group key of the list, see [ChannelGroups]
     */
    @MainThread
    fun play(context: Context, group: String, channels: List<IptvChannel>, index: Int) {
        if (index !in channels.indices) return
        IptvRepository.getInstance(context).lastGroup = group
        startedWith = channels[index].url
        choose(ChannelChoice(channels, index))
        val queue = fillQueue(channels, index)
        MediaUtils.openList(context, queue, index - queueStart)
    }

    /**
     * Plays a channel chosen on a phone or over the video. A screen of the application must be visible on the TV.
     */
    @MainThread
    suspend fun change(context: Context, group: String, channels: List<IptvChannel>, index: Int) {
        if (index !in channels.indices) return
        if (PlaybackService.instance == null) PlaybackService.start(context)
        val service = withTimeoutOrNull(SERVICE_TIMEOUT) { PlaybackService.serviceFlow.filterNotNull().first() } ?: return
        IptvRepository.getInstance(context).lastGroup = group
        val next = ChannelChoice(channels, index)
        // As with the keys of the remote
        (AppContextProvider.currentActivity as? VideoPlayerActivity)?.showChannelBanner(next)
        open(service, next)
    }

    /**
     * Plays the channel having this [location] as it was before: in the same list, with the same number.
     *
     * @param group key of this list, see [ChannelGroups]
     * @return false if there is no such channel
     */
    suspend fun playAgain(context: Context, location: String, group: String = IptvRepository.getInstance(context).lastGroup): Boolean {
        val repository = IptvRepository.getInstance(context)
        if (repository.sources.value.isEmpty()) return false
        val state = repository.awaitLoaded()
        val (list, index) = withContext(Dispatchers.Default) {
            val url = state.channels.firstOrNull { it.url == location || Tools.encodeVLCMrl(it.url) == location }?.url
            val channels = state.channelsOf(group, repository.favorites.value)
            val index = channels.indexOfFirst { it.url == url }
            if (index >= 0) channels to index else state.channels to state.channels.indexOfFirst { it.url == url }
        }
        if (index < 0) return false
        withContext(Dispatchers.Main) { play(context, group, list, index) }
        return true
    }

    fun isChannel(uri: Uri?): Boolean = uri != null && queuedChannels.containsKey(uri.toString())

    /** The channel on the screen or about to be there, null if something else is played */
    @MainThread
    internal fun currentChoice(): ChannelChoice? = choice?.takeIf {
        isChannel(PlaybackService.instance?.currentMediaWrapper?.uri) || SystemClock.elapsedRealtime() - chosenAt < OPENING_TIME
    }

    @MainThread
    fun currentChannel(): IptvChannel? = currentChoice()?.channel

    /** The channel having the address of the played media, null if another one has been chosen in the meantime */
    @MainThread
    internal fun choiceOf(uri: Uri): ChannelChoice? = choice?.takeIf { it.channel.url == queuedChannels[uri.toString()]?.url }

    /** Opens another channel, or this one again. If [wait] is true, only the last one of several fast changes is opened */
    @MainThread
    internal fun open(service: PlaybackService, next: ChannelChoice, wait: Boolean = false) {
        choose(next)
        opening = service.lifecycleScope.launch {
            if (wait) delay(SWITCHING_DELAY)
            openingLock.withLock {
                // Another channel can have been chosen in the meantime, or the player closed
                if (choice !== next) return@withLock
                currentOpening = coroutineContext.job
                val position = next.index - queueStart
                val queued = service.media.getOrNull(position)?.let { queuedChannels[it.uri.toString()] }
                if (queued?.url == next.channel.url && queuedList == next.channels) service.playlistManager.playIndex(position)
                else {
                    val queue = fillQueue(next.channels, next.index)
                    service.playlistManager.load(queue, next.index - queueStart)
                }
            }
        }
    }

    /**
     * Goes back to the last channel which has been watched.
     *
     * @return this channel, null if there isn't any
     */
    @MainThread
    internal fun openPrevious(service: PlaybackService): ChannelChoice? = history.back()?.also { open(service, it) }

    /** The screen of the player is being left: a channel opened at the same time would bring it back */
    @MainThread
    fun onLeaving() {
        opening?.cancel()
        currentOpening?.cancel()
        reconnection?.cancel()
    }

    @MainThread
    fun onStopped() {
        onLeaving()
        if (choice != null) Journal.add("Player closed")
        choice = null
        waitingSince = 0L
        history.open(null, SystemClock.elapsedRealtime())
        LastVideo.onStopped()
    }

    private fun choose(next: ChannelChoice) {
        reconnection?.cancel()
        attempts = 0
        choice = next
        chosenAt = SystemClock.elapsedRealtime()
        history.open(next, chosenAt)
        wait(next)
    }

    private fun wait(next: ChannelChoice) {
        waitingSince = SystemClock.elapsedRealtime()
        Journal.add("Channel ${next.number} of ${next.channels.size}: ${next.channel.name}")
    }

    /**
     * Called each time a media is about to be opened, even when nothing here has chosen it: the
     * play queue, the media keys and the end of a media can do it too.
     *
     * @param position the one of the media in the play queue
     * @return the libVLC options needed by this address, none if it's not a channel
     */
    @MainThread
    fun onOpening(uri: Uri, position: Int): List<String> {
        val channel = queuedChannels[uri.toString()]
        // While a channel waits to be opened, this one can only be the one chosen before
        if (opening?.isActive != true && channel?.url != choice?.channel?.url) {
            choice = channel?.let {
                val expected = queueStart + position
                val index = if (queuedList.getOrNull(expected)?.url == it.url) expected else queuedList.indexOfFirst { other -> other.url == it.url }
                if (index >= 0) ChannelChoice(queuedList, index) else ChannelChoice(listOf(it), 0)
            }
            choice?.let { wait(it) }
        }
        history.open(choice, SystemClock.elapsedRealtime())
        return channel?.options.orEmpty()
    }

    /** @return addresses of the subtitles told for a media with their names, see [IptvChannel.subtitles] */
    fun subtitlesOf(uri: Uri): List<String> = queuedChannels[uri.toString()]?.subtitles.orEmpty().ifEmpty { SentMedia.subtitlesOf(uri) }

    /** The subtitles have been chosen or disabled by someone, not by the player */
    fun onSubtitlesChosen(uri: Uri?, isShown: Boolean) {
        if (uri != null && subtitlesOf(uri).isNotEmpty()) SentMedia.areSubtitlesShown = isShown
    }

    /** They wait for the video, see [addSubtitles] */
    private var disabledSubtitles: List<String> = emptyList()

    /**
     * Must be called as soon as a media is given to the player: its subtitles can start with it.
     *
     * While the video isn't opened yet, libVLC shows the first ones it gets even if it's asked not to. Those which are
     * disabled, but which can still be chosen, are only added later.
     */
    @MainThread
    fun addSubtitles(uri: Uri, player: PlayerController) {
        val subtitles = subtitlesOf(uri)
        val areShown = SentMedia.areSubtitlesShown
        disabledSubtitles = if (areShown) emptyList() else subtitles
        if (areShown) subtitles.forEachIndexed { index, it -> player.addSubtitleTrack(addressOfSubtitles(it), index == 0) }
    }

    /** Must be called when a media starts, after VLC has chosen the tracks of the last time again */
    @MainThread
    fun addDisabledSubtitles(player: PlayerController) {
        disabledSubtitles.forEach { player.addSubtitleTrack(addressOfSubtitles(it), false) }
        disabledSubtitles = emptyList()
    }

    private fun addressOfSubtitles(subtitles: String) = subtitles.substringBefore('#').toUri()

    /**
     * VLC only numbers the subtitles which come from other files, and doesn't tell which file they come from: the names are
     * given in the same order, when none of them is missing.
     *
     * @param tracks the subtitles which can be chosen, as VLC shows them
     */
    fun nameSubtitles(uri: Uri?, tracks: Array<out VlcTrack>?): Array<out VlcTrack>? {
        val subtitles = uri?.let { subtitlesOf(it) }.orEmpty()
        val added = tracks.orEmpty().filter { it.getId() != NO_TRACK }
        if (subtitles.isEmpty() || added.size != subtitles.size) return tracks
        val names = added.map { it.getId() }.zip(subtitles.map { Uri.decode(it.substringAfter('#', "")).trim() }).toMap()
        return tracks?.map { track -> names[track.getId()]?.takeIf { it.isNotEmpty() }?.let { NamedTrack(track, it) } ?: track }?.toTypedArray()
    }

    private class NamedTrack(track: VlcTrack, private val label: String) : VlcTrack by track {
        override fun getName() = label
    }

    /** Must be called for each media put in the play queue: VLC doesn't keep everything about them */
    fun prepare(media: MediaWrapper) {
        if (!isChannel(media.uri) && SentMedia.isVideo(media)) media.type = MediaWrapper.TYPE_VIDEO
        restoreName(media)
    }

    /**
     * libVLC names a stream after the end of its address, with its parameters: neither readable, nor
     * always meant to be seen. The channels keep the name that they have in their list, the other media
     * the one given by the device which has sent them.
     */
    fun restoreName(media: MediaWrapper) {
        val name = queuedChannels[media.uri.toString()]?.name ?: SentMedia.nameOf(media.uri) ?: return
        media.title = name
        media.setDisplayTitle(name)
    }

    /** The media opened last is playing */
    @MainThread
    fun onPlaying() {
        val now = SystemClock.elapsedRealtime()
        history.playing(now)
        if (waitingSince != 0L) Journal.add("Playing after ${(now - waitingSince) / 100L / 10.0} s")
        waitingSince = 0L
    }

    /**
     * Opens again a live channel which has stopped: VLC goes to the next one as soon as the connection is lost.
     * The films and the episodes of the lists are played one after the other, but not in a loop.
     *
     * @param media the media which was being played
     */
    @MainThread
    fun onEnded(service: PlaybackServiceCallback, playlistManager: PlaylistOrchestrator, player: PlayerController, media: MediaWrapper?): Next {
        val channel = media?.let { queuedChannels[it.uri.toString()] } ?: return Next.PLAY_NEXT
        val length = player.getLength()
        if (canEnd(channel, media.uri, length)) return if (isLast(playlistManager)) Next.STOP else Next.PLAY_NEXT
        val current = playlistManager.getCurrentMedia()
        if (current !== media) {
            // The address was the one of a playlist, whose content has taken the place of the channel in the queue
            if (current != null) {
                current.title = media.title
                current.artworkURL = media.artworkURL
                current.type = media.type
                queuedChannels[current.uri.toString()] = channel
            }
            return Next.PLAY_NEXT
        }
        reconnection?.cancel()
        reconnection = playlistManager.launch {
            val isEpisode = length > 0L && withContext(Dispatchers.IO) { HlsPlaylist.isComplete(channel, UserAgent.current) }
            // Another channel can have been chosen in the meantime
            if (playlistManager.getCurrentMedia() !== media) return@launch
            if (!isEpisode) reconnect(service, playlistManager, player, media)
            else if (isLast(playlistManager)) playlistManager.stop()
            else playlistManager.next()
        }
        return Next.NOTHING
    }

    private suspend fun reconnect(service: PlaybackServiceCallback, playlistManager: PlaylistOrchestrator, player: PlayerController, media: MediaWrapper) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAttempt > STABLE_PLAYBACK) attempts = 0
        val waiting = RECONNECTION_DELAYS[attempts.coerceAtMost(RECONNECTION_DELAYS.lastIndex)]
        if (attempts > 0) service.showToast(service.getString(R.string.tvfork_channel_not_responding), Toast.LENGTH_SHORT)
        attempts++
        lastAttempt = now + waiting
        waitingSince = lastAttempt
        Journal.add("The channel has stopped, attempt $attempts in ${waiting / 1_000.0} s")
        delay(waiting)
        openingLock.withLock {
            // Another channel can have been chosen in the meantime
            if (playlistManager.getCurrentMedia() !== media) return@withLock
            // Without its screen, the video player would open by itself
            if (media.type == MediaWrapper.TYPE_VIDEO && !player.isVideoPlaying() && !playlistManager.videoBackground) playlistManager.stop()
            else playlistManager.playIndex(playlistManager.currentIndex)
        }
    }

    private fun isLast(playlistManager: PlaylistOrchestrator): Boolean {
        val position = playlistManager.currentIndex
        // Something else can have been added after the channels: the next one is only before when there is nothing after
        return queueStart + position >= queuedList.lastIndex && playlistManager.nextIndex <= position
    }

    /** The lists can have films and clips too. The short streams need more than that, see [HlsPlaylist] */
    private fun canEnd(channel: IptvChannel, uri: Uri, length: Long) = channel.isEpisode || length > MAX_LIVE_LENGTH || isFile(uri)

    /** True if it can't be a live channel. A radio can have such an address too, but it has no length */
    internal fun isFile(uri: Uri) = uri.lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT) in fileExtensions

    /** Prepares the play queue for a channel of this list */
    private fun fillQueue(channels: List<IptvChannel>, index: Int): List<MediaWrapper> {
        queueStart = (index - MAX_QUEUE_SIZE / 2).coerceIn(0, (channels.size - MAX_QUEUE_SIZE).coerceAtLeast(0))
        queuedList = channels
        return channels.subList(queueStart, (queueStart + MAX_QUEUE_SIZE).coerceAtMost(channels.size)).map { it.toMedia() }
    }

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
