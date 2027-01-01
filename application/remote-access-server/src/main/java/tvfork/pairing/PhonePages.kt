// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

/**
 * Small pages opened on the phone. They don't need the VLC web interface.
 */
internal object PhonePages {

    /** @property address empty if another device has sent what is in the list */
    class ChannelList(val id: String, val name: String, val address: String)

    class ListTexts(
        val title: String,
        val name: String,
        val address: String,
        val guide: String,
        val add: String,
        val remove: String,
        val sent: String,
        val channels: String,
        val back: String,
        val diagnostics: String
    )

    class DiagnosticTexts(
        val title: String,
        val explanation: String,
        val copy: String,
        val copied: String,
        val share: String,
        val back: String
    )

    /** @property failed with a %s in place of the names of the lists, as [now] with the one of a channel */
    class ChannelTexts(
        val title: String,
        val lists: String,
        val remote: String,
        val search: String,
        val all: String,
        val favorites: String,
        val others: String,
        val now: String,
        val loading: String,
        val failed: String,
        val nothingFound: String,
        val searchEverywhere: String,
        val notAnswering: String
    )

    class ConnectTexts(
        val title: String,
        val waiting: String,
        val device: String,
        val again: String,
        val notAnswering: String
    )

    fun message(language: String, title: String, links: List<Pair<String, String>> = emptyList()) = page(
        language, title,
        links.joinToString("") { (label, address) -> """<a class="button" href="${escape(address)}">${escape(label)}</a>""" }
    )

    /**
     * Page of an unknown device while the TV asks if it can be connected
     *
     * @param next page opened once the device is accepted
     * @param script address of the script asking the TV
     */
    fun connect(language: String, texts: ConnectTexts, next: String, script: String) = page(
        language, texts.title,
        """<p id="status" role="status" data-next="${escape(next)}" data-waiting="${escape(texts.waiting)}" data-not-answering="${escape(texts.notAnswering)}">${escape(texts.waiting)}</p>
<button id="again" type="button" hidden>${escape(texts.again)}</button>
<p>${escape(texts.device)}</p>""",
        script
    )

    /** The page of VLC with a script leaving its screen asking for a code, which a TV doesn't show */
    fun withoutCode(html: String, script: String) = html.replaceFirst("</head>", """<script src="${escape(script)}" defer></script></head>""")

    /** Management of the channel lists */
    fun lists(language: String, texts: ListTexts, lists: List<ChannelList>, error: String?) = page(
        language, texts.title,
        buildString {
            if (error != null) append("""<p class="error" role="alert">${escape(error)}</p>""")
            lists.forEach { list ->
                append("""<form class="list" method="post" action="/iptv/remove">""")
                append("""<input type="hidden" name="id" value="${escape(list.id)}">""")
                append("""<div><b>${escape(list.name)}</b><small>${escape(if (list.address.isEmpty()) texts.sent else hideCredentials(list.address))}</small></div>""")
                append("""<button class="quiet">${escape(texts.remove)}</button></form>""")
            }
            append("""<form method="post" action="/iptv/add">""")
            append("""<label>${escape(texts.address)}<input name="url" type="url" inputmode="url" placeholder="https://" autocapitalize="off" autocomplete="off" required></label>""")
            append("""<label>${escape(texts.guide)}<input name="epg" type="url" inputmode="url" placeholder="https://" autocapitalize="off" autocomplete="off"></label>""")
            append("""<label>${escape(texts.name)}<input name="name" autocomplete="off"></label>""")
            append("""<button>${escape(texts.add)}</button></form>""")
            if (lists.isEmpty()) append("""<a class="button quiet" href="/pair/done">${escape(texts.back)}</a>""")
            else append("""<a class="button quiet" href="/iptv">${escape(texts.channels)}</a>""")
            append("""<a class="button quiet" href="/iptv/diagnostics">${escape(texts.diagnostics)}</a>""")
        }
    )

    /**
     * @param report what the phone copies or shares
     * @param script address of the script doing it
     */
    fun diagnostics(language: String, texts: DiagnosticTexts, report: String, script: String) = page(
        language, texts.title,
        """<p>${escape(texts.explanation)}</p>
<button id="copy" type="button" aria-live="polite" data-done="${escape(texts.copied)}">${escape(texts.copy)}</button>
<button id="share" class="quiet" type="button" hidden>${escape(texts.share)}</button>
<textarea id="report" aria-label="${escape(texts.title)}" readonly>${escape(report)}</textarea>
<a class="button quiet" href="/iptv/lists">${escape(texts.back)}</a>""",
        script
    )

    /**
     * Choice of a channel. The channels are read and shown by a script: there can be thousands of them.
     *
     * @param script address of the script
     */
    fun channels(language: String, texts: ChannelTexts, script: String) = """<!DOCTYPE html>
<html lang="${escape(language)}">
<head>
${head(texts.title)}
<style>
$STYLE
$CHANNELS_STYLE
</style>
<script src="${escape(script)}" defer></script>
</head>
<body class="channels" data-now="${escape(texts.now)}" data-loading="${escape(texts.loading)}" data-failed="${escape(texts.failed)}" data-all="${escape(texts.all)}" data-favorites="${escape(texts.favorites)}" data-others="${escape(texts.others)}" data-nothing-found="${escape(texts.nothingFound)}" data-not-answering="${escape(texts.notAnswering)}">
<header>
<div><h1>${escape(texts.title)}</h1><p id="now" aria-live="polite"></p></div>
<nav><a href="/iptv/lists">${escape(texts.lists)}</a><a href="/index.html">${escape(texts.remote)}</a></nav>
</header>
<form id="filters" role="search">
<input id="search" type="search" placeholder="${escape(texts.search)}" aria-label="${escape(texts.search)}" enterkeyhint="search" autocapitalize="off" autocomplete="off" autocorrect="off" spellcheck="false">
<div id="groups"></div>
</form>
<main>
<p id="failed" class="error" hidden></p>
<ol id="channels"></ol>
<p id="message" role="status">${escape(texts.loading)}</p>
<button id="everywhere" class="quiet" type="button" hidden>${escape(texts.searchEverywhere)}</button>
</main>
<p id="problem" class="error" role="alert" hidden></p>
</body>
</html>
"""

    /** The addresses of the providers hold the credentials: only show where they come from */
    fun hideCredentials(address: String): String {
        val host = address.substringAfter("://").substringBefore('/').substringBefore('?').substringAfterLast('@')
        return address.substringBefore("://") + "://" + host + "/…"
    }

    fun escape(text: String) = buildString(text.length) {
        text.forEach { char ->
            when (char) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(char)
            }
        }
    }

    private fun head(title: String) = """<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="theme-color" content="#011422">
<title>${escape(title)}</title>"""

    private fun page(language: String, title: String, content: String, script: String? = null) = """<!DOCTYPE html>
<html lang="${escape(language)}">
<head>
${head(title)}
<style>
$STYLE
</style>
${if (script == null) "" else """<script src="${escape(script)}" defer></script>"""}
</head>
<body>
<h1>${escape(title)}</h1>
$content
</body>
</html>
"""

    private const val STYLE = """:root { color-scheme: dark; }
* { box-sizing: border-box; }
[hidden] { display: none !important; }
body { margin: 0 auto; max-width: 32rem; padding: 2rem 1.25rem; background: #011422; color: #fff; font: 1.0625rem/1.5 system-ui, sans-serif; }
h1 { margin: 0 0 1.5rem; font-size: 1.5rem; line-height: 1.25; }
p { margin: 0 0 1rem; color: #c3ccd3; }
form { display: grid; gap: 1rem; margin: 0 0 1rem; }
label { display: grid; gap: .375rem; color: #c3ccd3; }
input { width: 100%; min-height: 3rem; padding: .5rem .875rem; border: 1px solid #5c6d7a; border-radius: .75rem; background: #152836; color: #fff; font: inherit; }
textarea { display: block; width: 100%; height: 50vh; margin: 0 0 .75rem; padding: .75rem; border: 1px solid #5c6d7a; border-radius: .75rem; background: #152836; color: #fff; font: .75rem/1.5 ui-monospace, monospace; white-space: pre; }
::placeholder { color: #a4b2bd; opacity: 1; }
button, .button { display: block; width: 100%; min-height: 3rem; margin: 0 0 .75rem; padding: .6875rem 1rem; border: 0; border-radius: 1.5rem; background: #ff8800; color: #011422; font: inherit; font-weight: 600; text-align: center; text-decoration: none; touch-action: manipulation; }
.quiet { background: #34434e; color: #fff; }
.list { grid-template-columns: 1fr auto; align-items: center; padding: .75rem 1rem; border-radius: .75rem; background: #152836; }
.list div { min-width: 0; }
.list small { display: block; overflow: hidden; color: #c3ccd3; text-overflow: ellipsis; white-space: nowrap; }
.list button { width: auto; margin: 0; }
.error { margin: 0 0 1rem; padding: .75rem 1rem; border-radius: .75rem; background: #5c1f1f; color: #fff; }
:focus-visible { outline: 3px solid #fff; outline-offset: 2px; }"""

    private const val CHANNELS_STYLE = """.channels { padding: 0 0 2rem; }
.channels header { display: flex; align-items: center; justify-content: space-between; gap: 1rem; min-height: 4rem; padding: .75rem 1.25rem 0; }
.channels header div { min-width: 0; }
.channels h1 { margin: 0; }
#now { margin: 0; overflow: hidden; color: #ffa640; font-size: .9375rem; text-overflow: ellipsis; white-space: nowrap; }
.channels nav { display: flex; flex: none; gap: .5rem; }
.channels nav a { padding: .5rem 1rem; border-radius: 1.25rem; background: #34434e; color: #fff; font-size: .9375rem; font-weight: 600; text-decoration: none; }
#filters { position: sticky; top: 0; z-index: 1; grid-template-columns: minmax(0, 1fr); gap: .75rem; margin: 0; padding: .75rem 0; background: #011422; }
#search { width: auto; min-width: 0; margin: 0 1.25rem; }
#groups { display: flex; gap: .5rem; overflow-x: auto; padding: 0 1.25rem; scrollbar-width: none; }
#groups::-webkit-scrollbar { display: none; }
#groups:empty { display: none; }
#groups button { flex: none; width: auto; min-height: 2.5rem; margin: 0; padding: .375rem 1rem; background: #152836; color: #fff; font-weight: 400; white-space: nowrap; }
#groups [aria-pressed=true] { background: #fff; color: #011422; font-weight: 600; }
.channels main { padding: 0 .75rem; }
#channels { margin: 0; padding: 0; list-style: none; }
#channels button { display: grid; grid-template-columns: calc(var(--digits) * .6rem) 3.5rem 1fr; gap: .75rem; align-items: center; min-height: 4rem; margin: 0; padding: .5rem .75rem; border-radius: .75rem; background: none; color: #fff; font-weight: 400; text-align: left; }
#channels button:active { background: #152836; }
#channels [aria-current] { background: #152836; box-shadow: inset 4px 0 #ff8800; }
#channels [aria-current] .name { color: #ffa640; }
.number { color: #a4b2bd; font-size: .875rem; font-variant-numeric: tabular-nums; text-align: right; }
.logo { display: grid; place-items: center; height: 2.5rem; overflow: hidden; border-radius: .5rem; background: #1d3342; color: #a4b2bd; font-weight: 600; }
.logo img { display: block; max-width: 100%; max-height: 2.5rem; }
.text { min-width: 0; }
.name, .program { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.name { font-weight: 600; }
.program { color: #c3ccd3; font-size: .9375rem; }
progress { display: block; width: 6rem; height: 4px; margin-top: .25rem; border: 0; border-radius: 2px; overflow: hidden; background: #34434e; appearance: none; }
progress::-webkit-progress-bar { background: #34434e; }
progress::-webkit-progress-value { background: #ff8800; }
progress::-moz-progress-bar { background: #ff8800; }
#message { margin: 2rem 1rem; color: #c3ccd3; text-align: center; }
#message:empty { display: none; }
#problem { position: fixed; right: 1rem; bottom: 1rem; left: 1rem; z-index: 2; max-width: 30rem; margin: 0 auto; box-shadow: 0 4px 16px #0008; }"""
}
