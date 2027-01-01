// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.autoshow

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.videolan.tools.Settings
import org.videolan.tools.isAppStarted
import org.videolan.tools.putSingle
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import tvfork.diagnostics.Journal
import tvfork.iptv.IptvChannel
import tvfork.iptv.IptvRepository
import android.provider.Settings as AndroidSettings

/**
 * Plays again what was last played when the TV is turned on.
 *
 * TVs are rarely really off: the start of the system ([AutoShowReceiver]) and the wake up from
 * standby ([AutoShowService]) are both handled.
 */
object AutoShow {

    const val KEY_ENABLED = "tvfork_autoshow"

    /** The start of the system and the wake up can both happen for the same press on the power key */
    private const val MIN_DELAY_BETWEEN_OPENINGS = 20_000L
    private var lastOpening = 0L

    /** The devices don't wait for an answer much longer */
    private const val SCREEN_TIMEOUT = 7_000L
    private const val WAKE_UP_TIME = 3_000L

    /** The one which is waiting for the screen opened by [openScreen] */
    private var waitingForScreen: CompletableDeferred<Unit>? = null

    fun isEnabled(context: Context) = Settings.getInstance(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        Settings.getInstance(context).putSingle(KEY_ENABLED, enabled)
        if (enabled) {
            startService(context)
            if (!canOpenByItself(context)) askPermission(context)
        } else context.stopService(Intent(context, AutoShowService::class.java))
    }

    /**
     * Starts the service waiting for the TV to be turned on, if the option is enabled.
     *
     * @param open true to also start the playback
     */
    fun startService(context: Context, open: Boolean = false) {
        if (!isEnabled(context)) return
        val intent = Intent(context, AutoShowService::class.java).putExtra(AutoShowService.EXTRA_OPEN, open)
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: IllegalStateException) {
            // Not allowed when the application isn't visible. It will be started with the application or the TV
            Journal.add("Auto-show: Android doesn't let the service start now, ${e.javaClass.simpleName}")
        }
    }

    /** Opens the last playback, unless something is already playing */
    fun open(context: Context) {
        if (!isEnabled(context)) return
        val now = SystemClock.elapsedRealtime()
        val obstacle = when {
            lastOpening != 0L && now - lastOpening < MIN_DELAY_BETWEEN_OPENINGS -> "it has just been done"
            // Some TVs start in standby when the power comes back
            context.getSystemService<PowerManager>()?.isInteractive == false -> "the screen is off"
            PlaybackService.instance?.isPlaying == true -> "something is already playing"
            !canOpenByItself(context) -> "the permission to display over other apps is missing"
            else -> null
        }
        if (obstacle != null) {
            Journal.add("Auto-show: nothing to do, $obstacle")
            return
        }
        lastOpening = now
        Journal.add("Auto-show: opening")
        context.startActivity(Intent(context, AutoShowActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Opens a channel chosen on a phone while the application isn't on the screen. It turns on the
     * screen of the TV if it's in standby.
     *
     * @return false if Android doesn't let the application open by itself
     */
    fun openChannel(context: Context, group: String, channel: IptvChannel): Boolean {
        if (!canOpenByItself(context)) return false
        IptvRepository.getInstance(context).lastGroup = group
        openForDevice(context, Intent().putExtra(AutoShowActivity.EXTRA_LOCATION, channel.url).putExtra(AutoShowActivity.EXTRA_TITLE, channel.name))
        return true
    }

    /**
     * Makes sure that a screen of the application is visible before playing what another device has sent. It's over the
     * other applications, and instead of the screensaver or of the standby.
     *
     * @param title what is about to be played
     * @return false if Android doesn't let the application open by itself, or if the screen doesn't come
     */
    @MainThread
    suspend fun openScreen(context: Context, title: String?): Boolean {
        if (isAppStarted()) return true
        if (!canOpenByItself(context)) return false
        val screen = CompletableDeferred<Unit>()
        waitingForScreen = screen
        openForDevice(context, Intent().putExtra(AutoShowActivity.EXTRA_SCREEN_ONLY, true).putExtra(AutoShowActivity.EXTRA_TITLE, title))
        return withTimeoutOrNull(SCREEN_TIMEOUT) { screen.await() } != null
    }

    /** The screen asked by [openScreen] is visible */
    @MainThread
    internal fun onScreenOpened() {
        waitingForScreen?.complete(Unit)
        waitingForScreen = null
    }

    private fun openForDevice(context: Context, intent: Intent) {
        val isInStandby = context.getSystemService<PowerManager>()?.isInteractive == false
        // The TV leaving the standby doesn't have to open the last channel at the same time
        lastOpening = SystemClock.elapsedRealtime()
        leaveScreensaver(context)
        context.startActivity(
            intent.setClass(context, AutoShowActivity::class.java)
                .putExtra(AutoShowActivity.EXTRA_STANDBY, isInStandby)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * Android starts no screen under the screensaver of the TV, whatever its options are: it has to be left before.
     * It also turns on a TV which is in standby.
     */
    @Suppress("DEPRECATION")
    fun leaveScreensaver(context: Context) {
        context.getSystemService<PowerManager>()
            ?.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "${context.packageName}:screen")
            ?.acquire(WAKE_UP_TIME)
    }

    /** Since Android 10, only the applications allowed to display over the other ones can open a screen by themselves */
    fun canOpenByItself(context: Context) =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || AndroidSettings.canDrawOverlays(context)

    private fun askPermission(context: Context) {
        AlertDialog.Builder(context)
            .setTitle(R.string.tvfork_autoshow_permission_title)
            .setMessage(R.string.tvfork_autoshow_permission_message)
            .setPositiveButton(R.string.tvfork_open_settings) { _, _ ->
                try {
                    context.startActivity(
                        Intent(AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${context.packageName}".toUri())
                    )
                } catch (e: ActivityNotFoundException) {
                    showAdbCommand(context)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
            .getButton(AlertDialog.BUTTON_POSITIVE).requestFocus()
    }

    /** Some TVs don't have the settings screen of this permission */
    private fun showAdbCommand(context: Context) {
        AlertDialog.Builder(context)
            .setTitle(R.string.tvfork_autoshow_permission_title)
            .setMessage(context.getString(R.string.tvfork_autoshow_permission_adb, context.packageName))
            .setPositiveButton(R.string.ok, null)
            .show()
    }
}
