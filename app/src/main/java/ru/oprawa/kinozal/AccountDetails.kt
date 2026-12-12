package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Locale

internal data class AccountIdentity(val name: String, val handle: String, val avatar: String) {
    override fun toString() = "AccountIdentity(<redacted>)"
}

internal data class AccountProfile(val identity: AccountIdentity, val pageId: String?, val selected: Boolean) {
    override fun toString() = "AccountProfile(<redacted>)"
}

internal fun accountListBody(): JSONObject = JSONObject().put("accountReadMask", JSONObject()
    .put("returnOwner", true).put("returnBrandAccounts", true).put("returnPersonaAccounts", false))

internal fun webAccountListBody(): JSONObject = JSONObject()
    .put("requestType", "ACCOUNTS_LIST_REQUEST_TYPE_CHANNEL_SWITCHER")
    .put("callCircumstance", "SWITCHING_USERS_FULL")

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
    if (has("error") || optJSONObject("responseContext")?.optJSONObject("mainAppWebResponseContext")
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
                    if (key == "responseContext" || key == "trackingParams" || key == "serviceEndpoint" ||
                        key == "adSlotRenderer" || key == "promotedVideoRenderer") continue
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

internal fun validAccountPageId(value: String): Boolean =
    value.length in 1..32 && value.first() != '0' && value.all { it in '0'..'9' }

// The switcher supplies an opaque decimal Page ID, which can exceed Long.MAX_VALUE.
// Neither the channel's UC identifier nor any other token represents a Page ID.
private fun JSONObject.profileRow(): AccountProfile? {
    if (opt("hasChannel") == false) return null
    val identity = identityFields() ?: return null
    val service = optJSONObject("serviceEndpoint")
    if (has("serviceEndpoint") && service == null) return null
    val endpoint = service?.optJSONObject("selectActiveIdentityEndpoint")
    if (service != null && endpoint == null) return null
    val tokens = endpoint?.optJSONArray("supportedTokens")
    if (endpoint?.has("supportedTokens") == true && tokens == null) return null
    var pageId: String? = null
    if (tokens != null) {
        if (tokens.length() > 64) return null
        for (i in 0 until tokens.length()) {
            val token = tokens.optJSONObject(i) ?: return null
            if (!token.has("pageIdToken")) continue
            val id = token.optJSONObject("pageIdToken")?.opt("pageId") as? String ?: return null
            if (!validAccountPageId(id) || pageId != null && id != pageId) return null
            pageId = id
        }
    }
    if (pageId == null && (opt("isBrandAccount") == true || opt("isOwner") == false)) return null
    if (pageId != null && opt("isOwner") == true) return null
    return AccountProfile(identity, pageId, opt("isSelected") == true)
}

internal fun parseAccountProfiles(response: JSONObject): List<AccountProfile> {
    val rows = mutableListOf<AccountProfile>()
    var explicitOwner: AccountProfile? = null
    var withoutPageId = 0
    var invalid = false
    // Both TV contents and WEB menu actions wrap channels in accountItem rows.
    // Read only the offered pageIdToken. Do not execute the service endpoint.
    response.forEachDetail { kind, node ->
        if (kind != "accountItem" && kind != "accountItemRenderer") return@forEachDetail false
        val row = node.profileRow()
        if (row == null) {
            if (node.opt("isSelected") == true) invalid = true
        } else if (rows.size >= 128) {
            invalid = true
        } else {
            if (row.pageId == null) {
                withoutPageId++
                if (node.opt("isOwner") == true) {
                    if (explicitOwner != null) invalid = true
                    explicitOwner = row
                }
            }
            rows.add(row)
        }
        true
    }
    if (invalid || rows.count { it.selected } > 1) return emptyList()
    val candidates = rows.filter { row ->
        row.pageId != null || (withoutPageId == 1 || row === explicitOwner) &&
            (row.selected || row.identity.handle.isNotBlank())
    }
    if (rows.any { it.selected } && candidates.none { it.selected }) return emptyList()
    if (candidates.distinctBy { it.pageId }.size != candidates.size) return emptyList()
    return candidates
}

// Verify the service's response to a new request before changing any stored preference.
// The owner has no delegated Page ID, so a matching, non-empty channel handle is essential.
internal fun List<AccountProfile>.confirmsProfile(target: AccountProfile): Boolean {
    val active = singleOrNull { it.selected } ?: return false
    if (active.pageId != target.pageId || count { it.pageId == target.pageId } != 1) return false
    val actual = active.identity.handle
    val expected = target.identity.handle
    if (target.pageId == null) return expected.isNotBlank() && actual.equals(expected, ignoreCase = true)
    if (!validAccountPageId(target.pageId)) return false
    return actual.isBlank() || expected.isBlank() || actual.equals(expected, ignoreCase = true)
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

private fun JSONObject.historyCommand(): JSONObject? {
    val command = optJSONObject("navigationEndpoint") ?: optJSONObject("onSelectCommand") ?: optJSONObject("endpoint")
        ?: optJSONObject("onTap") ?: optJSONObject("rendererContext")?.optJSONObject("commandContext")?.optJSONObject("onTap")
    return command?.optJSONObject("innertubeCommand") ?: command
}

private fun JSONObject.historyQuery(): String {
    return historyCommand()?.optJSONObject("searchEndpoint").textAt("query")
        .ifEmpty { textAt("query") }.ifEmpty { textAt("searchQuery") }.ifEmpty { textAt("suggestion") }
}

internal fun parseAccountSearches(response: JSONObject): List<String> {
    val entries = linkedMapOf<String, String>()
    response.forEachDetail { kind, node ->
        // Never infer a query from a watched video's title, ordinary autocomplete or related searches.
        val personal = when (kind) {
            "historySuggestionRenderer", "searchHistoryItemRenderer", "searchHistoryEntryRenderer",
            "searchHistoryItemViewModel", "historySuggestionViewModel" -> true
            "searchSuggestionRenderer", "searchSuggestionViewModel" ->
                node.opt("fromHistory") == true || node.opt("isHistory") == true ||
                    node.optJSONObject("icon").textAt("iconType") in setOf("HISTORY", "SEARCH_HISTORY")
            else -> return@forEachDetail false
        }
        if (personal && node.opt("fromHistory") != false && node.opt("isHistory") != false && entries.size < 30) {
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
        val label = when (kind) {
            "tabRenderer", "tvTabRenderer", "expandableTabRenderer" -> node.textAt("title")
            "chipCloudChipRenderer", "chipViewModel" -> node.textAt("text").ifEmpty { node.textAt("label") }
            else -> return@forEachDetail false
        }
        if (params != null || node.optBoolean("selected") || node.optBoolean("isSelected")) return@forEachDetail true
        if (label.lowercase(Locale.ROOT) !in setOf("search history", "история поиска", "история запросов",
                "recent searches", "недавние запросы")) return@forEachDetail false
        val endpoint = node.historyCommand()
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

// A signed-out response from a single surface (especially WEB) does not
// invalidate the TV session. Let token failures and cancellation propagate.
private suspend fun DetailsRequest.optionalDetail(path: String, body: JSONObject): JSONObject? {
    val result = try { read(path, body) }
    catch (_: AccountSignInRequired) { null }
    catch (_: JSONException) { null }
    currentCoroutineContext().ensureActive()
    return result
}

internal suspend fun loadAccountIdentity(tv: DetailsRequest): AccountIdentity? {
    tv.optionalDetail("account/account_menu", JSONObject())?.let(::parseAccountIdentity)?.let { return it }
    return tv.optionalDetail("account/accounts_list", JSONObject())?.let(::parseAccountIdentity)
}

internal class ChannelDetails(val identity: AccountIdentity?, val profiles: List<AccountProfile>)

internal suspend fun loadChannelDetails(tv: DetailsRequest, web: DetailsRequest): ChannelDetails {
    val path = "account/accounts_list"
    val channels = tv.optionalDetail(path, accountListBody())?.let(::parseAccountProfiles).orEmpty()
    val selected = channels.singleOrNull { it.selected }
    val identity = selected?.identity ?: loadAccountIdentity(tv)
    val primary = ChannelDetails(identity, channels)
    if (channels.size > 1 || identity == null ||
        (selected?.pageId == null && identity.handle.isBlank())) return primary

    // WEB may supply more switch targets, never the active identity. When the
    // TV switcher is unavailable, the TV menu's exact handle is the only anchor.
    val alternate = web.optionalDetail(path, webAccountListBody())?.let(::parseAccountProfiles).orEmpty()
    if (alternate.size <= 1) return primary
    val active = alternate.singleOrNull { it.selected } ?: return primary
    val same = if (selected != null) alternate.confirmsProfile(selected)
        else active.identity.handle.equals(identity.handle, ignoreCase = true)
    if (!same) return primary
    return ChannelDetails(identity, alternate.map { if (it.selected) it.copy(identity = identity) else it })
}

internal suspend fun loadAccountProfiles(tv: DetailsRequest, web: DetailsRequest): List<AccountProfile> =
    loadChannelDetails(tv, web).profiles

internal suspend fun loadAccountSearches(tv: DetailsRequest, web: DetailsRequest): List<String> {
    for (request in listOf(tv, web)) {
        try {
            val body = JSONObject().put("browseId", "FEhistory")
            val page = request.read("browse", body) ?: continue
            parseAccountSearches(page).takeIf { it.isNotEmpty() }?.let { return it }
            val params = page.searchTab() ?: continue
            val tab = request.read("browse", JSONObject().put("browseId", "FEhistory").put("params", params)) ?: continue
            parseAccountSearches(tab).takeIf { it.isNotEmpty() }?.let { return it }
        } catch (_: AccountSignInRequired) {
            // Some TV endpoints reject an otherwise valid login. Retry the same read
            // with the web client. Cancellation and an actual revoked login propagate.
            currentCoroutineContext().ensureActive()
        }
    }
    return emptyList()
}

internal suspend fun <T> readChannelDetails(generation: () -> Long, tv: DetailsRequest, web: DetailsRequest,
                                         read: suspend (DetailsRequest, DetailsRequest) -> T): T {
    val revision = generation()
    fun checkChannel() {
        if (revision != generation()) throw CancellationException()
    }
    fun scope(request: DetailsRequest): DetailsRequest = { path, body ->
        checkChannel()
        request(path, body).also { checkChannel() }
    }
    return withContext(Dispatchers.Default) {
        read(scope(tv), scope(web)).also { checkChannel() }
    }
}

internal suspend fun TvAccount.channelDetails(): ChannelDetails =
    readChannelDetails({ version.value },::readAccount,::readWebAccount,::loadChannelDetails)

internal suspend fun TvAccount.profiles(): List<AccountProfile> =
    readChannelDetails({ version.value },::readAccount,::readWebAccount,::loadAccountProfiles)

internal suspend fun channelSearches(
    generation: () -> Long, tv: DetailsRequest, web: DetailsRequest, sameChannel: suspend () -> Boolean
): List<String> {
    val initial = generation()
    fun checkSession() {
        if (initial != generation()) throw CancellationException()
    }
    var verified = false
    val rows = loadAccountSearches({ path, body ->
        checkSession()
        tv(path, body)
    }, { path, body ->
        checkSession()
        if (!verified) {
            if (!sameChannel()) throw AccountSignInRequired()
            checkSession()
            verified = true
        }
        web(path, body)
    })
    checkSession()
    return rows
}

internal suspend fun TvAccount.recentSearches(): List<String> = withContext(Dispatchers.Default) {
    channelSearches({ version.value }, this@recentSearches::readAccount, this@recentSearches::readWebAccount,
        this@recentSearches::sameWebChannel)
}
