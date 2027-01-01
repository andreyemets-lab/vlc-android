// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.net.Uri
import androidx.annotation.MainThread
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.resources.AppContextProvider
import org.videolan.tools.AppScope
import org.videolan.vlc.gui.dialogs.adapters.VlcTrack
import org.videolan.vlc.media.PlayerController
import tvfork.diagnostics.Journal
import tvfork.http.UserAgent

/**
 * The subtitles told with an episode, which have files of their own: by its list, see [IptvChannel.subtitles], or by the device
 * which has sent it, see [SentMedia].
 */
object EpisodeSubtitles {

    /** What VLC lists with the subtitles to disable them */
    private const val NO_TRACK = "-1"

    /** "Серія 4 · From · Studio" */
    private val episodeNumber = Regex("""^\p{L}+ \d+ · """)

    /** The delays chosen by someone, by season */
    private val preferences by lazy { AppContextProvider.appContext.getSharedPreferences("tvfork_subtitles", Context.MODE_PRIVATE) }

    /** What the servers have told about the clock of their streams: the next one of the same server often has the same */
    private val starts = HashMap<String, Long>()

    /** What is being played. Its subtitles are only the ones told with it */
    private class Episode(val uri: Uri, val subtitles: List<String>, var delay: Long)

    private var episode: Episode? = null

    /** The disabled ones wait for the video, see [add] */
    private var areWaiting = false

    private var search: Job? = null

    /**
     * Delay, in microseconds, which the player has to add to the one chosen by someone: libVLC shows these subtitles too early
     * when the clock of the stream doesn't start with the video, see [HlsPlaylist.startOf].
     */
    @Volatile
    var correction = 0L
        private set

    /** @return their addresses with their names, the first ones are the ones to show */
    fun of(uri: Uri): List<String> = IptvPlayer.channelOf(uri)?.subtitles.orEmpty().ifEmpty { SentMedia.subtitlesOf(uri) }

    /** They have been chosen or disabled by someone, not by the player */
    fun onChosen(uri: Uri?, isShown: Boolean) {
        if (uri != null && of(uri).isNotEmpty()) SentMedia.areSubtitlesShown = isShown
    }

    /**
     * Must be called as soon as any media is given to the player: its subtitles can start with it.
     *
     * While the video isn't opened yet, libVLC shows the first ones it gets even if it's asked not to. Those which are
     * disabled, but which can still be chosen, are only added later.
     */
    @MainThread
    fun add(uri: Uri, player: PlayerController) {
        search?.cancel()
        correction = 0L
        episode = null
        val subtitles = of(uri).ifEmpty { return }
        episode = Episode(uri, subtitles, preferences.getLong(seasonOf(uri), 0L))
        areWaiting = !SentMedia.areSubtitlesShown
        if (!areWaiting) subtitles.forEachIndexed { index, it -> player.addSubtitleTrack(addressOf(it), index == 0) }
        correction = starts[uri.host.orEmpty()] ?: 0L
        search = AppScope.launch(Dispatchers.Main) {
            val stream = IptvPlayer.channelOf(uri) ?: IptvChannel(name = "", url = uri.toString())
            val start = withContext(Dispatchers.IO) { HlsPlaylist.startOf(stream, UserAgent.current) } ?: return@launch
            starts[uri.host.orEmpty()] = start
            if (start == correction) return@launch
            Journal.add("Subtitles: the clock of the stream starts at ${start / 10_000L / 100.0} s")
            correction = start
            episode?.let { player.setSpuDelay(it.delay) }
        }
    }

    /** Must be called when a media starts, after VLC has restored the tracks and the delay of the last time */
    @MainThread
    fun onStarted(player: PlayerController) {
        val episode = episode ?: return
        player.setSpuDelay(episode.delay)
        if (areWaiting) episode.subtitles.forEach { player.addSubtitleTrack(addressOf(it), false) }
        areWaiting = false
    }

    /** Someone has chosen this delay, in microseconds: it's kept for the whole season, whose episodes often need the same one */
    @MainThread
    fun onDelayed(delay: Long) {
        val episode = episode ?: return
        episode.delay = delay
        val season = seasonOf(episode.uri)
        preferences.edit { if (delay == 0L) remove(season) else putLong(season, delay) }
    }

    /** The same for the seasons of the lists and for the ones sent by a phone */
    private fun seasonOf(uri: Uri): String =
        IptvPlayer.channelOf(uri)?.group?.ifEmpty { null } ?: SentMedia.nameOf(uri)?.replaceFirst(episodeNumber, "") ?: uri.toString()

    private fun addressOf(subtitles: String) = subtitles.substringBefore('#').toUri()

    /**
     * VLC only numbers the subtitles which come from other files, and doesn't tell which file they come from: the names are
     * given in the same order, when none of them is missing.
     *
     * @param tracks the subtitles which can be chosen, as VLC shows them
     */
    fun nameTracks(uri: Uri?, tracks: Array<out VlcTrack>?): Array<out VlcTrack>? {
        val subtitles = uri?.let { of(it) }.orEmpty()
        val added = tracks.orEmpty().filter { it.getId() != NO_TRACK }
        if (subtitles.isEmpty() || added.size != subtitles.size) return tracks
        val names = added.map { it.getId() }.zip(subtitles.map { Uri.decode(it.substringAfter('#', "")).trim() }).toMap()
        return tracks?.map { track -> names[track.getId()]?.takeIf { it.isNotEmpty() }?.let { NamedTrack(track, it) } ?: track }?.toTypedArray()
    }

    private class NamedTrack(track: VlcTrack, private val label: String) : VlcTrack by track {
        override fun getName() = label
    }
}
