// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import android.content.Context
import android.content.SharedPreferences
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.plugins.origin
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.get
import io.ktor.server.sessions.sessions
import org.videolan.vlc.remoteaccessserver.R
import org.videolan.vlc.remoteaccessserver.RemoteAccessServer
import org.videolan.vlc.remoteaccessserver.RemoteAccessSession
import org.videolan.vlc.remoteaccessserver.UserSession
import tvfork.diagnostics.Journal

private const val SCRIPT = "tvfork/connect.js"
private const val VLC_SCRIPT = "tvfork/vlc.js"
private const val DEFAULT_PAGE = "/iptv"

/**
 * Accepts the devices which haven't scanned the code of the TV: the TV asks if they can be connected.
 *
 * It replaces the code of VLC, which is only shown in a notification: most TVs don't show them.
 */
internal fun Route.deviceRequestRouting(appContext: Context, settings: SharedPreferences) {
    val script by lazy { appContext.assets.open(SCRIPT).use { it.readBytes() } }
    val vlcScript by lazy { appContext.assets.open(VLC_SCRIPT).use { it.readBytes() } }
    get("/connect") {
        if (call.refuseWithoutEncryption(appContext)) return@get
        if (call.isAccepted(settings)) {
            call.respondRedirect(pageAfterConnection(call.request.queryParameters["to"]))
            return@get
        }
        val texts = appContext.localized()
        val labels = PhonePages.ConnectTexts(
            title = texts.getString(R.string.tvfork_connect_title),
            waiting = texts.getString(R.string.tvfork_connect_waiting),
            device = texts.getString(R.string.tvfork_connect_device, texts.deviceName(call)),
            again = texts.getString(R.string.tvfork_connect_again),
            notAnswering = texts.getString(R.string.tvfork_tv_not_answering)
        )
        val next = pageAfterConnection(call.request.queryParameters["to"])
        call.respondPage(PhonePages.connect(texts.language(), labels, next, "/connect/ask.js?${script.contentHashCode()}"))
    }
    get("/connect/ask.js") {
        if (!call.refuseWithoutEncryption(appContext)) call.respondBytes(script, ContentType.Application.JavaScript)
    }
    get("/connect/vlc.js") {
        call.respondBytes(vlcScript, ContentType.Application.JavaScript)
    }
    post("/connect/ask") {
        if (call.refuseWithoutEncryption(appContext)) return@post
        val texts = appContext.localized()
        if (!DeviceRequestActivity.canBeShown(appContext)) {
            call.respondText(texts.getString(R.string.tvfork_connect_closed, texts.getString(R.string.app_name)), status = HttpStatusCode.Conflict)
            return@post
        }
        val asked = DeviceRequests.ask(texts.deviceName(call), call.request.origin.remoteAddress)
        if (asked == null) {
            call.respondText(texts.getString(R.string.tvfork_connect_busy), status = HttpStatusCode.TooManyRequests)
            return@post
        }
        if (asked.isNew) DeviceRequestActivity.show(appContext, asked.question)
        call.respondText(asked.id)
    }
    post("/connect/answer") {
        if (call.refuseWithoutEncryption(appContext)) return@post
        val texts = appContext.localized()
        when (DeviceRequests.take(call.receiveParameters()["id"])) {
            DeviceRequests.Answer.WAITING -> call.respond(HttpStatusCode.Accepted)
            DeviceRequests.Answer.REFUSED -> call.respondText(texts.getString(R.string.tvfork_connect_refused), status = HttpStatusCode.Forbidden)
            DeviceRequests.Answer.NONE -> call.respondText(texts.getString(R.string.tvfork_connect_expired), status = HttpStatusCode.Gone)
            DeviceRequests.Answer.ACCEPTED -> {
                RemoteAccessSession.injectCookie(call, settings)
                Journal.add("A device has been accepted on the TV: ${DeviceName.of(call.request.header(HttpHeaders.UserAgent))}")
                PhonePairing.onPaired?.invoke()
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }
}

/** @return true if the device doesn't have to be accepted again */
internal fun ApplicationCall.isAccepted(settings: SharedPreferences): Boolean {
    if (RemoteAccessServer.byPassAuth) return true
    val session = sessions.get<UserSession>() ?: return false
    return RemoteAccessSession.validateSession(this, session, settings) != null
}

/** Sends an unknown device to the page asking the TV, and brings it back where it was once it's accepted */
internal suspend fun ApplicationCall.askConnection() = respondRedirect("/connect?to=${pageAfterConnection(request.path())}")

/** Answer to an unknown device: the pages lead to the question, their scripts get an error */
suspend fun ApplicationCall.respondNotAccepted(appContext: Context) {
    val isPage = request.httpMethod == HttpMethod.Get && request.header(HttpHeaders.Accept).orEmpty().contains("text/html")
    if (isPage && isEncrypted(appContext)) askConnection() else respond(HttpStatusCode.Unauthorized)
}

/** Only a page of the TV: the address comes from the link which has been opened */
internal fun pageAfterConnection(page: String?) =
    page?.takeIf { Regex("(/[A-Za-z0-9][A-Za-z0-9._-]*)+").matches(it) && !it.startsWith("/connect") } ?: DEFAULT_PAGE

private fun Context.deviceName(call: ApplicationCall) =
    DeviceName.of(call.request.header(HttpHeaders.UserAgent)) ?: getString(R.string.tvfork_unknown_device)
