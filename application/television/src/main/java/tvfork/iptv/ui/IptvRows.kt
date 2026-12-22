// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv.ui

import android.graphics.Bitmap
import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import org.videolan.television.R
import org.videolan.television.ui.compose.theme.Transparent
import org.videolan.television.ui.compose.theme.White
import org.videolan.television.ui.compose.theme.WhiteTransparent10
import org.videolan.television.ui.compose.utils.VlcPreview
import tvfork.iptv.ChannelLogos
import tvfork.iptv.EpgGuide
import tvfork.iptv.EpgProgram
import tvfork.iptv.IptvChannel
import java.util.Date

private val rowShape = RoundedCornerShape(12.dp)

@Composable
internal fun GroupRow(
    name: String,
    count: Int?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val contentColor = if (focused) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurface
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(rowShape)
            .background(rowBackground(focused, selected))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (loading) CircularProgressIndicator(strokeWidth = 2.dp, color = contentColor, modifier = Modifier.size(20.dp))
        if (count != null) Text(
            text = count.toString(),
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor.copy(alpha = 0.7f),
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}

@Composable
internal fun ChannelRow(
    number: Int,
    channel: IptvChannel,
    guide: EpgGuide,
    now: Long,
    favorite: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val contentColor = if (focused) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.onSurface
    val current = remember(channel, guide, now) { guide.current(channel, now) }
    val next = remember(channel, guide, now) { guide.next(channel, now) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clip(rowShape)
            .background(rowBackground(focused, false))
            .onFocusChanged { focused = it.isFocused }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = number.toString(),
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor.copy(alpha = 0.7f),
            maxLines = 1,
            modifier = Modifier.width(44.dp)
        )
        ChannelLogo(channel.logo)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 16.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = channel.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = contentColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (favorite) Icon(
                    painter = painterResource(R.drawable.ic_favorite),
                    contentDescription = stringResource(R.string.favorite),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .padding(start = 8.dp)
                        .size(16.dp)
                )
            }
            if (current != null) {
                Text(
                    text = current.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = contentColor.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                ProgramTimes(current, next, now, contentColor)
            }
        }
    }
}

@Composable
private fun ProgramTimes(current: EpgProgram, next: EpgProgram?, now: Long, contentColor: Color) {
    val timeFormat = DateFormat.getTimeFormat(LocalContext.current)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        LinearProgressIndicator(
            progress = { current.progress(now) },
            color = MaterialTheme.colorScheme.primary,
            trackColor = contentColor.copy(alpha = 0.2f),
            drawStopIndicator = {},
            modifier = Modifier.width(96.dp)
        )
        Text(
            text = if (next == null) timeFormat.format(Date(current.stop))
            else stringResource(R.string.tvfork_next_program, timeFormat.format(Date(next.start)), next.title),
            style = MaterialTheme.typography.bodySmall,
            color = contentColor.copy(alpha = 0.7f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 12.dp)
        )
    }
}

@Composable
private fun ChannelLogo(url: String?) {
    val context = LocalContext.current
    val logo by produceState<Bitmap?>(ChannelLogos.cached(url), url) {
        value = url?.let { ChannelLogos.load(context, it) }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = 72.dp, height = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            // The logos are made for dark backgrounds as well as for light ones
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(4.dp)
    ) {
        logo?.let {
            Image(bitmap = it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        } ?: Icon(
            painter = painterResource(R.drawable.ic_tv),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
            modifier = Modifier.size(24.dp)
        )
    }
}

private fun rowBackground(focused: Boolean, selected: Boolean) = when {
    focused -> White
    selected -> WhiteTransparent10
    else -> Transparent
}

@Preview(widthDp = 960)
@Composable
private fun RowsPreview() {
    val now = System.currentTimeMillis()
    val channel = IptvChannel(name = "1+1 HD", url = "http://tv.example/1", tvgId = "1")
    val guide = EpgGuide(mapOf("1" to listOf(EpgProgram(now - 1_800_000L, now + 1_800_000L, "News"), EpgProgram(now + 1_800_000L, now + 3_600_000L, "Movie"))), emptyMap())
    VlcPreview {
        Column {
            GroupRow(name = "All channels", count = 120, selected = true) {}
            ChannelRow(1, channel, guide, now, favorite = true, onClick = {}, onLongClick = {})
        }
    }
}
