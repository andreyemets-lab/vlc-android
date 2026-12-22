// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.view.KeyEvent
import androidx.annotation.MainThread
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.vlc.PlaybackService
import org.videolan.vlc.R
import org.videolan.vlc.gui.video.VideoPlayerActivity

/**
 * Keys of the remote which change the channel in the video player, even while it's loading:
 * - channel up and down, or right and left when there is nowhere to seek;
 * - the digits: they type the number of a channel;
 * - 0 alone, last channel or a long press on OK: back to the channel watched before;
 * - up or guide: the list of the channels over the video.
 */
@MainThread
object ChannelKeys {

    /** Shows the channels over the video. It's written with Compose, which this module doesn't have */
    var channelList: ((VideoPlayerActivity) -> Unit)? = null

    /** Another digit is expected during this time */
    private const val TYPING_DELAY = 2_000L

    private val number = ChannelNumber()
    private var typing: Job? = null
    private val isTyping: Boolean get() = typing?.isActive == true

    /**
     * @param freeKeys true if the player doesn't need the left, right and OK keys for something it shows
     * @return true if the key has been used
     */
    fun onKeyDown(activity: VideoPlayerActivity, service: PlaybackService, event: KeyEvent, freeKeys: Boolean): Boolean {
        val current = IptvPlayer.currentChoice() ?: return false
        val isFirst = event.repeatCount == 0
        val digit = digitOf(event.keyCode)
        when {
            digit != null -> if (isFirst) {
                if (digit == 0 && !isTyping) openPrevious(activity, service) else type(activity, service, digit)
            }
            event.keyCode == KeyEvent.KEYCODE_LAST_CHANNEL -> if (isFirst) openPrevious(activity, service)
            isTyping && isConfirmation(event.keyCode) -> openNumber(activity, service)
            event.keyCode == KeyEvent.KEYCODE_CHANNEL_UP -> return move(activity, service, current, 1)
            event.keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN -> return move(activity, service, current, -1)
            event.keyCode == KeyEvent.KEYCODE_GUIDE -> if (isFirst) showList(activity)
            !freeKeys -> return false
            // With Ctrl, it's the volume key of the keyboards
            event.keyCode == KeyEvent.KEYCODE_DPAD_UP && !event.isCtrlPressed -> if (isFirst) showList(activity)
            // Whether it's a long press is only known later
            event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER -> if (isFirst) event.startTracking()
            service.isSeekable && service.length > 0L -> return false
            event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT -> return move(activity, service, current, 1)
            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT -> return move(activity, service, current, -1)
            else -> return false
        }
        return true
    }

    fun onKeyLongPress(activity: VideoPlayerActivity, service: PlaybackService, keyCode: Int): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER) return false
        openPrevious(activity, service)
        return true
    }

    /** True when the OK key kept by [onKeyDown] is released without having been a long press: it's for the player */
    fun isShortPress(event: KeyEvent) = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER && event.isTracking && !event.isCanceled

    /** @return false if no number is being typed */
    fun cancelNumber(activity: VideoPlayerActivity): Boolean {
        if (!isTyping) return false
        stopTyping()
        activity.hideChannelBanner()
        return true
    }

    private fun move(activity: VideoPlayerActivity, service: PlaybackService, current: ChannelChoice, step: Int): Boolean {
        if (current.channels.size < 2) return false
        stopTyping()
        val next = current.move(step)
        activity.showChannelBanner(next)
        IptvPlayer.open(service, next, wait = true)
        return true
    }

    private fun showList(activity: VideoPlayerActivity) {
        stopTyping()
        activity.hideChannelBanner()
        IptvRepository.getInstance(activity).isListKnown = true
        channelList?.invoke(activity)
    }

    private fun openPrevious(activity: VideoPlayerActivity, service: PlaybackService) {
        stopTyping()
        val previous = IptvPlayer.openPrevious(service)
        if (previous == null) activity.showChannelBanner("", activity.getString(R.string.tvfork_no_previous_channel))
        else activity.showChannelBanner(previous)
    }

    private fun type(activity: VideoPlayerActivity, service: PlaybackService, digit: Int) {
        val channels = IptvPlayer.currentChoice()?.channels ?: return
        if (!isTyping) number.clear()
        typing?.cancel()
        val isComplete = number.add(digit, channels.size)
        val channel = channels.getOrNull(number.value - 1)
        typing = activity.lifecycleScope.launch {
            activity.showChannelBanner("${number.value}–", channel?.name ?: activity.getString(R.string.tvfork_no_such_channel), channel, isTyped = true)
            if (!isComplete) delay(TYPING_DELAY)
            // Another screen can have been opened in the meantime
            if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) openNumber(activity, service)
        }
    }

    private fun openNumber(activity: VideoPlayerActivity, service: PlaybackService) {
        val index = number.value - 1
        stopTyping()
        val current = IptvPlayer.currentChoice() ?: return
        if (index !in current.channels.indices) {
            activity.showChannelBanner((index + 1).toString(), activity.getString(R.string.tvfork_no_such_channel))
            return
        }
        val next = ChannelChoice(current.channels, index)
        activity.showChannelBanner(next)
        if (index != current.index) IptvPlayer.open(service, next)
    }

    private fun stopTyping() {
        typing?.cancel()
        typing = null
        number.clear()
    }

    private fun digitOf(keyCode: Int) = when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
        else -> null
    }

    private fun isConfirmation(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
}
