// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.plugins.origin
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import org.videolan.resources.AppContextProvider
import org.videolan.tools.getContextWithLocale
import org.videolan.vlc.remoteaccessserver.R
import org.videolan.vlc.remoteaccessserver.RemoteAccessServer
import org.videolan.vlc.remoteaccessserver.RemoteAccessSession
import org.videolan.vlc.remoteaccessserver.routing.isFlooding
import tvfork.iptv.IptvRepository
import java.util.Locale

private const val TAG = "TV/PairingRouting"

/**
 * Accepts the phones which have scanned the QR code of the TV
 */
fun Route.publicPairingRouting(appContext: Context, settings: SharedPreferences) {
    get("/pair") {
        // The session must never be sent without encryption. serverPort comes from the Host header, localPort doesn't
        if (!RemoteAccessServer.byPassAuth && !RemoteAccessServer.getInstance(appContext).isHttpsPort(call.request.local.localPort)) {
            call.respond(HttpStatusCode.Forbidden)
            return@get
        }
        val texts = appContext.localized()
        if (!PhonePairing.accepts(call.request.queryParameters["code"])) {
            val address = call.request.origin.remoteAddress
            val status = if (isFlooding(appContext, address)) {
                Log.w(TAG, "Too many requests from $address")
                HttpStatusCode.TooManyRequests
            } else HttpStatusCode.Forbidden
            call.respondPage(PhonePages.message(texts.language(), texts.getString(R.string.tvfork_page_expired)), status)
            return@get
        }
        RemoteAccessSession.injectCookie(call, settings)
        PhonePairing.onPaired?.invoke()
        call.respondConnected(texts)
    }
}

/**
 * Pages needing an accepted phone
 */
fun Route.authenticatedPairingRouting(appContext: Context) {
    get("/pair/done") {
        call.respondConnected(appContext.localized())
    }
    get("/iptv") {
        call.respondChannels(appContext)
    }
    post("/iptv/add") {
        val parameters = call.receiveParameters()
        val added = IptvRepository.getInstance(appContext)
            .addSource(parameters["name"].orEmpty(), parameters["url"].orEmpty(), parameters["epg"])
        if (added) call.respondRedirect("/iptv")
        else call.respondChannels(appContext, appContext.localized().getString(R.string.tvfork_invalid_address))
    }
    post("/iptv/remove") {
        call.receiveParameters()["id"]?.let { IptvRepository.getInstance(appContext).removeSource(it) }
        call.respondRedirect("/iptv")
    }
}

private suspend fun ApplicationCall.respondConnected(texts: Context) {
    val links = listOf(texts.getString(R.string.tvfork_page_remote) to "/index.html", texts.getString(R.string.tvfork_channels) to "/iptv")
    respondPage(PhonePages.message(texts.language(), texts.getString(R.string.tvfork_phone_connected), links))
}

private suspend fun ApplicationCall.respondChannels(appContext: Context, error: String? = null) {
    val texts = appContext.localized()
    val lists = IptvRepository.getInstance(appContext).sources.value.map { PhonePages.ChannelList(it.id, it.name, it.url) }
    val labels = PhonePages.ChannelTexts(
        title = texts.getString(R.string.tvfork_channel_lists),
        name = texts.getString(R.string.tvfork_list_name),
        address = texts.getString(R.string.tvfork_list_address),
        guide = texts.getString(R.string.tvfork_guide_address),
        add = texts.getString(R.string.tvfork_add),
        remove = texts.getString(R.string.tvfork_remove),
        back = texts.getString(R.string.tvfork_page_back)
    )
    respondPage(PhonePages.channels(texts.language(), labels, lists, error))
}

private suspend fun ApplicationCall.respondPage(html: String, status: HttpStatusCode = HttpStatusCode.OK) {
    // The pages depend on the session and the address of the first one holds the code
    response.header(HttpHeaders.CacheControl, "no-store")
    response.header("Referrer-Policy", "no-referrer")
    response.header("X-Frame-Options", "DENY")
    respondText(html, ContentType.Text.Html, status)
}

private fun Context.localized(): Context = getContextWithLocale(AppContextProvider.locale)

private fun Context.language(): String {
    @Suppress("DEPRECATION")
    val locale: Locale = resources.configuration.locale
    return locale.language
}
