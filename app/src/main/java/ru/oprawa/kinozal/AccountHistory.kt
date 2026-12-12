package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.net.URI

// Only retry a read with no usable tracking data. No write can occur before metadata
// selection has finished. In particular, do not retry an account rejection as a guest.
internal suspend fun tvHistoryMetadata(
    current: TvPlaybackConfig, load: suspend (TvPlaybackConfig) -> JSONObject
): JSONObject {
    val compatible = TvPlaybackConfig(HISTORY_TV_VERSION,current.timestamp)
    return try { load(compatible) }
    catch (e: HistoryIssue) {
        if (e.state !in setOf(HistoryState.PLAYER,HistoryState.UNAVAILABLE) ||
            current.version == compatible.version) throw e
        currentCoroutineContext().ensureActive()
        load(current)
    }
}

private fun String.fields() = URI(this).rawQuery.split('&').associate {
    it.substringBefore('=') to it.substringAfter('=',"")
}

// Treat the watch-time descriptor of the *authenticated* player as authoritative.
// Bind both writes to one response. Never combine unrelated playback and timing URLs.
internal fun pairedTracking(data: JSONObject, videoId: String, allowLive: Boolean): JSONObject {
    val timing = data.optJSONObject("videostatsWatchtimeUrl")?.optString("baseUrl").orEmpty()
    val record = data.optJSONObject("videostatsPlaybackUrl")?.optString("baseUrl").orEmpty()
    val source = if(allowLive && timing.isBlank()) record else timing
    val isStart = allowLive && timing.isBlank()
    val params = trackingFields(source,videoId,isStart)
    val session = listOf("ei","vm","of").joinToString("&") { name ->
        val value = params[name]?.takeIf { it.isNotBlank() } ?: throw HistoryIssue(HistoryState.UNAVAILABLE)
        "$name=$value"
    }
    fun address(path: String) = JSONObject().put("baseUrl",
        "https://www.youtube.com/api/stats/$path?ns=yt&docid=$videoId&$session")
    return JSONObject().put("videostatsPlaybackUrl",address("playback"))
        .put("videostatsWatchtimeUrl",address("watchtime"))
}

// Keep just the session keys and Media3 samples. A viewer leaving an unfinished
// film ends the *session*, not the film. Do not mark the entire film as watched.
internal fun watchRecord(target: String): String {
    require(isHistoryTarget(target))
    val q = target.fields()
    val completed = q["final"] == "1" && q["len"] != null && q["len"] == q["et"]
    val fields = listOf("ns","ver","docid","len","cpn","ei","vm","of","st","et","cmt") +
        if(completed) listOf("final") else emptyList()
    require(listOf("docid","cpn","ei","vm","of").all { !q[it].isNullOrBlank() })
    return target.substringBefore('?') + "?" + fields.filter { it in q }.joinToString("&") { "$it=${q[it]}" }
}

// A success from the stats endpoint is not proof of a server-side entry.
// Keep the first successful feed if the bounded, read-only second fetch fails.
internal suspend fun observedHistory(
    video: String?, wait: suspend () -> Unit = { delay(1200) }, load: suspend () -> AccountPage
): AccountPage {
    val first = load()
    if(video == null || historyResult(first.items,video) == HistoryState.LISTED) return first
    wait()
    currentCoroutineContext().ensureActive()
    return try { load() }
    catch(e: CancellationException) { throw e }
    catch(_: Exception) { first }
}
