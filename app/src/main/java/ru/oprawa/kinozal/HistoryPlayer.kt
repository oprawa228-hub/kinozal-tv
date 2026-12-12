package ru.oprawa.kinozal

import org.json.JSONObject
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.IOException

// TV browse and player metadata are separate API surfaces. Some current TV player
// versions return a reload screen even for playable videos, without a watch-time URL.
internal const val HISTORY_TV_VERSION = "5.20260901"
internal const val HISTORY_TV_AGENT = "Mozilla/5.0 (DirectFB; Linux x86_64) Cobalt/4.13031-qa (unlike Gecko) Starboard/1"
internal val tvVersionPattern = Regex("""(?:7\.[0-9]{8}\.[0-9]{2}\.[0-9]{2}|5\.20260901)""")
internal val webVersionPattern = Regex("""2\.[0-9]{8}\.[0-9]{2}\.[0-9]{2}""")
private val webVersion = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"(2\.[0-9]{8}\.[0-9]{2}\.[0-9]{2})"""")
private val webStamp = Regex(""""STS"\s*:\s*([0-9]{4,6})\b""")
private val tvVersion = Regex(""""INNERTUBE_CLIENT_VERSION"\s*:\s*"(7\.[0-9]{8}\.[0-9]{2}\.[0-9]{2})"""")
private val tvScript = Regex(""""jsUrl"\s*:\s*"(/s/player/[a-zA-Z0-9_-]+/[a-zA-Z0-9_.-]+/[a-zA-Z0-9_-]+\.js)"""")
private val timestamp = Regex("""\bsignatureTimestamp\s*[:=]\s*([0-9]{4,6})\b""")

internal class TvPlaybackConfig(val version: String = TV_VERSION, val timestamp: Int? = null) {
    val web = webVersionPattern.matches(version)
    init { require(web || tvVersionPattern.matches(version)) }
}

// The public player configuration is read as text only. It never receives OAuth or channel data.
internal fun playbackConfig(page: String, load: (String) -> String): TvPlaybackConfig {
    val version = tvVersion.find(page)?.groupValues?.get(1) ?: TV_VERSION
    val path = tvScript.find(page)?.groupValues?.get(1)?.takeUnless { ".." in it }
    val stamp = if(path != null) {
        try { timestamp.find(load("https://www.youtube.com$path"))?.groupValues?.get(1)?.toIntOrNull() }
        catch(_: IOException) { null }
    } else null
    return TvPlaybackConfig(version,stamp)
}

internal fun webPlaybackConfig(html: String): TvPlaybackConfig {
    val version = webVersion.find(html)?.groupValues?.get(1) ?: WEB_VERSION
    val time = webStamp.find(html)?.groupValues?.get(1)?.toIntOrNull()
    return TvPlaybackConfig(version,time)
}

// The alternate interface must independently identify the same active YouTube channel.
// Display names and the existence of an OAuth session are insufficient.
internal suspend fun sameHistoryChannel(page: String?, tv: DetailsRequest, web: DetailsRequest): Boolean = coroutineScope {
    suspend fun identify(send: DetailsRequest, alternative: Boolean): AccountProfile? {
        val listed = try {
            val body = if(alternative) webAccountListBody() else accountListBody()
            parseAccountProfiles(send("account/accounts_list",body)).singleOrNull { it.selected }
        } catch(_: IOException) { null }
        if(listed != null && (listed.pageId != null || listed.identity.handle.isNotEmpty())) return listed
        if(page != null) return null
        return try {
            parseAccountIdentity(send("account/account_menu",JSONObject()))?.let { AccountProfile(it,null,true) }
        } catch(_: IOException) { null }
    }
    val first = async { identify(tv,false) }
    val second = async { identify(web,true) }
    val current = first.await() ?: return@coroutineScope false
    val other = second.await() ?: return@coroutineScope false
    if(page != null && current.pageId != page) return@coroutineScope false
    listOf(other).confirmsProfile(current)
}

internal suspend fun historyMetadata(
    primary: suspend () -> JSONObject,
    sameChannel: suspend () -> Boolean,
    alternate: suspend () -> JSONObject
): JSONObject {
    try {
        return primary()
    } catch(issue: HistoryIssue) {
        if(issue.state != HistoryState.PLAYER && issue.state != HistoryState.UNAVAILABLE) throw issue
        if(!sameChannel()) throw HistoryIssue(HistoryState.MISMATCH)
        return alternate()
    }
}

internal fun visitorForTv(response: JSONObject): String? =
    (response.optJSONObject("responseContext")?.opt("visitorData") as? String)
        ?.takeIf { it.length in 1..2048 && it.all { c -> c.isLetterOrDigit() && c.code < 128 || c in "-_+/=%." } }

internal fun historyBody(id: String, cpn: String, client: TvPlaybackConfig, visitor: String?): JSONObject {
    require(Resource(Kind.VIDEO,id).valid && Regex("[a-zA-Z0-9_-]{16}").matches(cpn))
    val body = accountBody(JSONObject().put("videoId",id).put("cpn",cpn),client.web)
    val tv = body.getJSONObject("context").getJSONObject("client").put("clientVersion",client.version)
    if(client.version == HISTORY_TV_VERSION) tv.put("userAgent",HISTORY_TV_AGENT)
    if(visitor != null && !client.web) tv.put("visitorData",visitor)
    val context = JSONObject().put("html5Preference","HTML5_PREF_WANTS")
    client.timestamp?.let { context.put("signatureTimestamp",it) }
    val playback = JSONObject().put("contentPlaybackContext",context)
    if(!client.web) playback.put("devicePlaybackCapabilities",JSONObject().put("supportXhr",false))
    return body.put("playbackContext",playback)
}

internal fun readHistoryPlayer(raw: String, id: String): JSONObject {
    val http = raw.take(3).toIntOrNull()
    if(http == 401 || http == 403) throw HistoryIssue(HistoryState.ACCOUNT)
    if(http != 200) throw IOException()
    val data = JSONObject(raw.substring(3))
    if(data.optJSONObject("responseContext")?.optJSONObject("mainAppWebResponseContext")?.optBoolean("loggedOut") == true ||
        data.optJSONObject("playabilityStatus")?.optString("status") == "LOGIN_REQUIRED")
        throw HistoryIssue(HistoryState.ACCOUNT)
    if(data.optJSONObject("playabilityStatus")?.optString("status","OK")?.let { it != "OK" } == true)
        throw HistoryIssue(HistoryState.PLAYER)
    return trackingData(data,id) ?: throw HistoryIssue(HistoryState.UNAVAILABLE)
}
