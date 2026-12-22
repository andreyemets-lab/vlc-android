// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.videolan.television.R
import org.videolan.television.ui.compose.composable.components.VLCButton
import org.videolan.television.ui.compose.theme.VlcTVTheme
import tvfork.iptv.IptvChannel
import tvfork.iptv.IptvGroup
import tvfork.iptv.IptvPlayer
import tvfork.iptv.IptvRepository
import tvfork.iptv.IptvState

private const val PHONE_PAIR_ACTIVITY = "tvfork.pairing.PhonePairActivity"

private const val ALL_CHANNELS = "all"
private const val FAVORITES = "favorites"
private const val GROUP_PREFIX = "group:"

/** Frames to wait for the first channel to be displayed */
private const val FOCUS_ATTEMPTS = 10

/** Opens the QR code connecting a phone */
fun openPhoneConnection(context: Context) {
    context.startActivity(Intent().setClassName(context, PHONE_PAIR_ACTIVITY))
}

/**
 * Tab with the IPTV channels: their groups on the left, the channels of the selected one on the right.
 */
@Composable
fun IptvScreen(onFocusExit: () -> Unit, onFocusEnter: () -> Unit) {
    val context = LocalContext.current
    val repository = remember { IptvRepository.getInstance(context) }
    val sources by repository.sources.collectAsStateWithLifecycle()
    val state by repository.state.collectAsStateWithLifecycle()
    val favorites by repository.favorites.collectAsStateWithLifecycle()
    var showSources by rememberSaveable { mutableStateOf(false) }
    var hasFocus by rememberSaveable { mutableStateOf(false) }
    val channelsRequester = remember { FocusRequester() }
    val hasChannels = state.channels.isNotEmpty()

    // The focused button disappears when the first channels arrive
    LaunchedEffect(hasChannels) {
        if (hasChannels && hasFocus) repeat(FOCUS_ATTEMPTS) {
            withFrameNanos { }
            if (channelsRequester.requestFocus()) return@LaunchedEffect
        }
    }

    LifecycleResumeEffect(repository) {
        repository.refresh()
        onPauseOrDispose { }
    }

    if (showSources) IptvSourcesDialog(
        sources = sources,
        onAdd = { name, url, guide -> repository.addSource(name, url, guide) },
        onRemove = { repository.removeSource(it.id) },
        onAddFromPhone = {
            showSources = false
            openPhoneConnection(context)
        },
        onDismiss = { showSources = false }
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .focusProperties {
                onEnter = {
                    hasFocus = true
                    onFocusEnter()
                }
                onExit = {
                    hasFocus = false
                    if (requestedFocusDirection == FocusDirection.Up) onFocusExit()
                }
            }
            .focusGroup()
    ) {
        when {
            hasChannels -> ChannelsPanel(
                state = state,
                channelsRequester = channelsRequester,
                favorites = favorites,
                onPlay = { channels, index -> IptvPlayer.play(context, channels, index) },
                onToggleFavorite = { repository.toggleFavorite(it) },
                onRefresh = { repository.refresh(force = true) },
                onShowSources = { showSources = true }
            )
            sources.isEmpty() -> IptvMessage(
                title = stringResource(R.string.tvfork_no_channels_title),
                message = stringResource(R.string.tvfork_no_channels_message)
            ) {
                VLCButton(R.drawable.ic_smartphone, R.string.tvfork_add_from_phone) { openPhoneConnection(context) }
                VLCButton(R.drawable.ic_add, R.string.tvfork_enter_address) { showSources = true }
            }
            state.loading || !state.loaded -> CircularProgressIndicator()
            else -> IptvMessage(
                title = stringResource(R.string.tvfork_no_channels_title),
                message = stringResource(R.string.tvfork_lists_failed, state.failedSources.joinToString())
            ) {
                VLCButton(R.drawable.ic_refresh, R.string.refresh) { repository.refresh(force = true) }
                VLCButton(R.drawable.ic_playlist, R.string.tvfork_channel_lists) { showSources = true }
            }
        }
    }
}

@Composable
private fun IptvMessage(title: String, message: String, buttons: @Composable () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 640.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurface)
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp)
        )
        Row { buttons() }
    }
}

@Composable
private fun ChannelsPanel(
    state: IptvState,
    channelsRequester: FocusRequester,
    favorites: Set<String>,
    onPlay: (List<IptvChannel>, Int) -> Unit,
    onToggleFavorite: (IptvChannel) -> Unit,
    onRefresh: () -> Unit,
    onShowSources: () -> Unit
) {
    var selectedKey by rememberSaveable { mutableStateOf(ALL_CHANNELS) }
    val favoriteChannels = remember(state.channels, favorites) { state.channels.filter { it.url in favorites }.distinctBy { it.url } }
    // A group can disappear when the lists change
    val selectedGroup = state.groups.firstOrNull { GROUP_PREFIX + it.name == selectedKey }
    val channels = when {
        selectedKey == FAVORITES && favoriteChannels.isNotEmpty() -> favoriteChannels
        selectedGroup != null -> selectedGroup.channels
        else -> state.channels
    }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000L)
            value = System.currentTimeMillis()
        }
    }

    Row(modifier = Modifier.fillMaxSize()) {
        GroupsColumn(
            groups = state.groups,
            channelsCount = state.channels.size,
            favoritesCount = favoriteChannels.size,
            selectedKey = selectedKey,
            loading = state.loading,
            onSelect = { selectedKey = it },
            onRefresh = onRefresh,
            onShowSources = onShowSources
        )
        Spacer(Modifier.width(24.dp))
        val listState = rememberLazyListState()
        LaunchedEffect(selectedKey) { listState.scrollToItem(0) }
        LazyColumn(
            state = listState,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(bottom = VlcTVTheme.dimens.overscanVertical)
                .focusRequester(channelsRequester)
        ) {
            itemsIndexed(channels) { index, channel ->
                ChannelRow(
                    number = index + 1,
                    channel = channel,
                    guide = state.guide,
                    now = now,
                    favorite = channel.url in favorites,
                    onClick = { onPlay(channels, index) },
                    onLongClick = { onToggleFavorite(channel) }
                )
            }
        }
    }
}

@Composable
private fun GroupsColumn(
    groups: List<IptvGroup>,
    channelsCount: Int,
    favoritesCount: Int,
    selectedKey: String,
    loading: Boolean,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onShowSources: () -> Unit
) {
    val selectedRequester = remember { FocusRequester() }
    fun Modifier.selectable(key: String) = if (key == selectedKey) focusRequester(selectedRequester) else this

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .width(232.dp)
            .fillMaxHeight()
            .padding(bottom = VlcTVTheme.dimens.overscanVertical)
            // Come back to the selected group, not to the closest one
            .focusProperties { onEnter = { runCatching { selectedRequester.requestFocus() } } }
            .focusGroup()
    ) {
        item(key = ALL_CHANNELS) {
            GroupRow(
                name = stringResource(R.string.tvfork_all_channels),
                count = channelsCount,
                selected = selectedKey == ALL_CHANNELS,
                modifier = Modifier.selectable(ALL_CHANNELS)
            ) { onSelect(ALL_CHANNELS) }
        }
        if (favoritesCount > 0) item(key = FAVORITES) {
            GroupRow(
                name = stringResource(R.string.tvfork_favorite_channels),
                count = favoritesCount,
                selected = selectedKey == FAVORITES,
                modifier = Modifier.selectable(FAVORITES)
            ) { onSelect(FAVORITES) }
        }
        if (groups.size > 1) items(groups, key = { GROUP_PREFIX + it.name }) { group ->
            val key = GROUP_PREFIX + group.name
            GroupRow(
                name = group.name.ifEmpty { stringResource(R.string.tvfork_other_channels) },
                count = group.channels.size,
                selected = selectedKey == key,
                modifier = Modifier.selectable(key)
            ) { onSelect(key) }
        }
        item(key = "separator") { Spacer(Modifier.height(16.dp)) }
        item(key = "sources") {
            GroupRow(name = stringResource(R.string.tvfork_channel_lists), count = null, selected = false, onClick = onShowSources)
        }
        item(key = "refresh") {
            GroupRow(name = stringResource(R.string.refresh), count = null, selected = false, loading = loading, onClick = onRefresh)
        }
    }
}
