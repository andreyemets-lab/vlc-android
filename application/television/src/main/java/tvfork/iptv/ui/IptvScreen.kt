// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.videolan.television.R
import org.videolan.television.ui.compose.composable.components.VLCButton
import tvfork.iptv.ChannelGroups
import tvfork.iptv.IptvPlayer
import tvfork.iptv.IptvRepository
import tvfork.iptv.IptvState

private const val PHONE_PAIR_ACTIVITY = "tvfork.pairing.PhonePairActivity"

/** Frames to wait for the first channel to be displayed */
private const val FOCUS_ATTEMPTS = 10

/** Opens the QR code connecting a phone */
fun openPhoneConnection(context: Context) {
    context.startActivity(Intent().setClassName(context, PHONE_PAIR_ACTIVITY))
}

/**
 * Tab with the IPTV channels
 */
@Composable
fun IptvScreen(onFocusExit: () -> Unit, onFocusEnter: () -> Unit) {
    val context = LocalContext.current
    val repository = remember { IptvRepository.getInstance(context) }
    val sources by repository.sources.collectAsStateWithLifecycle()
    val state by repository.state.collectAsStateWithLifecycle()
    val favorites by repository.favorites.collectAsStateWithLifecycle()
    var showSources by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf(ChannelGroups.ALL) }
    var hasFocus by remember { mutableStateOf(false) }
    val channelsRequester = remember { FocusRequester() }
    val hasChannels = state.channels.isNotEmpty()

    // When the first channels arrive, the message stays there until they have the focus of its button:
    // Android would choose the next focused item by itself if the focused one disappeared
    var showMessage by remember { mutableStateOf(!hasChannels) }
    LaunchedEffect(hasChannels) {
        if (hasChannels && showMessage && hasFocus) for (attempt in 1..FOCUS_ATTEMPTS) {
            withFrameNanos { }
            if (channelsRequester.requestFocus()) break
        }
        showMessage = !hasChannels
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
        if (hasChannels) ChannelsPanel(
            state = state,
            favorites = favorites,
            group = group,
            onSelectGroup = { group = it },
            onPlay = { channels, index -> IptvPlayer.play(context, group, channels, index) },
            onToggleFavorite = { repository.toggleFavorite(it) },
            requester = channelsRequester
        ) {
            item(key = "separator") { Spacer(Modifier.height(16.dp)) }
            item(key = "sources") {
                GroupRow(name = stringResource(R.string.tvfork_channel_lists), count = null, selected = false) { showSources = true }
            }
            item(key = "refresh") {
                GroupRow(name = stringResource(R.string.refresh), count = null, selected = false, loading = state.loading) { repository.refresh(force = true) }
            }
        }
        if (showMessage || !hasChannels) IptvMessage(
            state = state,
            isEmpty = sources.isEmpty(),
            onAddFromPhone = { openPhoneConnection(context) },
            onRefresh = { repository.refresh(force = true) },
            onShowSources = { showSources = true },
            modifier = Modifier.alpha(if (hasChannels) 0f else 1f)
        )
    }
}

/**
 * Shown while there isn't any channel. The buttons are the same ones in all the cases: the focus would be lost
 * if they were replaced while the lists are loading.
 */
@Composable
private fun IptvMessage(
    state: IptvState,
    isEmpty: Boolean,
    onAddFromPhone: () -> Unit,
    onRefresh: () -> Unit,
    onShowSources: () -> Unit,
    modifier: Modifier = Modifier
) {
    val loading = !isEmpty && (state.loading || !state.loaded)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier.widthIn(max = 640.dp)) {
        if (loading) CircularProgressIndicator(modifier = Modifier.padding(bottom = 16.dp))
        Text(
            text = stringResource(if (loading) R.string.tvfork_loading_channels else R.string.tvfork_no_channels_title),
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (!loading) Text(
            text = if (isEmpty) stringResource(R.string.tvfork_no_channels_message)
            else stringResource(R.string.tvfork_lists_failed, state.failedSources.joinToString()),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 8.dp)
        )
        Row(modifier = Modifier.padding(top = 24.dp)) {
            VLCButton(
                icon = if (isEmpty) R.drawable.ic_smartphone else R.drawable.ic_refresh,
                text = if (isEmpty) R.string.tvfork_add_from_phone else R.string.refresh,
                onClick = if (isEmpty) onAddFromPhone else onRefresh
            )
            VLCButton(
                icon = if (isEmpty) R.drawable.ic_add else R.drawable.ic_playlist,
                text = if (isEmpty) R.string.tvfork_enter_address else R.string.tvfork_channel_lists,
                onClick = onShowSources
            )
        }
    }
}
