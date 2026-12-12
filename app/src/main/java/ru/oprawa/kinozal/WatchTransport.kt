package ru.oprawa.kinozal

import org.json.JSONObject
import java.net.URI
import java.security.SecureRandom
import java.util.Locale
import java.io.IOException

internal enum class HistoryState(val label: String) {
    READY("После начала воспроизведения Кинозал отправит просмотр и позицию в YouTube."),
    SENDING("Отправляем данные о просмотре…"),
    RECEIVED("YouTube принял запрос. Проверьте историю в том же канале на телефоне."),
    UNAVAILABLE("YouTube не дал данные для записи. Просмотр мог не сохраниться."),
    FAILED("Не удалось отправить последний запрос. Проверьте подключение и активный канал.")
}

private val statKeys = setOf("cpn","st","et","cmt","final","rt","rtn","ver","c","cver","cbrver")
private val paramName = Regex("[A-Za-z0-9._-]{1,80}")
private val noncePattern = Regex("[a-zA-Z0-9_-]{16}")
private const val playbackPath = "/api/stats/playback"
private const val progressPath = "/api/stats/watchtime"
private const val service = "https://www.youtube.com"

internal fun isHistoryTarget(target: String): Boolean {
    if(target.length > 16384) return false
    val uri = runCatching { URI(target) }.getOrNull() ?: return false
    return uri.scheme == "https" && uri.rawAuthority == "www.youtube.com" && uri.rawFragment == null &&
        uri.rawPath in setOf(playbackPath,progressPath) && !uri.rawQuery.isNullOrBlank()
}

private fun nonce(): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    val rng = SecureRandom()
    return buildString { repeat(16) { append(alphabet[rng.nextInt(64)]) } }
}

// Keep YouTube's opaque parameters intact. Never use a server-supplied host/path for an
// authenticated request. A seek reports only a real position, never a traversed interval.
internal fun historyTarget(raw: String, id: String, cpn: String, event: WatchEvent): String {
    require(Resource(Kind.VIDEO,id).valid && noncePattern.matches(cpn) && raw.length in 1..16000)
    require(event.first || !event.live && event.positionMs > 0)
    val uri = runCatching { URI(raw) }.getOrNull() ?: throw IOException()
    val path = if(event.first) playbackPath else progressPath
    require(uri.scheme == "https" && uri.rawAuthority in setOf("s.youtube.com","www.youtube.com") &&
            uri.rawPath == path && uri.rawFragment == null)
    val fields = linkedMapOf<String,String>()
    for(pair in requireNotNull(uri.rawQuery).split('&').filter(String::isNotEmpty)) {
        val name = pair.substringBefore('=')
        require(paramName.matches(name) && name !in fields && name.lowercase(Locale.ROOT) !in
            setOf("auth","access_token","oauth_token","key","authorization","pageid","cookie","redirect_uri"))
        if(name !in statKeys) fields[name] = pair.substringAfter('=',"")
    }
    require(fields["docid"] == id && fields["ns"] == "yt")
    fields["cpn"] = cpn
    fields["ver"] = "2"
    fields["c"] = "tvhtml5"
    fields["cver"] = TV_VERSION
    fields["cbrver"] = TV_VERSION
    if(event.first) {
        fields["rt"] = "0"
        fields["rtn"] = "0"
    } else {
        val time = String.format(Locale.ROOT,"%.3f",event.positionMs/1000.0)
        for(field in listOf("st","et","cmt")) fields[field] = time
        if(event.final) fields["final"] = "1"
    }
    return (service + path + "?" + fields.entries.joinToString("&") { it.key + "=" + it.value })
        .also { require(isHistoryTarget(it)) }
}

internal fun historyAccepted(status: Int) = status in 200..299

internal fun trackingData(response: JSONObject, videoId: String): JSONObject? {
    if(response.optJSONObject("playabilityStatus")?.optString("status","OK")?.let { it != "OK" } == true) return null
    if(response.optJSONObject("responseContext")?.optJSONObject("mainAppWebResponseContext")?.optBoolean("loggedOut") == true)
        return null
    if(response.optJSONObject("videoDetails")?.optString("videoId") != videoId) return null
    return response.optJSONObject("playbackTracking")?.takeIf {
        !it.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl").isNullOrEmpty()
    }
}

internal class HistorySender(
    private val id: String,
    private val read: suspend () -> JSONObject?,
    private val send: suspend (String) -> Unit
) {
    private val cpn = nonce()
    private var data: JSONObject? = null
    private var started = false

    suspend fun report(event: WatchEvent) {
        if(event.first) {
            check(!started)
            started = true
            val result = checkNotNull(read())
            val base = result.getJSONObject("videostatsPlaybackUrl").getString("baseUrl")
            send(historyTarget(base,id,cpn,event))
            if(!event.live) data = result
        } else {
            val base = checkNotNull(data).getJSONObject("videostatsWatchtimeUrl").getString("baseUrl")
            send(historyTarget(base,id,cpn,event))
        }
    }
}
