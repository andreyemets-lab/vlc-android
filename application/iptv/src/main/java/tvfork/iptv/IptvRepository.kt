// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.content.Context
import android.os.Process
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.videolan.tools.SingletonHolder
import tvfork.diagnostics.Journal
import tvfork.http.UserAgent
import java.io.File
import java.io.IOException
import java.util.UUID

private const val TAG = "TV/IptvRepository"
private const val KEY_SOURCES = "sources"
private const val KEY_FAVORITES = "favorites"
private const val KEY_LAST_GROUP = "last_group"
private const val KEY_LIST_KNOWN = "list_known"
private const val HOUR = 3_600_000L

/** The files are read again after this delay when the channels are shown */
private const val RELOAD_DELAY = HOUR
private const val PLAYLIST_MAX_AGE = 12 * HOUR
private const val GUIDE_MAX_AGE = 6 * HOUR
private const val PLAYLIST_MAX_SIZE = 32L * 1024 * 1024
private const val MAX_NAME_LENGTH = 200
private const val GUIDE_MAX_SIZE = 256L * 1024 * 1024

/**
 * @property loaded false until the channels have been read a first time
 * @property failedSources names of the channel lists that couldn't be read
 */
data class IptvState(
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val channels: List<IptvChannel> = emptyList(),
    val groups: List<IptvGroup> = emptyList(),
    val failedSources: List<String> = emptyList(),
    val guide: EpgGuide = EpgGuide.EMPTY
)

/**
 * The channel lists added by the user, with their channels and TV guide.
 */
class IptvRepository private constructor(context: Context) {

    private val directory = File(context.filesDir, "iptv")
    private val preferences = context.getSharedPreferences("tvfork_iptv", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var loadedAt = 0L
    private var loadedSources: List<IptvSource>? = null

    private val _sources = MutableStateFlow(readSources())
    val sources: StateFlow<List<IptvSource>> = _sources.asStateFlow()

    private val _state = MutableStateFlow(IptvState())
    val state: StateFlow<IptvState> = _state.asStateFlow()

    private val _favorites = MutableStateFlow(preferences.getStringSet(KEY_FAVORITES, null)?.toSet() ?: emptySet())

    /** Addresses of the favorite channels */
    val favorites: StateFlow<Set<String>> = _favorites.asStateFlow()

    /**
     * @return false if the address isn't a web address
     */
    @Synchronized
    fun addSource(name: String, url: String, epgUrl: String?): Boolean {
        val address = url.trim()
        val guide = epgUrl?.trim().nullIfBlank()
        if (!address.isHttpUrl() || guide?.isHttpUrl() == false) return false
        val source = IptvSource(
            id = UUID.randomUUID().toString(),
            name = name.trim().ifEmpty { address.substringAfter("://").substringBefore('/').substringAfterLast('@') },
            url = address,
            epgUrl = guide
        )
        val (replaced, others) = _sources.value.partition { it.url == address }
        replaced.forEach { playlistFile(it.id).delete() }
        saveSources(others + source)
        refresh()
        return true
    }

    /**
     * Keeps the films or the episodes sent by another device. They take the place of the ones it has sent before with the same name.
     *
     * @param playlist M3U playlist
     * @return false if the list has no name, or nothing in it
     */
    @Synchronized
    @Throws(IOException::class)
    fun saveList(name: String, playlist: String): Boolean {
        val title = name.filterNot { it.isISOControl() }.trim().take(MAX_NAME_LENGTH)
        if (title.isEmpty() || M3uParser.parse(playlist.reader().buffered()).channels.isEmpty()) return false
        val sources = _sources.value
        val source = sources.firstOrNull { it.isSent && it.name == title } ?: IptvSource(UUID.randomUUID().toString(), title, url = "")
        directory.mkdirs()
        val file = playlistFile(source.id)
        val temporary = File("${file.path}.tmp")
        temporary.writeText(playlist)
        if (!temporary.renameTo(file)) throw IOException("Unable to save the list")
        if (source !in sources) saveSources(sources + source)
        refresh(readAgain = true)
        return true
    }

    @Synchronized
    fun removeSource(id: String) {
        saveSources(_sources.value.filter { it.id != id })
        playlistFile(id).delete()
        refresh()
    }

    /** Key of the list where the last channel was chosen, see [ChannelGroups] */
    var lastGroup: String
        get() = preferences.getString(KEY_LAST_GROUP, null) ?: ChannelGroups.ALL
        set(value) = preferences.edit { putString(KEY_LAST_GROUP, value) }

    /** True once the list has been opened over a video: the key doing it doesn't have to be told anymore */
    var isListKnown: Boolean
        get() = preferences.getBoolean(KEY_LIST_KNOWN, false)
        set(value) = preferences.edit { putBoolean(KEY_LIST_KNOWN, value) }

    fun toggleFavorite(channel: IptvChannel) {
        _favorites.update { if (channel.url in it) it - channel.url else it + channel.url }
        preferences.edit { putStringSet(KEY_FAVORITES, _favorites.value) }
    }

    /**
     * Reads the channels, then their TV guide. The files are only downloaded again when they are too old.
     *
     * @param force true to download them in any case
     * @param readAgain true if one of the files has changed
     */
    fun refresh(force: Boolean = false, readAgain: Boolean = false): Job = scope.launch {
        mutex.withLock {
            val sources = _sources.value
            val upToDate = sources == loadedSources && System.currentTimeMillis() - loadedAt < RELOAD_DELAY
            if (upToDate && !force && !readAgain) return@withLock
            if (sources.isEmpty()) _state.value = IptvState(loaded = true) else load(sources, force)
            loadedSources = sources
            // Try again next time when something is missing
            loadedAt = if (_state.value.failedSources.isEmpty()) System.currentTimeMillis() else 0L
        }
    }

    suspend fun awaitLoaded(): IptvState {
        refresh()
        return state.first { it.loaded }
    }

    private fun load(sources: List<IptvSource>, force: Boolean) {
        _state.update { it.copy(loading = true) }
        // The lists can take a while to be downloaded again: meanwhile, the channels are the ones of the last time
        if (!_state.value.loaded && sources.any { isOld(it) }) {
            val known = sources.flatMap { readFile(it)?.channels.orEmpty() }
            if (known.isNotEmpty()) _state.update { it.copy(loaded = true, channels = known, groups = known.toGroups()) }
        }
        val channels = ArrayList<IptvChannel>()
        val guideUrls = LinkedHashSet<String>()
        val failed = ArrayList<String>()
        sources.forEach { source ->
            val playlist = readPlaylist(source, force)
            if (playlist == null || playlist.channels.isEmpty()) failed.add(source.name)
            playlist?.let {
                channels.addAll(it.channels)
                if (source.epgUrl != null) guideUrls.add(source.epgUrl) else guideUrls.addAll(it.epgUrls)
            }
        }
        // The channels can be watched while the guide is being read
        _state.update {
            it.copy(loaded = true, loading = guideUrls.isNotEmpty(), channels = channels, groups = channels.toGroups(), failedSources = failed)
        }
        Journal.add("${channels.size} channels in ${sources.size} lists, not read: ${failed.size}")
        if (guideUrls.isEmpty()) {
            _state.update { it.copy(guide = EpgGuide.EMPTY) }
            return
        }
        val guide = inBackground { guideUrls.fold(EpgGuide.EMPTY) { guide, url -> guide + readGuide(url, channels, force) } }
        _state.update { it.copy(loading = false, guide = guide) }
        Journal.add("The guide has the programmes of ${channels.count { guide.programs(it).isNotEmpty() }} channels")
    }

    /** A guide can be huge, and a channel can be on the screen: a slow TV has to keep its strength for the video */
    private inline fun <T> inBackground(read: () -> T): T {
        val priority = Process.getThreadPriority(Process.myTid())
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            return read()
        } finally {
            Process.setThreadPriority(priority)
        }
    }

    private fun readPlaylist(source: IptvSource, force: Boolean): M3uPlaylist? {
        if (!source.isSent) update("channel list", playlistFile(source.id), source.url, PLAYLIST_MAX_AGE, PLAYLIST_MAX_SIZE, force)
        return readFile(source)
    }

    /** True if the file of this list is about to be downloaded */
    private fun isOld(source: IptvSource) = !source.isSent && isOld(playlistFile(source.id), PLAYLIST_MAX_AGE)

    private fun readFile(source: IptvSource): M3uPlaylist? {
        val file = playlistFile(source.id)
        if (!file.exists()) return null
        return try {
            val charset = file.inputStream().use { detectCharset(it) }
            val playlist = file.bufferedReader(charset).use { M3uParser.parse(it, source.url.nullIfBlank(), source.name) }
            if (!source.isSent) playlist
            else playlist.copy(channels = playlist.channels.map { it.copy(group = source.name, isEpisode = true) })
        } catch (e: IOException) {
            Journal.add("Unable to read a channel list: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun readGuide(url: String, channels: List<IptvChannel>, force: Boolean): EpgGuide {
        val file = File(directory, "${sha1(url)}.epg")
        if (!update("guide", file, url, GUIDE_MAX_AGE, GUIDE_MAX_SIZE, force)) return EpgGuide.EMPTY
        val now = System.currentTimeMillis()
        return try {
            file.inputStream().use { XmltvParser.parse(it, channels, now - HOUR, now + 24 * HOUR) }
        } catch (e: IOException) {
            Journal.add("Unable to read a guide: ${e.javaClass.simpleName}")
            EpgGuide.EMPTY
        }
    }

    /**
     * Downloads the file if it's missing or too old. The previous one is kept when it can't be downloaded.
     *
     * @return true if there is a file to read
     */
    private fun update(name: String, file: File, url: String, maxAge: Long, maxSize: Long, force: Boolean): Boolean {
        if (force || isOld(file, maxAge)) {
            try {
                directory.mkdirs()
                IptvDownloader.download(url, file, maxSize, UserAgent.current)
            } catch (e: IOException) {
                val reason = (e as? DownloadException)?.message ?: e.javaClass.simpleName
                Journal.add("Unable to download a $name: $reason")
            }
        }
        return file.exists()
    }

    private fun isOld(file: File, maxAge: Long) = !file.exists() || System.currentTimeMillis() - file.lastModified() !in 0..maxAge

    private fun playlistFile(id: String) = File(directory, "$id.m3u")

    private fun readSources(): List<IptvSource> = try {
        val array = JSONArray(preferences.getString(KEY_SOURCES, "[]"))
        (0 until array.length()).map { index ->
            with(array.getJSONObject(index)) {
                IptvSource(getString("id"), getString("name"), getString("url"), optString("epg").nullIfBlank())
            }
        }
    } catch (e: JSONException) {
        Log.e(TAG, "Unable to read the channel lists", e)
        emptyList()
    }

    private fun saveSources(sources: List<IptvSource>) {
        val array = JSONArray()
        sources.forEach {
            array.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url).put("epg", it.epgUrl ?: ""))
        }
        preferences.edit { putString(KEY_SOURCES, array.toString()) }
        _sources.value = sources
    }

    companion object : SingletonHolder<IptvRepository, Context>({ IptvRepository(it.applicationContext) })
}
