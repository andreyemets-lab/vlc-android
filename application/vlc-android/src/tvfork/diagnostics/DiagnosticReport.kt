// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.view.Display
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.tools.KEY_AOUT
import org.videolan.tools.KEY_CURRENT_MEDIA_RESUME
import org.videolan.tools.KEY_HARDWARE_ACCELERATION
import org.videolan.tools.Settings
import org.videolan.vlc.BuildConfig
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.getAllTracks
import org.videolan.vlc.util.Permissions
import tvfork.autoshow.AutoShow
import tvfork.autoshow.AutoShowService
import tvfork.http.UserAgent
import tvfork.iptv.IptvPlayer
import tvfork.iptv.IptvRepository
import tvfork.iptv.LastVideo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A text telling how the application works on this TV, to find out what is wrong without being next to it.
 *
 * It's in English, like the log which is in it, and has no address: see [Secrets].
 */
object DiagnosticReport {

    private const val JOURNAL_LINES = 250
    private const val CRASH_LINES = 100
    private const val LOG_LINES = 200
    private const val MAX_LINE_LENGTH = 300
    private const val MEGABYTE = 1024L * 1024L

    private val formats = listOf(
        "H.264" to "video/avc", "HEVC" to "video/hevc", "MPEG-2" to "video/mpeg2", "VP9" to "video/x-vnd.on2.vp9", "AV1" to "video/av01",
        "AAC" to "audio/mp4a-latm", "MP2" to "audio/mpeg-L2", "AC-3" to "audio/ac3", "E-AC-3" to "audio/eac3"
    )

    /** Date, time, process, thread, level, tag and message */
    private val logLine = Regex("""^\S+ \S+ +\d+ +\d+ ([A-Z]) (.*?) *: (.*)""")

    /** It takes a moment: the log is read by another program */
    suspend fun create(context: Context): String {
        val repository = IptvRepository.getInstance(context)
        // The player is only used on the main thread
        val playback = withContext(Dispatchers.Main) { buildString { section("Playback") { playback() } } }
        return withContext(Dispatchers.IO) {
            val report = buildString {
                line("${context.getString(R.string.app_name)} ${BuildConfig.VLC_VERSION_NAME}, libVLC ${BuildConfig.LIBVLC_VERSION}")
                line("${formatTime(System.currentTimeMillis())}, ${Locale.getDefault()}, Android is running for ${formatDuration(SystemClock.elapsedRealtime())}")
                section("TV") { tv(context) }
                section("Settings") { settings(context, repository) }
                section("Channels") { channels(repository) }
                append(playback)
                section("Events") { Journal.read().takeLast(JOURNAL_LINES).forEach { line(it) } }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) section("Ends of the application") { ends(context) }
                section("Last crash") { lastCrash(context) }
                section("Crash log") { readLog("-b", "crash").takeLast(CRASH_LINES).forEach { line(it) } }
                section("Log") { log() }
            }
            val lists = repository.sources.value.flatMap { listOfNotNull(it.url, it.epgUrl) }
            Secrets(lists, repository.state.value.channels.flatMap { channel -> channel.subtitles.map { it.substringBefore('#') } + channel.url }).hide(report)
        }
    }

    private fun StringBuilder.line(text: String) {
        append(text.take(MAX_LINE_LENGTH)).append('\n')
    }

    /** What a TV doesn't want to tell must not hide the rest */
    private inline fun StringBuilder.section(title: String, content: StringBuilder.() -> Unit) {
        append("\n== ").append(title).append('\n')
        try {
            content()
        } catch (e: Exception) {
            line("Unavailable: $e")
        }
    }

    private fun StringBuilder.tv(context: Context) {
        val chip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) ", ${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else ""
        line("${Build.MANUFACTURER} ${Build.MODEL} (${Build.BRAND}, ${Build.DEVICE}, ${Build.PRODUCT}, ${Build.HARDWARE}$chip)")
        line("Android ${Build.VERSION.RELEASE}, API ${Build.VERSION.SDK_INT}, ${Build.DISPLAY}, patch ${Build.VERSION.SECURITY_PATCH}")
        line("Processor: ${Build.SUPPORTED_ABIS.joinToString()}, ${Runtime.getRuntime().availableProcessors()} cores, used in ${if (Process.is64Bit()) 64 else 32} bits")
        context.getSystemService<ActivityManager>()?.let { manager ->
            val memory = ActivityManager.MemoryInfo().also { manager.getMemoryInfo(it) }
            line("Memory: ${memory.totalMem / MEGABYTE} MB, ${memory.availMem / MEGABYTE} MB free, storage: ${context.filesDir.usableSpace / MEGABYTE} MB free")
        }
        context.getSystemService<DisplayManager>()?.getDisplay(Display.DEFAULT_DISPLAY)?.let { display ->
            val mode = display.mode
            val hdr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) display.hdrCapabilities?.supportedHdrTypes?.joinToString().orEmpty() else ""
            line("Screen: ${mode.physicalWidth}x${mode.physicalHeight}, ${mode.refreshRate} Hz, ${display.supportedModes.size} modes, HDR: ${hdr.ifEmpty { "no" }}")
        }
        val connectivity = context.getSystemService<ConnectivityManager>()
        val network = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
        val links = listOf("Wi-Fi" to NetworkCapabilities.TRANSPORT_WIFI, "Ethernet" to NetworkCapabilities.TRANSPORT_ETHERNET, "VPN" to NetworkCapabilities.TRANSPORT_VPN)
            .filter { (_, transport) -> network?.hasTransport(transport) == true }.joinToString { it.first }
        line("Network: ${links.ifEmpty { "none" }}")
        val decoders = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        formats.forEach { (name, type) ->
            val names = decoders.filter { decoder -> decoder.supportedTypes.any { it.equals(type, ignoreCase = true) } }.joinToString { it.name }
            line("$name: ${names.ifEmpty { "none" }}")
        }
    }

    private fun StringBuilder.settings(context: Context, repository: IptvRepository) {
        val settings = Settings.getInstance(context)
        val last = settings.getString(KEY_CURRENT_MEDIA_RESUME, null).orEmpty()
        val lastName = when {
            last.isEmpty() -> "nothing"
            repository.state.value.channels.any { it.url == last } -> "a channel"
            else -> last.substringBefore(':')
        }
        line("Play when the TV is turned on: ${AutoShow.isEnabled(context)}, waiting: ${AutoShowService.isRunning}, last played: $lastName")
        val video = LastVideo.saved.value
        line("To continue: ${if (video == null) "nothing" else "${video.index + 1} of ${video.queue.size}, from a list: ${video.group != null}"}")
        line("Display over other apps: ${AutoShow.canOpenByItself(context)}")
        val battery = context.getSystemService<PowerManager>()?.isIgnoringBatteryOptimizations(context.packageName)
        line("Files: ${Permissions.canReadStorage(context)}, notifications: ${Permissions.canSendNotifications(context)}, free from the battery saver: $battery")
        line("Hardware acceleration: ${settings.getString(KEY_HARDWARE_ACCELERATION, null) ?: "default"}, audio output: ${settings.getString(KEY_AOUT, null) ?: "default"}")
        line("User agent: ${if (UserAgent.current == UserAgent.DEFAULT) "default" else "chosen by the user"}")
    }

    private fun StringBuilder.channels(repository: IptvRepository) {
        val state = repository.state.value
        line("Lists: ${repository.sources.value.size}, not read: ${state.failedSources.size}, loaded: ${state.loaded}, loading: ${state.loading}")
        line("Channels: ${state.channels.size} in ${state.groups.size} groups, favorites: ${repository.favorites.value.size}")
        line("Channels with a guide: ${state.channels.count { state.guide.programs(it).isNotEmpty() }}, logos: ${state.channels.count { it.logo != null }}")
    }

    private fun StringBuilder.playback() {
        val service = PlaybackService.instance
        val choice = IptvPlayer.currentChoice()
        if (choice != null) line("Channel ${choice.number} of ${choice.channels.size}: ${choice.channel.name}")
        val player = service?.mediaplayer?.takeUnless { it.isReleased }
        val media = player?.media
        if (media == null) {
            line("Nothing is open")
            return
        }
        try {
            line("Playing: ${service.isPlaying}, seekable: ${service.isSeekable}, length: ${service.length}")
            media.getAllTracks().forEach { track ->
                when (track) {
                    is IMedia.VideoTrack -> line("Video: ${track.codec}, ${track.width}x${track.height}, ${track.frameRateNum}/${track.frameRateDen} fps")
                    is IMedia.AudioTrack -> line("Audio: ${track.codec}, ${track.channels} channels, ${track.rate} Hz")
                }
            }
            media.stats?.run {
                line("Images: $displayedPictures shown, $lostPictures lost, $decodedVideo decoded. Sound: $playedAbuffers played, $lostAbuffers lost")
                line("Stream: ${readBytes / 1024} KB read, $demuxCorrupted corrupted, $demuxDiscontinuity discontinuities")
            }
        } finally {
            media.release()
        }
    }

    /** Android remembers why it has closed the application */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun StringBuilder.ends(context: Context) {
        val ends = context.getSystemService<ActivityManager>()?.getHistoricalProcessExitReasons(context.packageName, 0, 10).orEmpty()
        ends.forEach { line("${formatTime(it.timestamp)} ${nameOf(it.reason)}, status ${it.status}, importance ${it.importance}, ${it.description.orEmpty()}") }
        ends.firstOrNull { it.reason == ApplicationExitInfo.REASON_ANR }?.traceInputStream?.bufferedReader()?.useLines { lines ->
            lines.dropWhile { !it.startsWith("\"main\"") }.takeWhile { it.isNotBlank() }.take(CRASH_LINES).forEach { line(it) }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun nameOf(reason: Int) = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "frozen"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too many resources"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization failure"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission change"
        ApplicationExitInfo.REASON_SIGNALED -> "signal"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "asked by the user"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user stopped"
        else -> "reason $reason"
    }

    /** Saved by VLCCrashHandler */
    private fun StringBuilder.lastCrash(context: Context) {
        val file = context.getExternalFilesDir(null)?.listFiles { file -> file.name.startsWith("vlc_crash") }?.maxByOrNull { it.lastModified() }
        if (file == null) {
            line("None")
            return
        }
        line(formatTime(file.lastModified()))
        file.useLines { lines -> lines.take(CRASH_LINES).forEach { line(it) } }
    }

    /** The warnings of the application and of libVLC, and everything that this fork tells */
    private fun StringBuilder.log() {
        val lines = ArrayList<String>()
        var last = ""
        var repetitions = 0
        readLog("-b", "main").forEach { text ->
            val (level, tag, message) = logLine.matchEntire(text)?.destructured ?: return@forEach
            // The journal is already there
            if ((level !in "WEF" && !tag.startsWith("TV/") && tag != "TvDecoder") || tag == "TV/Journal") return@forEach
            if (tag + message == last) {
                repetitions++
                return@forEach
            }
            if (repetitions > 0) lines.add("  (again $repetitions times)")
            repetitions = 0
            last = tag + message
            lines.add(text)
        }
        lines.takeLast(LOG_LINES).forEach { line(it) }
    }

    /** Android only gives the messages of this application */
    private fun readLog(vararg options: String): List<String> {
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "4000", *options).redirectErrorStream(true).start()
        return try {
            process.inputStream.bufferedReader().readLines()
        } finally {
            process.destroy()
        }
    }

    private fun formatTime(time: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date(time))

    private fun formatDuration(duration: Long): String {
        val minutes = duration / 60_000L
        return if (minutes == 0L) "${duration / 1000L} s" else "${minutes / 60} h ${minutes % 60} min"
    }
}
