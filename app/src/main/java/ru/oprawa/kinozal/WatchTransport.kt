package ru.oprawa.kinozal

import org.json.JSONObject
import java.net.URI
import java.security.SecureRandom
import java.util.Locale
import java.io.IOException

internal enum class HistoryState(val label: String) {
    READY("После начала воспроизведения OprawaTube отправит просмотр и позицию в YouTube."),
    SENDING("Отправляем данные о просмотре…"),
    RECEIVED("Запрос отправлен. Подтверждения из истории YouTube пока нет."),
    CHECKING("Проверяем, появился ли ролик в истории активного канала…"),
    LISTED("Последний ролик виден в истории YouTube этого канала."),
    ABSENT("Ролика пока нет среди последних просмотров YouTube. Сверьте канал и проверьте, включена ли история в YouTube."),
    UNREADABLE("Запрос отправлен. Проверить список просмотров YouTube не удалось."),
    ACCOUNT("YouTube не подтвердил канал. Проверьте аккаунт и при необходимости войдите снова."),
    MISMATCH("Не удалось сверить активный канал для записи. Откройте настройки аккаунта и проверьте канал."),
    PLAYER("YouTube не вернул данные воспроизведения для истории. Ролик можно смотреть."),
    UNAVAILABLE("Сервис не предоставил данные для записи просмотра."),
    DENIED("YouTube отклонил отправку. Проверьте выбранный канал и настройки истории YouTube."),
    FAILED("Сбой соединения с YouTube. Проверьте сеть и повторите просмотр.")
}

internal class HistoryIssue(val state: HistoryState) : IOException()

internal fun historyResult(items: List<Film>, id: String): HistoryState =
    if(items.any { it.kind == Kind.VIDEO && it.youtube && it.id == id })
        HistoryState.LISTED else HistoryState.ABSENT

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
private fun seconds(ms: Long) = String.format(Locale.ROOT,"%.3f",ms/1000.0)

internal fun historyTarget(raw: String, id: String, cpn: String, event: WatchEvent, version: String = TV_VERSION): String {
    require(event.startMs in 0..event.positionMs && event.durationMs >= 0)
    require(tvVersionPattern.matches(version) || webVersionPattern.matches(version))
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
    fields["c"] = if(webVersionPattern.matches(version)) "web" else "tvhtml5"
    fields["cver"] = version
    fields["cbrver"] = version
    if(!event.live && event.durationMs > 0) fields["len"] = seconds(event.durationMs)
    if(event.first) {
        if(!event.live) fields["cmt"] = seconds(event.startMs)
        fields["rt"] = "0"
        fields["rtn"] = "0"
    } else {
        fields["st"] = seconds(event.startMs)
        fields["et"] = seconds(event.positionMs)
        fields["cmt"] = seconds(event.positionMs)
        if(event.final) fields["final"] = "1"
    }
    return (service + path + "?" + fields.entries.joinToString("&") { it.key + "=" + it.value })
        .also { require(isHistoryTarget(it)) }
}

internal fun historyAccepted(status: Int) = status in 200..299

// Some TV responses put the session parameters only on the watch-time URL. Use only
// these three keys from the same first-party, same-video response. Do not copy its host,
// progress or any arbitrary query argument into the playback request.
internal fun trackingFields(url: String, id: String, start: Boolean = false): Map<String,String> {
    val parsed = runCatching { URI(url) }.getOrNull() ?: return emptyMap()
    val requiredPath = if(start) playbackPath else progressPath
    if(url.length > 16000 || parsed.scheme != "https" || parsed.rawPath != requiredPath ||
        parsed.rawAuthority !in setOf("www.youtube.com","s.youtube.com") || parsed.rawFragment != null)
        return emptyMap()
    val pairs = parsed.rawQuery?.split('&') ?: return emptyMap()
    val fields = pairs.associate { it.substringBefore('=') to it.substringAfter('=',"") }
    if(pairs.size != fields.size || fields["ns"] != "yt" || fields["docid"] != id) return emptyMap()
    val keys = listOf("ei","vm","of")
    if(keys.any { fields[it].isNullOrBlank() }) return emptyMap()
    return fields.filterKeys { it in keys }
}

internal fun trackingData(response: JSONObject, videoId: String): JSONObject? {
    if(response.optJSONObject("playabilityStatus")?.optString("status","OK")?.let { it != "OK" } == true) return null
    if(response.optJSONObject("responseContext")?.optJSONObject("mainAppWebResponseContext")?.optBoolean("loggedOut") == true)
        return null
    if(response.optJSONObject("videoDetails")?.optString("videoId") != videoId) return null
    val data = response.optJSONObject("playbackTracking") ?: return null
    val playback = data.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl").orEmpty()
    val watchtime = data.optJSONObject("videostatsWatchtimeUrl")?.optString("baseUrl").orEmpty()
    val required = trackingFields(watchtime,videoId)
    if(required.isEmpty()) return data.takeIf { playback.isNotEmpty() }
    val raw = playback.ifEmpty { "$service$playbackPath?ns=yt&docid=$videoId" }
    val supplied = raw.substringAfter('?', "").split('&').map { it.substringBefore('=') }
    val url = buildString {
        append(raw)
        for((key,value) in required) if(key !in supplied) append("&$key=$value")
    }
    return JSONObject().put("videostatsPlaybackUrl",JSONObject().put("baseUrl",url))
        .put("videostatsWatchtimeUrl",JSONObject().put("baseUrl",watchtime))
}

internal class HistorySender(
    private val id: String,
    private val read: suspend (String) -> JSONObject?,
    private val send: suspend (String) -> Unit,
    private val version: () -> String = { TV_VERSION }
) {
    private val cpn = nonce()
    private var data: JSONObject? = null
    private var started = false

    suspend fun report(event: WatchEvent) {
        if(event.first) {
            check(!started)
            started = true
            val result = read(cpn) ?: throw HistoryIssue(HistoryState.UNAVAILABLE)
            val base = result.getJSONObject("videostatsPlaybackUrl").getString("baseUrl")
            send(historyTarget(base,id,cpn,event,version()))
            if(!event.live) data = result
        } else {
            val base = checkNotNull(data).getJSONObject("videostatsWatchtimeUrl").getString("baseUrl")
            send(historyTarget(base,id,cpn,event,version()))
        }
    }
}
