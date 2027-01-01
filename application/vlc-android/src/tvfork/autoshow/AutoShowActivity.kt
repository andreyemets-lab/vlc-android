// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.autoshow

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.session.PlaybackStateCompat
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.videolan.medialibrary.interfaces.Medialibrary
import org.videolan.resources.AppContextProvider
import org.videolan.resources.PLAYLIST_TYPE_ALL
import org.videolan.resources.util.startMedialibrary
import org.videolan.tools.KEY_CURRENT_MEDIA_RESUME
import org.videolan.tools.Settings
import org.videolan.tools.VIDEO_PAUSED
import org.videolan.tools.getContextWithLocale
import org.videolan.tools.isAppStarted
import org.videolan.tools.putSingle
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.StartActivity
import org.videolan.vlc.gui.video.VideoPlayerActivity
import org.videolan.vlc.media.PLAYLIST_VIDEO_REPEAT_MODE_KEY
import tvfork.diagnostics.Journal
import tvfork.iptv.IptvPlayer

/**
 * Screen shown while the last playback, or what has been chosen on a phone, is being started.
 *
 * It's needed as VLC only plays the audio of a video when none of its screens is visible.
 */
class AutoShowActivity : AppCompatActivity() {

    private lateinit var messageView: TextView
    private var starting: Job? = null

    override fun attachBaseContext(newBase: Context?) {
        super.attachBaseContext(newBase?.getContextWithLocale(AppContextProvider.locale))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        messageView = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            textSize = 28F
            gravity = Gravity.CENTER
        }
        setContentView(messageView)
        start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // It can only have been brought back to the front
        if (!intent.hasExtra(EXTRA_LOCATION) && !intent.hasExtra(EXTRA_SCREEN_ONLY)) return
        setIntent(intent)
        start()
    }

    override fun onStop() {
        super.onStop()
        // The player has taken its place
        if (AppContextProvider.currentActivity is VideoPlayerActivity) finish()
    }

    private fun start() {
        val location = intent.getStringExtra(EXTRA_LOCATION)
        val isOnlyScreen = intent.hasExtra(EXTRA_SCREEN_ONLY)
        messageView.text = intent.getStringExtra(EXTRA_TITLE) ?: getString(R.string.tvfork_autoshow_starting)
        starting?.cancel()
        starting = lifecycleScope.launch {
            // The phone can choose something while the TV is in standby
            if (intent.getBooleanExtra(EXTRA_STANDBY, false)) turnScreenOn()
            // This screen isn't visible yet: VLC would only play the sound of the video
            withTimeoutOrNull(SCREEN_TIMEOUT) { while (!isAppStarted()) delay(50L) }
            // Under a screensaver which is closing, it's started then stopped: the player would be closed too. Only the
            // screen on top has the focus
            if (location != null || isOnlyScreen) withTimeoutOrNull(SCREEN_TIMEOUT) { while (!hasWindowFocus()) delay(50L) }
            if (isOnlyScreen) {
                Journal.add("A device has something to play")
                AutoShow.onScreenOpened()
                // The player closes this screen when it appears
                delay(PLAYER_OPENING_DELAY)
                finish()
                return@launch
            }
            val isPlayed = play(location)
            Journal.add(if (isPlayed) "Auto-show: the player has been asked to play" else "Auto-show: there is nothing to play")
            if (isPlayed) delay(PLAYER_OPENING_DELAY)
            else startActivity(Intent(this@AutoShowActivity, StartActivity::class.java))
            finish()
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun turnScreenOn() {
        val manager = getSystemService<PowerManager>() ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) setTurnScreenOn(true)
        else window.addFlags(WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        // The video would be stopped if it was started before
        withTimeoutOrNull(SCREEN_TIMEOUT) { while (!manager.isInteractive) delay(100L) }
        delay(HOME_SCREEN_DELAY)
        // The TV has shown its home screen above this one
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            startActivity(Intent(this, AutoShowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            withTimeoutOrNull(SCREEN_TIMEOUT) { while (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) delay(100L) }
        }
    }

    /**
     * @param chosen address of the channel to open, null for the last playback
     * @return false if there is nothing to play
     */
    private suspend fun play(chosen: String?): Boolean {
        val settings = Settings.getInstance(this)
        val location = chosen ?: settings.getString(KEY_CURRENT_MEDIA_RESUME, null).orEmpty()
        if (location.isEmpty()) return false
        if (!location.startsWith("file:")) awaitNetwork()
        if (!Medialibrary.getInstance().isStarted) startMedialibrary(firstRun = false, upgrade = false, parse = true)

        if (IptvPlayer.playAgain(this, location)) return true
        if (chosen != null) return false

        // Play in a loop, even if the playback was paused when the TV was turned off
        settings.putSingle(PLAYLIST_VIDEO_REPEAT_MODE_KEY, PlaybackStateCompat.REPEAT_MODE_ALL)
        settings.putSingle(VIDEO_PAUSED, false)
        PlaybackService.start(this)
        val service = withTimeoutOrNull(SERVICE_TIMEOUT) { PlaybackService.serviceFlow.filterNotNull().first() } ?: return false
        service.loadLastPlaylist(PLAYLIST_TYPE_ALL)
        return true
    }

    /** The network is often not ready yet when the TV has just been turned on */
    private suspend fun awaitNetwork() {
        if (hasNetwork()) return
        val start = SystemClock.elapsedRealtime()
        withTimeoutOrNull(NETWORK_TIMEOUT) {
            while (!hasNetwork()) delay(1_000L)
            // The address resolution can need a little more time
            delay(2_000L)
        }
        Journal.add("Auto-show: ${if (hasNetwork()) "the network was ready" else "no network"} after ${(SystemClock.elapsedRealtime() - start) / 1_000L} s")
    }

    private fun hasNetwork(): Boolean {
        val manager = getSystemService<ConnectivityManager>() ?: return true
        return manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    companion object {
        const val EXTRA_LOCATION = "location"
        const val EXTRA_TITLE = "title"

        /** True if the TV was in standby before this screen */
        const val EXTRA_STANDBY = "standby"

        /** Something else plays the video */
        const val EXTRA_SCREEN_ONLY = "screen_only"
        private const val NETWORK_TIMEOUT = 60_000L
        private const val SERVICE_TIMEOUT = 10_000L
        private const val PLAYER_OPENING_DELAY = 5_000L
        private const val SCREEN_TIMEOUT = 5_000L
        private const val HOME_SCREEN_DELAY = 1_500L
    }
}
