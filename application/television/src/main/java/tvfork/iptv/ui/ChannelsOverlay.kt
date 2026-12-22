// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv.ui

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.videolan.television.ui.compose.theme.VlcTVTheme
import org.videolan.television.util.EventThrottler
import tvfork.iptv.IptvChannel
import tvfork.iptv.IptvPlayer
import tvfork.iptv.IptvRepository
import java.lang.ref.WeakReference

/** The list goes away after this time without any key */
private const val VISIBLE_TIME = 30_000L

/** The phone can change the channel at the same time */
private const val PLAYING_PERIOD = 1_000L
private const val FOCUS_ATTEMPTS = 30

/**
 * The channels over the video, which goes on: to look for something else to watch, or for what comes next.
 *
 * @param player the screen of the video
 */
class ChannelsOverlay private constructor(private val player: ComponentActivity) : ComponentDialog(player, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen) {

    private val repository = IptvRepository.getInstance(player)
    private var hiding: Job? = null

    /** As in the other screens: a slow TV can't follow a key which stays pressed */
    private val throttler = EventThrottler(100L)

    /** The key which has opened the list can still be pressed */
    private var isOpeningKeyReleased = false

    /** The video can be closed by something else than the remote */
    private val playerObserver = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = dismiss()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ComposeView(context).apply { setContent { VlcTVTheme { Channels() } } })
        player.lifecycle.addObserver(playerObserver)
        setOnDismissListener {
            player.lifecycle.removeObserver(playerObserver)
            hiding?.cancel()
        }
        hideLater()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        hideLater()
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) isOpeningKeyReleased = true
        if (!isOpeningKeyReleased) return true
        // They do the same thing with and without the list
        val isForPlayer = when (event.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_LAST_CHANNEL -> true
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9, in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> true
            else -> false
        }
        if (event.keyCode == KeyEvent.KEYCODE_GUIDE || isForPlayer) {
            if (event.action == KeyEvent.ACTION_DOWN) dismiss()
            return !isForPlayer || player.dispatchKeyEvent(event)
        }
        val isArrow = event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
        return isArrow && event.action == KeyEvent.ACTION_DOWN && throttler.throttleEvent() || super.dispatchKeyEvent(event)
    }

    private fun hideLater() {
        hiding?.cancel()
        hiding = player.lifecycleScope.launch {
            delay(VISIBLE_TIME)
            dismiss()
        }
    }

    private fun play(group: String, channels: List<IptvChannel>, index: Int, playing: IptvChannel?) {
        dismiss()
        // Opening it again would only stop the video for a moment
        if (channels[index].url != playing?.url) player.lifecycleScope.launch { IptvPlayer.change(player, group, channels, index) }
    }

    @Composable
    private fun Channels() {
        val state by repository.state.collectAsStateWithLifecycle()
        val favorites by repository.favorites.collectAsStateWithLifecycle()
        var group by remember { mutableStateOf(repository.lastGroup) }
        val playing by produceState(IptvPlayer.currentChannel()) {
            while (true) {
                delay(PLAYING_PERIOD)
                value = IptvPlayer.currentChannel()
            }
        }
        val requester = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            repository.refresh()
            for (attempt in 1..FOCUS_ATTEMPTS) {
                withFrameNanos { }
                if (runCatching { requester.requestFocus() }.getOrDefault(false)) break
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f))
                .padding(horizontal = VlcTVTheme.dimens.overscanHorizontal)
                .padding(top = VlcTVTheme.dimens.overscanVertical)
        ) {
            ChannelsPanel(
                state = state,
                favorites = favorites,
                group = group,
                onSelectGroup = { group = it },
                onPlay = { channels, index -> play(group, channels, index, playing) },
                onToggleFavorite = { repository.toggleFavorite(it) },
                requester = requester,
                playing = playing
            )
        }
    }

    companion object {
        private var last: WeakReference<ChannelsOverlay>? = null

        fun show(player: ComponentActivity) {
            // The key can be pressed again before the first list is there
            if (last?.get()?.isShowing != true) last = WeakReference(ChannelsOverlay(player).apply { show() })
        }
    }
}
