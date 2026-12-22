// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.graphics.Color
import android.text.format.DateFormat
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import org.videolan.vlc.R
import org.videolan.vlc.gui.video.VideoPlayerActivity
import java.util.Date

private const val DURATION = 4_000L
private val numberColor = Color.argb(0xB3, 0xFF, 0xFF, 0xFF)
private val typedNumberColor = Color.rgb(0xFF, 0x88, 0x00)

/**
 * Shows the chosen channel and its programmes at the bottom of the video for a few seconds.
 */
internal fun VideoPlayerActivity.showChannelBanner(choice: ChannelChoice) =
    showChannelBanner(choice.number.toString(), choice.channel.name, choice.channel)

/**
 * @param title name of the channel, or what is wrong
 * @param isTyped true while the number is being typed
 */
internal fun VideoPlayerActivity.showChannelBanner(number: String, title: String, channel: IptvChannel? = null, isTyped: Boolean = false) {
    val banner = findViewById<View>(R.id.tvfork_channel_banner)
        ?: layoutInflater.inflate(R.layout.tvfork_channel_banner, findViewById(android.R.id.content)).findViewById(R.id.tvfork_channel_banner)
    val repository = IptvRepository.getInstance(this)
    val guide = repository.state.value.guide
    val now = System.currentTimeMillis()
    val current = channel?.let { guide.current(it, now) }
    val next = channel?.let { guide.next(it, now) }

    banner.findViewById<TextView>(R.id.tvfork_channel_number).run {
        text = number
        setTextColor(if (isTyped) typedNumberColor else numberColor)
        visibility = if (number.isEmpty()) View.GONE else View.VISIBLE
    }
    banner.findViewById<TextView>(R.id.tvfork_channel_name).text = title
    banner.findViewById<View>(R.id.tvfork_channel_hint).visibility = if (channel == null || isTyped || repository.isListKnown) View.GONE else View.VISIBLE
    banner.findViewById<View>(R.id.tvfork_channel_programs).visibility = if (current == null) View.GONE else View.VISIBLE
    if (current != null) {
        val timeFormat = DateFormat.getTimeFormat(this)
        banner.findViewById<TextView>(R.id.tvfork_channel_current).text = current.title
        banner.findViewById<ProgressBar>(R.id.tvfork_channel_progress).run { progress = (current.progress(now) * max).toInt() }
        banner.findViewById<TextView>(R.id.tvfork_channel_next).text =
            if (next == null) timeFormat.format(Date(current.stop))
            else getString(R.string.tvfork_next_program, timeFormat.format(Date(next.start)), next.title)
    }

    // The controls are at the same place
    if (isShowing) overlayDelegate.hideOverlay(true)
    (banner.tag as? Runnable)?.let { banner.removeCallbacks(it) }
    val hide = Runnable { banner.visibility = View.GONE }
    banner.tag = hide
    banner.visibility = View.VISIBLE
    banner.postDelayed(hide, DURATION)
}

internal fun VideoPlayerActivity.hideChannelBanner() {
    findViewById<View>(R.id.tvfork_channel_banner)?.visibility = View.GONE
}
