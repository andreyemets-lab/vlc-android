// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.videolan.tools.isAppStarted
import org.videolan.vlc.remoteaccessserver.R
import org.videolan.vlc.remoteaccessserver.routing.respondJson
import tvfork.autoshow.AutoShow
import tvfork.iptv.ChannelGroups
import tvfork.iptv.ChannelLogos
import tvfork.iptv.IptvChannel
import tvfork.iptv.IptvPlayer
import tvfork.iptv.IptvRepository
import tvfork.iptv.channelsOf

private const val SCRIPT = "tvfork/channels.js"

/** Made again only when the channels change: it takes time when there are thousands of them */
@Volatile
private var phoneChannels = PhoneChannels(emptyList())

private suspend fun phoneChannelsOf(channels: List<IptvChannel>): PhoneChannels =
    phoneChannels.takeIf { it.channels === channels } ?: withContext(Dispatchers.Default) { PhoneChannels(channels) }.also { phoneChannels = it }

/** What the remote of VLC is told about the address of what is played. It only needs a different one for each channel */
internal fun Uri.toPhoneAddress(): String =
    if (IptvPlayer.isChannel(this)) "channel:${PhoneChannels.idOf(toString())}" else toString()

/**
 * The page where the channels are chosen. It tells nothing by itself: an unknown device is sent to the page asking the TV.
 */
internal fun Route.channelsPageRouting(appContext: Context, settings: SharedPreferences) {
    val script by lazy { appContext.assets.open(SCRIPT).use { it.readBytes() } }
    get("/iptv") {
        if (call.refuseWithoutEncryption(appContext)) return@get
        if (!call.isAccepted(settings)) {
            call.askConnection()
            return@get
        }
        val texts = appContext.localized()
        val labels = PhonePages.ChannelTexts(
            title = texts.getString(R.string.tvfork_channels),
            lists = texts.getString(R.string.tvfork_lists),
            remote = texts.getString(R.string.tvfork_remote),
            search = texts.getString(R.string.tvfork_search_channels),
            all = texts.getString(R.string.tvfork_all_channels),
            favorites = texts.getString(R.string.tvfork_favorite_channels),
            others = texts.getString(R.string.tvfork_other_channels),
            now = texts.getString(R.string.tvfork_now_on_tv, "%s"),
            loading = texts.getString(R.string.tvfork_loading_channels),
            failed = texts.getString(R.string.tvfork_lists_failed, "%s"),
            nothingFound = texts.getString(R.string.tvfork_nothing_found),
            searchEverywhere = texts.getString(R.string.tvfork_search_everywhere),
            notAnswering = texts.getString(R.string.tvfork_tv_not_answering)
        )
        // The browser keeps the script for a day: its address changes when it's updated
        call.respondPage(PhonePages.channels(texts.language(), labels, "/iptv/channels.js?${script.contentHashCode()}"))
    }
    get("/iptv/channels.js") {
        if (!call.refuseWithoutEncryption(appContext)) call.respondBytes(script, ContentType.Application.JavaScript)
    }
}

/** What the page needs, and the management of the channel lists */
internal fun Route.channelsRouting(appContext: Context) {
    val repository by lazy { IptvRepository.getInstance(appContext) }

    get("/iptv/channels") {
        // Reads the lists again only if they are too old or if one of them has failed. The phone doesn't ask it each
        // time: it asks for the channels as soon as they change, and reading them again changes them
        if ("update" in call.request.queryParameters) repository.refresh()
        val version = repository.version()
        val state = repository.state.value
        val channels = phoneChannelsOf(state.channels)
        val json = withContext(Dispatchers.Default) {
            channels.toJson(state, repository.favorites.value, repository.sources.value.size, version, System.currentTimeMillis())
        }
        call.respondJson(json)
    }
    get("/iptv/now") {
        val playing = withContext(Dispatchers.Main) { IptvPlayer.currentChannel() }
        call.respondJson(PhoneChannels.nowJson(repository.version(), playing))
    }
    get("/iptv/logo") {
        val channel = phoneChannelsOf(repository.state.value.channels)[call.request.queryParameters["id"]]
        val logo = channel?.logo?.let { ChannelLogos.file(appContext, it) }
        if (logo == null) {
            call.respond(HttpStatusCode.NotFound)
            return@get
        }
        // It comes from anywhere: it must never be used as something else than an image
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Content-Security-Policy", "default-src 'none'")
        call.respond(LocalFileContent(logo.file, ContentType.parse(logo.type)))
    }
    post("/iptv/play") {
        val parameters = call.receiveParameters()
        val texts = appContext.localized()
        val state = repository.state.value
        val channel = phoneChannelsOf(state.channels)[parameters["id"]]
        if (channel == null) {
            call.respondText(texts.getString(R.string.tvfork_channel_removed), status = HttpStatusCode.NotFound)
            return@post
        }
        // A channel can have left the favorites since the phone has read them
        val (group, channels) = listOf(parameters["group"].orEmpty(), ChannelGroups.ALL)
            .map { it to state.channelsOf(it, repository.favorites.value) }
            .first { (_, channels) -> channels.any { it.url == channel.url } }
        // The same channel can be several times in a list
        val index = parameters["index"]?.toIntOrNull()?.takeIf { channels.getOrNull(it)?.url == channel.url }
            ?: channels.indexOfFirst { it.url == channel.url }
        val isOpened = withContext(Dispatchers.Main) {
            if (isAppStarted()) {
                IptvPlayer.change(appContext, group, channels, index)
                true
            } else AutoShow.openChannel(appContext, group, channel)
        }
        if (isOpened) call.respond(HttpStatusCode.NoContent)
        else call.respondText(texts.getString(R.string.tvfork_open_player_first, texts.getString(R.string.app_name)), status = HttpStatusCode.Conflict)
    }

    get("/iptv/lists") {
        call.respondLists(appContext)
    }
    post("/iptv/add") {
        val parameters = call.receiveParameters()
        val isAdded = repository.addSource(parameters["name"].orEmpty(), parameters["url"].orEmpty(), parameters["epg"])
        if (isAdded) call.respondRedirect("/iptv")
        else call.respondLists(appContext, appContext.localized().getString(R.string.tvfork_invalid_address))
    }
    // A season found by another application: unlike with /iptv/add, there is no address where the list could be read again
    post("/iptv/save") {
        val parameters = call.receiveParameters()
        val isSaved = withContext(Dispatchers.IO) { repository.saveList(parameters["name"].orEmpty(), parameters["list"].orEmpty()) }
        call.respond(if (isSaved) HttpStatusCode.NoContent else HttpStatusCode.BadRequest)
    }
    post("/iptv/remove") {
        call.receiveParameters()["id"]?.let { repository.removeSource(it) }
        call.respondRedirect("/iptv/lists")
    }
}

/** Changes with everything the phone shows, except the time */
private fun IptvRepository.version(): String {
    val state = state.value
    return listOf(state.channels, state.guide, state.failedSources, state.loading, favorites.value, sources.value)
        .joinToString("-") { if (it is Boolean) it.toString() else System.identityHashCode(it).toString(Character.MAX_RADIX) }
}

private suspend fun ApplicationCall.respondLists(appContext: Context, error: String? = null) {
    val texts = appContext.localized()
    val lists = IptvRepository.getInstance(appContext).sources.value.map { PhonePages.ChannelList(it.id, it.name, it.url) }
    val labels = PhonePages.ListTexts(
        title = texts.getString(R.string.tvfork_channel_lists),
        name = texts.getString(R.string.tvfork_list_name),
        address = texts.getString(R.string.tvfork_list_address),
        guide = texts.getString(R.string.tvfork_guide_address),
        add = texts.getString(R.string.tvfork_add),
        remove = texts.getString(R.string.tvfork_remove),
        sent = texts.getString(R.string.tvfork_list_sent),
        channels = texts.getString(R.string.tvfork_channels),
        back = texts.getString(R.string.tvfork_page_back),
        diagnostics = texts.getString(R.string.tvfork_diagnostics)
    )
    respondPage(PhonePages.lists(texts.language(), labels, lists, error))
}
