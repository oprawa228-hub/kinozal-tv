package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Locale

internal data class AccountIdentity(val name: String, val handle: String, val avatar: String) {
    override fun toString() = "AccountIdentity(<redacted>)"
}

internal typealias DetailsRequest = suspend (String, JSONObject) -> JSONObject

private fun String.visibleText(): String = trim().takeIf { value ->
    value.length <= 512 && value.none { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
}.orEmpty()

private fun JSONObject?.textAt(key: String): String {
    val value = this?.opt(key)
    if (value is String) return value.visibleText()
    val node = value as? JSONObject ?: return ""
    val simple = node.opt("simpleText") as? String ?: node.opt("content") as? String
    if (simple != null) return simple.visibleText()
    val runs = node.optJSONArray("runs") ?: return ""
    if (runs.length() > 64) return ""
    return buildString {
        for (i in 0 until runs.length()) {
            append(runs.optJSONObject(i)?.opt("text") as? String ?: return "")
            if (length > 512) return ""
        }
    }.visibleText()
}

private fun JSONObject.accountPicture(): String {
    val photo = optJSONObject("accountPhoto") ?: optJSONObject("avatar") ?: return ""
    val pictures = photo.optJSONArray("thumbnails") ?: photo.optJSONArray("sources") ?: return ""
    var best = ""
    var width = -1
    for (i in 0 until minOf(pictures.length(), 20)) {
        val picture = pictures.optJSONObject(i) ?: continue
        val raw = picture.opt("url") as? String ?: continue
        if (raw.length !in 1..4096) continue
        val address = if (raw.startsWith("//")) "https:$raw" else raw
        val uri = runCatching { URI(address) }.getOrNull() ?: continue
        val host = uri.host?.lowercase(Locale.ROOT) ?: continue
        if (uri.scheme != "https" || uri.userInfo != null || uri.port !in setOf(-1, 443)) continue
        if (listOf("ggpht.com", "googleusercontent.com", "ytimg.com").none {
                host == it || host.endsWith(".$it")
            }) continue
        val size = picture.optInt("width", 0)
        if (size > width) {
            best = address
            width = size
        }
    }
    return best
}

// Layout wrappers vary between the TV and web clients. Only explicitly named renderers
// may supply personal data. Never retain the response or visit tracking and token fields.
private fun JSONObject.forEachDetail(visitor: (String, JSONObject) -> Boolean) {
    if (optJSONObject("responseContext")?.optJSONObject("mainAppWebResponseContext")
            ?.optBoolean("loggedOut") == true) return
    var remaining = 12000
    fun walk(value: Any?, depth: Int) {
        if (depth > 32 || --remaining < 0) return
        when (value) {
            is JSONArray -> for (i in 0 until value.length()) {
                if (remaining <= 0) break
                walk(value.opt(i), depth + 1)
            }
            is JSONObject -> {
                val keys = value.keys()
                while (remaining > 0 && keys.hasNext()) {
                    val key = keys.next()
                    if (key == "responseContext" || key == "trackingParams" || key == "serviceEndpoint") continue
                    val child = value.opt(key)
                    if (child is JSONObject && visitor(key, child)) continue
                    walk(child, depth + 1)
                }
            }
        }
    }
    walk(this, 0)
}

private fun JSONObject.identityFields(): AccountIdentity? {
    if (optBoolean("isDisabled") || optBoolean("isSignedOut")) return null
    val handle = sequenceOf("channelHandle", "handle", "accountByline").map { textAt(it) }
        .firstOrNull { it.startsWith("@") && it.length in 2..128 && it.drop(1).none { c -> c == '@' || c.isWhitespace() } }
        .orEmpty()
    val name = textAt("accountName").takeUnless { it.contains('@') && !it.startsWith('@') }.orEmpty()
    if (name.isBlank() && handle.isBlank()) return null
    return AccountIdentity(name.ifBlank { handle }, handle, accountPicture())
}

internal fun parseAccountIdentity(response: JSONObject): AccountIdentity? {
    val active = mutableSetOf<AccountIdentity>()
    val selected = mutableSetOf<AccountIdentity>()
    response.forEachDetail { kind, node ->
        when (kind) {
            "activeAccountHeaderRenderer" -> node.identityFields()?.let(active::add)
            "accountItem", "accountItemRenderer" -> {
                if (node.opt("isSelected") == true) node.identityFields()?.let(selected::add)
            }
            else -> return@forEachDetail false
        }
        true
    }
    return (active.ifEmpty { selected }).singleOrNull()
}

private fun JSONObject.historyQuery(): String {
    val endpoint = optJSONObject("navigationEndpoint") ?: optJSONObject("onSelectCommand") ?: optJSONObject("endpoint")
    return endpoint?.optJSONObject("searchEndpoint").textAt("query")
        .ifEmpty { textAt("query") }.ifEmpty { textAt("suggestion") }
}

internal fun parseAccountSearches(response: JSONObject): List<String> {
    val entries = linkedMapOf<String, String>()
    response.forEachDetail { kind, node ->
        // Never infer a query from a watched video's title, ordinary autocomplete or related searches.
        val personal = when (kind) {
            "historySuggestionRenderer", "searchHistoryItemRenderer", "searchHistoryEntryRenderer" -> true
            "searchSuggestionRenderer" -> node.opt("fromHistory") == true || node.opt("isHistory") == true ||
                node.optJSONObject("icon").textAt("iconType") == "HISTORY"
            else -> return@forEachDetail false
        }
        if (personal && entries.size < 30) {
            val text = node.historyQuery()
            if (text.isNotBlank()) entries.putIfAbsent(text.lowercase(Locale.ROOT), text)
        }
        true
    }
    return entries.values.toList()
}

// Use a search-history tab only if the service advertised it on this account's history
// page. Carry across its opaque parameters, never an arbitrary endpoint or URL.
private fun JSONObject.searchTab(): String? {
    var params: String? = null
    forEachDetail { kind, node ->
        if (kind != "tabRenderer" || node.optBoolean("selected")) return@forEachDetail false
        val title = node.textAt("title").lowercase(Locale.ROOT)
        if (title !in setOf("search history", "история поиска", "история запросов")) return@forEachDetail false
        val endpoint = node.optJSONObject("endpoint") ?: node.optJSONObject("navigationEndpoint")
        val browse = endpoint?.optJSONObject("browseEndpoint") ?: return@forEachDetail false
        if (browse.opt("browseId") == "FEhistory") {
            params = (browse.opt("params") as? String)?.takeIf {
                it.length in 1..4096 && it.none { ch -> ch.isWhitespace() || ch.isISOControl() }
            }
        }
        true
    }
    return params
}

private suspend fun DetailsRequest.read(path: String, body: JSONObject): JSONObject? {
    currentCoroutineContext().ensureActive()
    val response = try { invoke(path, body) }
    catch (e: AccountSignInRequired) { throw e }
    catch (_: IOException) { null }
    currentCoroutineContext().ensureActive()
    return response
}

internal suspend fun loadAccountIdentity(tv: DetailsRequest, web: DetailsRequest): AccountIdentity? {
    tv.read("account/account_menu", JSONObject())?.let(::parseAccountIdentity)?.let { return it }
    tv.read("account/accounts_list", JSONObject())?.let(::parseAccountIdentity)?.let { return it }
    return web.read("account/account_menu", JSONObject())?.let(::parseAccountIdentity)
}

internal suspend fun loadAccountSearches(tv: DetailsRequest, web: DetailsRequest): List<String> {
    for (request in listOf(tv, web)) {
        val body = JSONObject().put("browseId", "FEhistory")
        val page = request.read("browse", body) ?: continue
        parseAccountSearches(page).takeIf { it.isNotEmpty() }?.let { return it }
        val params = page.searchTab() ?: continue
        val tab = request.read("browse", JSONObject().put("browseId", "FEhistory").put("params", params)) ?: continue
        parseAccountSearches(tab).takeIf { it.isNotEmpty() }?.let { return it }
    }
    return emptyList()
}

internal suspend fun TvAccount.identity(): AccountIdentity? = withContext(Dispatchers.Default) {
    loadAccountIdentity(this@identity::readAccount, this@identity::readWebAccount)
}

internal suspend fun TvAccount.recentSearches(): List<String> = withContext(Dispatchers.Default) {
    loadAccountSearches(this@recentSearches::readAccount, this@recentSearches::readWebAccount)
}
