// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

import android.content.Context
import io.ktor.http.ContentType
import io.ktor.server.application.call
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import org.videolan.vlc.remoteaccessserver.R
import tvfork.diagnostics.DiagnosticReport

private const val SCRIPT = "tvfork/diagnostics.js"

/** What the user can send to the developer when something doesn't work on this TV */
internal fun Route.diagnosticsRouting(appContext: Context) {
    val script by lazy { appContext.assets.open(SCRIPT).use { it.readBytes() } }
    get("/iptv/diagnostics") {
        val texts = appContext.localized()
        val labels = PhonePages.DiagnosticTexts(
            title = texts.getString(R.string.tvfork_diagnostics),
            explanation = texts.getString(R.string.tvfork_diagnostics_explanation),
            copy = texts.getString(R.string.tvfork_copy),
            copied = texts.getString(R.string.tvfork_copied),
            share = texts.getString(R.string.tvfork_share),
            back = texts.getString(R.string.tvfork_page_back)
        )
        val address = "/iptv/diagnostics.js?${script.contentHashCode()}"
        call.respondPage(PhonePages.diagnostics(texts.language(), labels, DiagnosticReport.create(appContext), address))
    }
    get("/iptv/diagnostics.js") {
        call.respondBytes(script, ContentType.Application.JavaScript)
    }
}
