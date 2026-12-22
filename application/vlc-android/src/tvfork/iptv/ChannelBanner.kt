// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv

import android.app.Activity
import android.text.format.DateFormat
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import org.videolan.vlc.R
import java.util.Date

private const val DURATION = 4_000L

/**
 * Shows the chosen channel and its programmes at the bottom of the video for a few seconds.
 */
internal fun Activity.showChannelBanner(number: Int, channel: IptvChannel, guide: EpgGuide) {
    val banner = findViewById<View>(R.id.tvfork_channel_banner)
        ?: layoutInflater.inflate(R.layout.tvfork_channel_banner, findViewById(android.R.id.content)).findViewById(R.id.tvfork_channel_banner)
    val now = System.currentTimeMillis()
    val current = guide.current(channel, now)
    val next = guide.next(channel, now)

    banner.findViewById<TextView>(R.id.tvfork_channel_number).text = number.toString()
    banner.findViewById<TextView>(R.id.tvfork_channel_name).text = channel.name
    banner.findViewById<View>(R.id.tvfork_channel_programs).visibility = if (current == null) View.GONE else View.VISIBLE
    if (current != null) {
        val timeFormat = DateFormat.getTimeFormat(this)
        banner.findViewById<TextView>(R.id.tvfork_channel_current).text = current.title
        banner.findViewById<ProgressBar>(R.id.tvfork_channel_progress).run { progress = (current.progress(now) * max).toInt() }
        banner.findViewById<TextView>(R.id.tvfork_channel_next).text =
            if (next == null) timeFormat.format(Date(current.stop))
            else getString(R.string.tvfork_next_program, timeFormat.format(Date(next.start)), next.title)
    }

    (banner.tag as? Runnable)?.let { banner.removeCallbacks(it) }
    val hide = Runnable { banner.visibility = View.GONE }
    banner.tag = hide
    banner.visibility = View.VISIBLE
    banner.postDelayed(hide, DURATION)
}
