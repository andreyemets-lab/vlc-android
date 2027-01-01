// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv.ui

import android.text.format.DateFormat
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.videolan.television.R
import org.videolan.television.ui.compose.theme.VlcTVTheme
import tvfork.iptv.ChannelGroups
import tvfork.iptv.EpgGuide
import tvfork.iptv.IptvChannel
import tvfork.iptv.IptvGroup
import tvfork.iptv.IptvState
import tvfork.iptv.LastVideo
import tvfork.iptv.channelsOf
import java.util.Date

/** Channels shown above the chosen one, when it's not one of the first ones */
private const val ROWS_ABOVE = 2

private const val NOW_PERIOD = 30_000L

/** The programmes of a channel are only shown once it keeps the focus: not while the list is being scrolled */
private const val PROGRAMS_DELAY = 200L

/**
 * Groups of channels on the left, then the channels of the selected one. When there is a TV guide, the programmes of
 * the channel having the focus are on the right.
 *
 * @param group key of the selected group, see [ChannelGroups]
 * @param requester gives the focus to the channels
 * @param playing the channel on the screen: it gets the focus first
 * @param menu what comes after the groups
 */
@Composable
internal fun ChannelsPanel(
    state: IptvState,
    favorites: Set<String>,
    group: String,
    onSelectGroup: (String) -> Unit,
    onPlay: (List<IptvChannel>, Int) -> Unit,
    onToggleFavorite: (IptvChannel) -> Unit,
    requester: FocusRequester,
    modifier: Modifier = Modifier,
    playing: IptvChannel? = null,
    menu: LazyListScope.() -> Unit = {}
) {
    // A group can disappear when the lists change
    val channels = remember(state.channels, favorites, group) { state.channelsOf(group, favorites) }
    var chosen by rememberSaveable(group) {
        val index = channels.indexOfFirst { it.url == playing?.url }
        // A season opens on the episode where it has been left
        mutableIntStateOf((if (index >= 0) index else LastVideo.episodeOf(group)?.let { name -> channels.indexOfFirst { it.name == name } } ?: 0).coerceAtLeast(0))
    }
    var isChoosing by remember { mutableStateOf(false) }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            // At the beginning of each minute, and in the middle of it
            delay(NOW_PERIOD - System.currentTimeMillis() % NOW_PERIOD)
            value = System.currentTimeMillis()
        }
    }
    val hasGuide = !state.guide.isEmpty

    Row(modifier = modifier.fillMaxSize()) {
        GroupsColumn(
            groups = state.groups,
            channelsCount = state.channels.size,
            favoritesCount = remember(state.channels, favorites) { state.channels.asSequence().map { it.url }.filter { it in favorites }.distinct().count() },
            selectedKey = group,
            onSelect = onSelectGroup,
            menu = menu,
            modifier = Modifier.width(if (hasGuide) 192.dp else 232.dp)
        )
        Spacer(Modifier.width(if (hasGuide) 16.dp else 24.dp))

        val listState = rememberLazyListState(initialFirstVisibleItemIndex = (chosen - ROWS_ABOVE).coerceAtLeast(0))
        var listedGroup by rememberSaveable { mutableStateOf(group) }
        LaunchedEffect(group) {
            if (listedGroup != group) listState.scrollToItem((chosen - ROWS_ABOVE).coerceAtLeast(0))
            listedGroup = group
        }
        val chosenRequester = remember { FocusRequester() }
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(bottom = VlcTVTheme.dimens.overscanVertical)
                .focusRequester(requester)
                .onFocusChanged { isChoosing = it.hasFocus }
                // Come back to the same channel, not to the closest one
                .focusProperties { onEnter = { runCatching { chosenRequester.requestFocus() } } }
                .focusGroup()
        ) {
            itemsIndexed(channels) { index, channel ->
                ChannelRow(
                    number = index + 1,
                    channel = channel,
                    guide = state.guide,
                    now = now,
                    favorite = channel.url in favorites,
                    playing = channel.url == playing?.url,
                    selected = index == chosen && !isChoosing && hasGuide,
                    compact = hasGuide,
                    onFocused = { chosen = index },
                    onClick = { onPlay(channels, index) },
                    onLongClick = { onToggleFavorite(channel) },
                    modifier = if (index == chosen) Modifier.focusRequester(chosenRequester) else Modifier
                )
            }
        }

        if (hasGuide) {
            Spacer(Modifier.width(16.dp))
            ProgramsColumn(
                channel = channels.getOrNull(chosen),
                guide = state.guide,
                now = now,
                onPlay = { onPlay(channels, chosen) },
                modifier = Modifier.width(264.dp)
            )
        }
    }
}

@Composable
private fun GroupsColumn(
    groups: List<IptvGroup>,
    channelsCount: Int,
    favoritesCount: Int,
    selectedKey: String,
    onSelect: (String) -> Unit,
    menu: LazyListScope.() -> Unit,
    modifier: Modifier = Modifier
) {
    val selectedRequester = remember { FocusRequester() }
    fun Modifier.selectable(key: String) = if (key == selectedKey) focusRequester(selectedRequester) else this

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .fillMaxHeight()
            .padding(bottom = VlcTVTheme.dimens.overscanVertical)
            // Come back to the selected group, not to the closest one
            .focusProperties { onEnter = { runCatching { selectedRequester.requestFocus() } } }
            .focusGroup()
    ) {
        item(key = ChannelGroups.ALL) {
            GroupRow(
                name = stringResource(R.string.tvfork_all_channels),
                count = channelsCount,
                selected = selectedKey == ChannelGroups.ALL,
                modifier = Modifier.selectable(ChannelGroups.ALL)
            ) { onSelect(ChannelGroups.ALL) }
        }
        if (favoritesCount > 0) item(key = ChannelGroups.FAVORITES) {
            GroupRow(
                name = stringResource(R.string.tvfork_favorite_channels),
                count = favoritesCount,
                selected = selectedKey == ChannelGroups.FAVORITES,
                modifier = Modifier.selectable(ChannelGroups.FAVORITES)
            ) { onSelect(ChannelGroups.FAVORITES) }
        }
        if (groups.size > 1) items(groups, key = { ChannelGroups.keyOf(it) }) { group ->
            val key = ChannelGroups.keyOf(group)
            GroupRow(
                name = group.name.ifEmpty { stringResource(R.string.tvfork_other_channels) },
                count = group.channels.size,
                selected = selectedKey == key,
                modifier = Modifier.selectable(key)
            ) { onSelect(key) }
        }
        menu()
    }
}

/** What the channel shows now and until the next day */
@Composable
private fun ProgramsColumn(channel: IptvChannel?, guide: EpgGuide, now: Long, onPlay: () -> Unit, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(channel) }
    LaunchedEffect(channel) {
        delay(PROGRAMS_DELAY)
        shown = channel
    }
    val programs = remember(shown, guide, now) { shown?.let { guide.programs(it) }.orEmpty().filter { it.stop > now } }
    Column(modifier = modifier.fillMaxHeight()) {
        Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                text = shown?.name.orEmpty(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            // The current time, to know what is about to begin
            Text(
                text = DateFormat.getTimeFormat(LocalContext.current).format(Date(now)),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 12.dp)
            )
        }
        if (programs.isEmpty()) Text(
            text = shown?.takeIf { it.isEpisode }?.group ?: stringResource(R.string.tvfork_no_programs),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
        // Each channel begins with its current programme
        else key(shown) {
            val firstRequester = remember { FocusRequester() }
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                    .padding(bottom = VlcTVTheme.dimens.overscanVertical)
                    // The programmes of another channel are about to be shown: the focus would disappear with these ones
                    .focusProperties { onEnter = { if (shown != channel) cancelFocusChange() else runCatching { firstRequester.requestFocus() } } }
                    .focusGroup()
            ) {
                itemsIndexed(programs) { index, program ->
                    ProgramRow(
                        program = program,
                        previous = programs.getOrNull(index - 1),
                        now = now,
                        onClick = onPlay,
                        modifier = if (index == 0) Modifier.focusRequester(firstRequester) else Modifier
                    )
                }
            }
        }
    }
}
