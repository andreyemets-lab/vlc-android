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
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import org.videolan.resources.AppContextProvider
import org.videolan.tools.getContextWithLocale
import org.videolan.vlc.remoteaccessserver.R
import org.videolan.vlc.remoteaccessserver.RemoteAccessServer
import org.videolan.vlc.remoteaccessserver.RemoteAccessSession
import org.videolan.vlc.remoteaccessserver.routing.isFlooding
import tvfork.diagnostics.Journal
import java.util.Locale

private const val TAG = "TV/PairingRouting"

/**
 * Accepts the phones which have scanned the QR code of the TV
 */
fun Route.publicPairingRouting(appContext: Context, settings: SharedPreferences) {
    get("/pair") {
        if (call.refuseWithoutEncryption(appContext)) return@get
        val texts = appContext.localized()
        if (!PhonePairing.accepts(call.request.queryParameters["code"])) {
            val address = call.request.origin.remoteAddress
            val status = if (isFlooding(appContext, address)) {
                Log.w(TAG, "Too many requests from $address")
                HttpStatusCode.TooManyRequests
            } else HttpStatusCode.Forbidden
            val links = listOf(texts.getString(R.string.tvfork_connect_on_tv) to "/connect")
            call.respondPage(PhonePages.message(texts.language(), texts.getString(R.string.tvfork_page_expired), links), status)
            return@get
        }
        RemoteAccessSession.injectCookie(call, settings)
        Journal.add("A phone has been connected")
        PhonePairing.onPaired?.invoke()
        call.respondConnected(texts)
    }
    deviceRequestRouting(appContext, settings)
    channelsPageRouting(appContext, settings)
}

/**
 * Pages needing an accepted phone
 */
fun Route.authenticatedPairingRouting(appContext: Context) {
    get("/pair/done") {
        call.respondConnected(appContext.localized())
    }
    channelsRouting(appContext)
    diagnosticsRouting(appContext)
}

/** The session must never be sent without encryption. serverPort comes from the Host header, localPort doesn't */
internal suspend fun ApplicationCall.refuseWithoutEncryption(appContext: Context): Boolean {
    if (RemoteAccessServer.byPassAuth || isEncrypted(appContext)) return false
    respond(HttpStatusCode.Forbidden)
    return true
}

internal fun ApplicationCall.isEncrypted(appContext: Context) = RemoteAccessServer.getInstance(appContext).isHttpsPort(request.local.localPort)

private suspend fun ApplicationCall.respondConnected(texts: Context) {
    val links = listOf(texts.getString(R.string.tvfork_channels) to "/iptv", texts.getString(R.string.tvfork_page_remote) to "/index.html")
    respondPage(PhonePages.message(texts.language(), texts.getString(R.string.tvfork_phone_connected), links))
}

internal suspend fun ApplicationCall.respondPage(html: String, status: HttpStatusCode = HttpStatusCode.OK) {
    // The pages depend on the session and the address of the first one holds the code
    response.header(HttpHeaders.CacheControl, "no-store")
    // Not no-referrer: the browsers would also hide the origin of the forms, which the server then refuses
    response.header("Referrer-Policy", "same-origin")
    response.header(
        "Content-Security-Policy",
        "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; img-src 'self'; connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'"
    )
    respondText(html, ContentType.Text.Html, status)
}

internal fun Context.localized(): Context = getContextWithLocale(AppContextProvider.locale)

internal fun Context.language(): String {
    @Suppress("DEPRECATION")
    val locale: Locale = resources.configuration.locale
    return locale.language
}
