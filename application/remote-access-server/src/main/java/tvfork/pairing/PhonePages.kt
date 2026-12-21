// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.pairing

/**
 * Small pages opened on the phone. They don't need the VLC web interface.
 */
internal object PhonePages {

    class ChannelList(val id: String, val name: String, val address: String)

    class ChannelTexts(
        val title: String,
        val name: String,
        val address: String,
        val guide: String,
        val add: String,
        val remove: String,
        val back: String
    )

    fun message(language: String, title: String, links: List<Pair<String, String>> = emptyList()) = page(
        language, title,
        links.joinToString("") { (label, address) -> """<a class="button" href="${escape(address)}">${escape(label)}</a>""" }
    )

    fun channels(language: String, texts: ChannelTexts, lists: List<ChannelList>, error: String?) = page(
        language, texts.title,
        buildString {
            if (error != null) append("""<p class="error" role="alert">${escape(error)}</p>""")
            lists.forEach { list ->
                append("""<form class="list" method="post" action="/iptv/remove">""")
                append("""<input type="hidden" name="id" value="${escape(list.id)}">""")
                append("""<div><b>${escape(list.name)}</b><small>${escape(hideCredentials(list.address))}</small></div>""")
                append("""<button class="quiet">${escape(texts.remove)}</button></form>""")
            }
            append("""<form method="post" action="/iptv/add">""")
            append("""<label>${escape(texts.address)}<input name="url" type="url" inputmode="url" placeholder="https://" autocapitalize="off" autocomplete="off" required></label>""")
            append("""<label>${escape(texts.guide)}<input name="epg" type="url" inputmode="url" placeholder="https://" autocapitalize="off" autocomplete="off"></label>""")
            append("""<label>${escape(texts.name)}<input name="name" autocomplete="off"></label>""")
            append("""<button>${escape(texts.add)}</button></form>""")
            append("""<a class="button quiet" href="/pair/done">${escape(texts.back)}</a>""")
        }
    )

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

    private fun page(language: String, title: String, content: String) = """<!DOCTYPE html>
<html lang="${escape(language)}">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escape(title)}</title>
<style>
:root { color-scheme: dark; }
* { box-sizing: border-box; }
body { margin: 0 auto; max-width: 32rem; padding: 2rem 1.25rem; background: #011422; color: #fff; font: 1.0625rem/1.5 system-ui, sans-serif; }
h1 { margin: 0 0 1.5rem; font-size: 1.5rem; line-height: 1.25; }
form { display: grid; gap: 1rem; margin: 0 0 1rem; }
label { display: grid; gap: .375rem; color: #c3ccd3; }
input { width: 100%; min-height: 3rem; padding: .5rem .875rem; border: 1px solid #5c6d7a; border-radius: .75rem; background: #152836; color: #fff; font: inherit; }
button, .button { display: block; width: 100%; min-height: 3rem; margin: 0 0 .75rem; padding: .6875rem 1rem; border: 0; border-radius: 1.5rem; background: #ff8800; color: #011422; font: inherit; font-weight: 600; text-align: center; text-decoration: none; }
.quiet { background: #34434e; color: #fff; }
.list { grid-template-columns: 1fr auto; align-items: center; padding: .75rem 1rem; border-radius: .75rem; background: #152836; }
.list div { min-width: 0; }
.list small { display: block; overflow: hidden; color: #c3ccd3; text-overflow: ellipsis; white-space: nowrap; }
.list button { width: auto; margin: 0; }
.error { margin: 0 0 1rem; padding: .75rem 1rem; border-radius: .75rem; background: #5c1f1f; }
:focus-visible { outline: 3px solid #fff; outline-offset: 2px; }
</style>
</head>
<body>
<h1>${escape(title)}</h1>
$content
</body>
</html>
"""
}
