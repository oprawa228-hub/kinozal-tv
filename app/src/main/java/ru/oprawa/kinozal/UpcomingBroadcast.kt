package ru.oprawa.kinozal

import org.json.JSONException
import org.json.JSONObject
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.IOException
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

internal class UpcomingLive(val at: Long, val card: Film? = null) : IOException()

internal fun StreamType?.isReplay() =
    this == StreamType.POST_LIVE_STREAM || this == StreamType.POST_LIVE_AUDIO_STREAM

// YouTube sends whole Unix seconds here, never a playback offset or milliseconds.
internal fun scheduledMillis(value: Any?): Long {
    val seconds = value?.toString()?.toLongOrNull() ?: return 0L
    return if (seconds in 1_104_537_600L..4_102_444_800L) seconds * 1000 else 0L
}

internal class CardBroadcast(val scheduledAt: Long, val replay: Boolean) {
    val upcoming get() = scheduledAt > 0
}

internal fun JSONObject.cardBroadcast(upcomingOverlay: Boolean, metadata: JSONObject? = null): CardBroadcast? {
    val event = optJSONObject("upcomingEventData") ?: metadata?.optJSONObject("upcomingEventData")
    val start = scheduledMillis(event?.opt("startTime"))
    if (start == 0L && (has("upcomingEventData") || metadata?.has("upcomingEventData") == true ||
        opt("isUpcoming") == true || upcomingOverlay)) return null
    val replay = opt("isPostLiveDvr") == true ||
        opt("isLiveContent") == true && opt("isLive") == false && optLong("lengthSeconds") > 0
    if (start > 0 && (replay || opt("isLive") == true || opt("isUpcoming") == false)) return null
    return CardBroadcast(start, replay)
}

private fun JSONObject?.timestamp(key: String): Long {
    val value = this?.opt(key) as? String ?: return 0L
    return try { scheduledMillis(OffsetDateTime.parse(value).toEpochSecond()) }
    catch (_: DateTimeParseException) { 0L }
}

// The extractor reads /player synchronously, then discards the offline slate when
// reporting an unavailable video. Keep just the matching broadcast facts for this
// fetch. Never cache signed URLs, responses or state between player and search.
internal class TubeBroadcast(private val id: String) {
    var replay = false
        private set
    internal var endedOffline = false
        private set
    private var onAir = false

    fun inspect(body: String, request: ByteArray?) {
        if ("\"LIVE_STREAM_OFFLINE\"" !in body && "\"liveBroadcastDetails\"" !in body &&
            "\"isPostLiveDvr\"" !in body && "\"isLive\"" !in body) return
        val response = try { JSONObject(body) } catch (_: JSONException) { return }
        val details = response.optJSONObject("videoDetails")
        val responseId = details?.opt("videoId")
        if (responseId != null && responseId != id) return
        if (responseId == null) {
            if (request == null || request.size !in 2..524288) return
            val sent = try { JSONObject(request.toString(Charsets.UTF_8)) } catch (_: JSONException) { return }
            if (sent.opt("videoId") != id) return
        }
        val status = response.optJSONObject("playabilityStatus")
        val broadcast = response.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")
            ?.optJSONObject("liveBroadcastDetails")
        if (details?.opt("isLive") == true || broadcast?.opt("isLiveNow") == true) {
            onAir = true
            replay = false
            endedOffline = false
            return
        }
        if (onAir) return
        val end = broadcast.timestamp("endTimestamp")
        val ended = end in 1..System.currentTimeMillis() && end >= broadcast.timestamp("startTimestamp")
        if (details?.opt("isPostLiveDvr") == true || ended) {
            replay = true
            endedOffline = status?.opt("status") == "LIVE_STREAM_OFFLINE"
            return
        }
        if (status?.opt("status") != "LIVE_STREAM_OFFLINE" || replay) return
        val slate = status.optJSONObject("liveStreamability")?.optJSONObject("liveStreamabilityRenderer")
            ?.optJSONObject("offlineSlate")?.optJSONObject("liveStreamOfflineSlateRenderer")
        val scheduled = scheduledMillis(slate?.opt("scheduledStartTime"))
        val upcoming = details?.opt("isUpcoming") == true
        // Offline alone may mean an interrupted stream. A scheduled slate, or the
        // explicit upcoming flag, is required even if a past start timestamp exists.
        if (details?.opt("isUpcoming") == false || !upcoming && scheduled == 0L) return
        val at = if (scheduled > 0L) scheduled else broadcast.timestamp("startTimestamp")
        val channel = (details?.opt("channelId") as? String).orEmpty().takeIf { Resource(Kind.CHANNEL,it).valid }
        val card = if (at == 0L) null else Film(id,
            (details?.opt("title") as? String)?.trim().orEmpty().take(500),
            (details?.opt("author") as? String).orEmpty().take(200), channelId = channel.orEmpty(),
            thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg", scheduledAt = at)
        throw UpcomingLive(at,card)
    }

    fun isRecording(item: Film, type: StreamType) =
        type != StreamType.LIVE_STREAM && type != StreamType.AUDIO_LIVE_STREAM &&
            (replay || type.isReplay() || item.replay || item.live || item.scheduledAt > 0)
}

private val fetchingBroadcast = ThreadLocal<TubeBroadcast>()

internal fun observeTubePlayer(body: String, request: ByteArray?) {
    fetchingBroadcast.get()?.inspect(body, request)
}

internal fun fetchBroadcast(id: String, fetchPage: () -> Unit): TubeBroadcast {
    val info = TubeBroadcast(id)
    fetchingBroadcast.set(info)
    try {
        fetchPage()
        return info
    } catch (e: ContentNotAvailableException) {
        // A 404, a disconnected live stream or an access restriction is not an end signal.
        if (info.endedOffline && e.isGenericUnavailable())
            throw BroadcastEnded(id)
        throw e
    } finally {
        fetchingBroadcast.remove()
    }
}
