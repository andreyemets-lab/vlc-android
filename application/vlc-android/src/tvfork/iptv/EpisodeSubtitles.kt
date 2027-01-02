// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.videolan.resources.AppContextProvider
import org.videolan.tools.AppScope
import org.videolan.vlc.R
import org.videolan.vlc.gui.dialogs.adapters.VlcTrack
import org.videolan.vlc.media.PlayerController
import tvfork.diagnostics.Journal
import tvfork.http.UserAgent
import java.io.File
import java.io.IOException

/**
 * The subtitles told with an episode, which have files of their own: by its list, see [IptvChannel.subtitles], or by the device
 * which has sent it, see [SentMedia].
 *
 * They are often made for another version of the episode, which starts a few seconds sooner or later. The player gets a copy of
 * them, moved to where someone speaks: see [SubtitleSync].
 */
object EpisodeSubtitles {

    /** What VLC lists with the subtitles to disable them */
    private const val NO_TRACK = "-1"

    /** Some only have the signs and the songs: too few to be compared, but they are made for the video they come with */
    private const val MIN_COMPARED_CUES = 50

    /** When they are compared, in seconds of sound */
    private val comparisons = 2 * 60..12 * 60 step 60

    /** The first ones are shown as they are if they still can't be compared after this time */
    private const val MAX_WAITING_TIME = 60_000L

    private const val LOW_PRIORITY = 5 * Process.THREAD_PRIORITY_LESS_FAVORABLE

    /** "Серія 4 · From · Studio" */
    private val episodeNumber = Regex("""^\p{L}+ \d+ · """)

    private val notMoved = SubtitleSync.Fit(1.0, 0.0, 0.0)

    /** By season: the delays chosen by someone, and how each of its subtitles has to be moved */
    private val preferences by lazy { AppContextProvider.appContext.getSharedPreferences("tvfork_subtitles", Context.MODE_PRIVATE) }

    private val directory by lazy { File(AppContextProvider.appContext.cacheDir, "subtitles") }

    /**
     * @property key the one of the same subtitles in the whole season
     * @property text null for a kind of file which can't be moved
     */
    private class Subtitles(val address: String, val name: String, val key: String, val text: SubtitleText?) {

        /** What the player has, null if it doesn't have these subtitles yet */
        var fit: SubtitleSync.Fit? = null

        /** For the journal */
        override fun toString() = "Subtitles ${name.ifEmpty { "without a name" }}"
    }

    /** What is being played */
    private class Episode(val uri: Uri, val addresses: List<String>) {

        val season = seasonOf(uri)

        /** Chosen by someone, in microseconds */
        var delay = preferences.getLong(season, 0L)

        /** When the first picture is shown, in microseconds: see [HlsPlaylist.startOf]. null if the server doesn't tell it */
        var start: Long? = null

        /** The ones which are shown unless someone chooses something else */
        var first: Subtitles? = null

        /** What the player has, in its order. null for the ones which have been replaced */
        @Volatile
        var tracks = emptyList<Subtitles?>()

        val isStarted = CompletableDeferred<Unit>()

        val isShown = CompletableDeferred<Unit>().apply { if (SentMedia.areSubtitlesShown) complete(Unit) }

        @Volatile
        var isChosen = false
    }

    @Volatile
    private var episode: Episode? = null
    private var preparation: Job? = null

    /**
     * Delay, in microseconds, which the player has to add to the one chosen by someone: libVLC follows the clock of the stream,
     * whereas the one of the subtitles starts with the video. It can't be put in the subtitles: libVLC would get them too late,
     * as it waits for the time of the video to read them.
     */
    val correction: Long get() = episode?.start ?: 0L

    /** @return their addresses with their names, the first ones are the ones to show */
    fun of(uri: Uri): List<String> = IptvPlayer.channelOf(uri)?.subtitles.orEmpty().ifEmpty { SentMedia.subtitlesOf(uri) }

    /** They have been chosen or disabled by someone, not by the player */
    fun onChosen(uri: Uri?, isShown: Boolean) {
        if (uri == null || of(uri).isEmpty()) return
        SentMedia.areSubtitlesShown = isShown
        val episode = episode?.takeIf { it.uri == uri } ?: return
        episode.isChosen = true
        if (isShown) episode.isShown.complete(Unit)
    }

    /** Must be called as soon as any media is given to the player: its subtitles are ready when it starts, or a little later */
    @MainThread
    fun add(uri: Uri, player: PlayerController) {
        onStopped()
        val next = Episode(uri, of(uri).ifEmpty { return })
        episode = next
        preparation = AppScope.launch(Dispatchers.Main) { prepare(next, player) }
    }

    /** Must be called when a media starts, after VLC has restored the tracks and the delay of the last time */
    @MainThread
    fun onStarted(player: PlayerController) {
        val episode = episode ?: return
        player.setSpuDelay(episode.delay)
        episode.isStarted.complete(Unit)
    }

    @MainThread
    fun onStopped() {
        preparation?.cancel()
        preparation = null
        episode = null
    }

    /** Someone has chosen this delay, in microseconds: it's kept for the whole season, whose episodes often need the same one */
    @MainThread
    fun onDelayed(delay: Long) {
        val episode = episode ?: return
        episode.delay = delay
        preferences.edit { if (delay == 0L) remove(episode.season) else putLong(episode.season, delay) }
    }

    /** The same for the seasons of the lists and for the ones sent by a phone */
    private fun seasonOf(uri: Uri): String =
        IptvPlayer.channelOf(uri)?.group?.ifEmpty { null } ?: SentMedia.nameOf(uri)?.replaceFirst(episodeNumber, "") ?: uri.toString()

    private suspend fun prepare(episode: Episode, player: PlayerController) = coroutineScope {
        val stream = IptvPlayer.channelOf(episode.uri) ?: IptvChannel(name = "", url = episode.uri.toString())
        val start = async(Dispatchers.IO) {
            directory.listFiles()?.forEach { it.delete() }
            HlsPlaylist.startOf(stream, UserAgent.current)
        }
        val subtitles = List(episode.addresses.size) { async(Dispatchers.IO) { read(episode, it) } }.awaitAll().filterNotNull()
        episode.first = subtitles.firstOrNull() ?: return@coroutineScope
        episode.start = start.await()
        // Before that, libVLC shows the first ones it gets even if it's asked not to
        episode.isStarted.await()
        player.setSpuDelay(episode.delay)

        val (compared, others) = subtitles.partition { it.text != null && it.text.cues.size >= MIN_COMPARED_CUES }
        others.forEach { show(it, notMoved, episode, player) }
        compared.forEach { subtitles -> savedFit(subtitles)?.let { show(subtitles, it, episode, player) } }
        val unknown = compared.filterNot { isSaved(it) }
        if (unknown.isEmpty()) return@coroutineScope
        if (episode.isShown.isCompleted && episode.first.let { it in unknown && it?.fit == null })
            Toast.makeText(AppContextProvider.appContext, R.string.tvfork_matching_subtitles, Toast.LENGTH_LONG).show()
        val waiting = launch {
            if (episode.isShown.isCompleted) delay(MAX_WAITING_TIME)
            unknown.forEach { show(it, null, episode, player) }
        }
        episode.isShown.await()
        try {
            compare(unknown, stream, episode, player)
        } catch (e: IOException) {
            Journal.add("Subtitles: ${e.message}")
        }
        waiting.cancel()
        unknown.forEach { show(it, null, episode, player) }
    }

    /**
     * @param index the one of its address
     * @return null if the server doesn't give it
     */
    @WorkerThread
    private fun read(episode: Episode, index: Int): Subtitles? {
        val address = episode.addresses[index].substringBefore('#')
        val name = Uri.decode(episode.addresses[index].substringAfter('#', "")).trim()
        val text = try {
            SubtitleText.download(address, UserAgent.current)
        } catch (e: IOException) {
            Journal.add("Subtitles ${index + 1}: unable to read them, ${e.javaClass.simpleName}")
            return null
        }
        return Subtitles(address, name, "${episode.season}\n${name.ifEmpty { index }}", text.takeIf { it.cues.isNotEmpty() })
    }

    /** Finds where someone speaks in the stream, and moves the subtitles there */
    private suspend fun compare(subtitles: List<Subtitles>, stream: IptvChannel, episode: Episode, player: PlayerController) {
        val began = SystemClock.elapsedRealtime()
        val sound = withContext(Dispatchers.IO) { HlsPlaylist.soundOf(stream, UserAgent.current) } ?: return
        StreamVoices(sound).use { voices ->
            val remaining = LinkedHashMap<Subtitles, SubtitleSync>()
            for (length in comparisons) {
                val isOver = inBackground {
                    while (voices.length < length && voices.readMore()) ensureActive()
                    voices.length < length
                }
                val start = voices.start ?: return
                if (episode.start == null) {
                    episode.start = start
                    player.setSpuDelay(episode.delay)
                }
                // The sound and the pictures don't start exactly at the same time
                val difference = (start - (episode.start ?: start)) / 1_000_000.0
                if (length == comparisons.first) subtitles.associateWithTo(remaining) { it ->
                    SubtitleSync(it.text!!.cues, savedFit(it)?.let { fit -> SubtitleSync.Fit(fit.scale, fit.delay - difference, fit.likeness) })
                }
                val levels = voices.levels
                for ((it, sync) in remaining.toList()) {
                    val found = inBackground { sync.find(levels) } ?: continue
                    val fit = SubtitleSync.Fit(found.scale, found.delay + difference, found.likeness)
                    Journal.add("$it: moved by %.2f s, speed %.3f, likeness %.2f with %d s of sound, after %d s"
                        .format(fit.delay, fit.scale, fit.likeness, voices.length, (SystemClock.elapsedRealtime() - began) / 1_000))
                    remaining.remove(it)
                    save(it, fit)
                    show(it, fit, episode, player)
                }
                if (remaining.isEmpty()) return
                if (isOver) break
            }
            Journal.add("${remaining.keys.joinToString()}: nothing like them in ${voices.length} s of sound")
            // It was enough to find it: nobody has to wait for them the next time
            if (voices.length >= comparisons.last / 2) remaining.keys.forEach { save(it, it.fit ?: notMoved) }
        }
    }

    /** The video goes first */
    private suspend fun <T> inBackground(block: CoroutineScope.() -> T): T = withContext(Dispatchers.IO) {
        val priority = Process.getThreadPriority(Process.myTid())
        Process.setThreadPriority(LOW_PRIORITY)
        try {
            block()
        } finally {
            Process.setThreadPriority(priority)
        }
    }

    /** What these subtitles have needed in the last episode, null for the first one */
    private fun savedFit(subtitles: Subtitles): SubtitleSync.Fit? {
        val (scale, delay) = preferences.getString(subtitles.key, null)?.split(';') ?: return null
        return SubtitleSync.Fit(scale.toDouble(), delay.toDouble(), 0.0)
    }

    /** @return true if the last episode was this one */
    private fun isSaved(subtitles: Subtitles) =
        preferences.getString(subtitles.key, null)?.substringAfterLast(';') == subtitles.address.hashCode().toString()

    private fun save(subtitles: Subtitles, fit: SubtitleSync.Fit) =
        preferences.edit { putString(subtitles.key, "${fit.scale};${fit.delay};${subtitles.address.hashCode()}") }

    /**
     * Gives some subtitles to the player, instead of the ones it has.
     *
     * @param fit null when it isn't known: they aren't moved, and don't replace anything
     */
    @MainThread
    private suspend fun show(subtitles: Subtitles, fit: SubtitleSync.Fit?, episode: Episode, player: PlayerController) {
        fun isShown() = subtitles.fit.let { it != null && (fit == null || it.isCloseTo(fit)) }
        if (isShown()) return
        val uri = withContext(Dispatchers.IO) { copy(subtitles, fit ?: notMoved) }
        // It can have been given in the meantime
        if (isShown()) return
        val index = episode.tracks.indexOf(subtitles)
        val isSelected = if (index >= 0) isSelected(index, episode, player)
            else subtitles === episode.first && !episode.isChosen && SentMedia.areSubtitlesShown
        player.addSubtitleTrack(uri, isSelected)
        episode.tracks = episode.tracks.map { if (it === subtitles) null else it } + subtitles
        subtitles.fit = fit ?: notMoved
    }

    /** @return the address of the moved subtitles */
    @WorkerThread
    private fun copy(subtitles: Subtitles, fit: SubtitleSync.Fit): Uri {
        val address = subtitles.address.toUri()
        val text = subtitles.text ?: return address
        // libVLC looks for the language between the last two dots, even if they are in the name of a folder
        val file = File(directory, "${System.nanoTime()}.und.${text.extension}")
        return try {
            directory.mkdirs()
            text.save(file, fit.scale, fit.delay)
            Uri.fromFile(file)
        } catch (e: IOException) {
            Journal.add("$subtitles: unable to save them, ${e.javaClass.simpleName}")
            address
        }
    }

    /** @param index the one in [Episode.tracks] */
    private fun isSelected(index: Int, episode: Episode, player: PlayerController): Boolean {
        val tracks = player.getSpuTracks().orEmpty().map { it.getId() }.filter { it != NO_TRACK }
        val selected = player.getSpuTrack()
        return if (tracks.size == episode.tracks.size) tracks[index] == selected else selected != NO_TRACK
    }

    /**
     * VLC only numbers the subtitles which come from other files, and doesn't tell which file they come from: the names are
     * given in the same order, when none of them is missing. The ones which have been replaced aren't shown anymore.
     *
     * @param tracks the subtitles which can be chosen, as VLC shows them
     */
    fun nameTracks(uri: Uri?, tracks: Array<out VlcTrack>?): Array<out VlcTrack>? {
        val given = episode?.takeIf { it.uri == uri }?.tracks.orEmpty()
        val added = tracks.orEmpty().filter { it.getId() != NO_TRACK }
        if (given.isEmpty() || added.size != given.size) return tracks
        val subtitles = added.map { it.getId() }.zip(given).toMap()
        return tracks?.mapNotNull { track ->
            if (track.getId() !in subtitles) track
            else subtitles[track.getId()]?.let { NamedTrack(track, it.name.ifEmpty { track.getName().substringBefore(" - [") }) }
        }?.toTypedArray()
    }

    private class NamedTrack(track: VlcTrack, private val label: String) : VlcTrack by track {
        override fun getName() = label
    }
}
