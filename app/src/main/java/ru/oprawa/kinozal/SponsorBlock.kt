package ru.oprawa.kinozal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.roundToLong

enum class SkipMode { AUTO, ASK, OFF }

data class Segment(val start: Long, val end: Long, val duration: Long = 0)

fun normalize(raw: List<Segment>, duration: Long): List<Segment> {
    if (duration <= 0) return emptyList()
    val result = mutableListOf<Segment>()
    raw.filter {
        it.start >= 0 && it.start < it.end && it.end <= duration &&
            (it.duration == 0L || it.duration > 0 && abs(it.duration - duration) <= 1000)
    }.sortedBy { it.start }.forEach { item ->
        val prev = result.lastOrNull()
        if (prev != null && item.start <= prev.end) {
            result[result.lastIndex] = Segment(prev.start, maxOf(prev.end, item.end))
        } else result.add(Segment(item.start, item.end))
    }
    return result
}

/** A session owns all in-flight seeks and decisions for just one playback. */
class SkipSession(private val live: Boolean, private val mode: SkipMode) {
    private val seen = mutableSetOf<Segment>()
    private var pending: Segment? = null
    private var seekFrom = 0L
    private var expires = 0L
    var offer: Segment? = null
        private set
    var skipped: Segment? = null
        private set

    fun enter(position: Long, markers: List<Segment>, now: Long, seekable: Boolean): Long? {
        if (live || !seekable || mode == SkipMode.OFF || pending != null) return null
        val item = markers.firstOrNull { position in it.start until it.end }
        if (offer != item) offer = null
        if (item == null || !seen.add(item)) return null
        skipped = null
        offer = item
        return if (mode == SkipMode.AUTO) accept(position, now) else null
    }

    fun accept(position: Long, now: Long): Long? {
        val item = offer ?: return null
        offer = null
        if (position !in item.start until item.end) return null
        pending = item
        seekFrom = position
        expires = now + 8000
        return item.end
    }

    // The full interval still determines Undo. Only its unwatched part was bypassed.
    fun noticeDuration(position: Long): Long? {
        skipped?.let { return it.end - seekFrom }
        val item = offer ?: return null
        return (item.end - position).coerceIn(0L, item.end - item.start)
    }

    // A seek request alone does not establish that playback reached the end of the segment.
    fun update(position: Long, ready: Boolean, now: Long): Boolean {
        if (now >= expires) {
            pending = null
            skipped = null
        }
        if (offer?.let { position !in it.start until it.end } == true) offer = null
        val item = pending ?: return false
        if (!ready || position !in item.end..(item.end + 1500)) return false
        pending = null
        skipped = item
        expires = now + 6500
        return true
    }

    fun undo(now: Long): Long? {
        // Keep the interval in seen even when a decoder seeks to a preceding keyframe.
        val start = skipped?.start
        skipped = null
        return start?.takeIf { now < expires }
    }

    fun dismiss() {
        pending = null
        skipped = null
        offer = null
    }
}

data class Lookup(val video: String, val markers: List<Segment> = emptyList(), val failed: Boolean = false)

object SponsorBlock {
    private val videoId = Regex("[a-zA-Z0-9_-]{11}")

    fun shouldLoad(id: String, live: Boolean, mode: SkipMode, marks: Boolean) =
        !live && (marks || mode != SkipMode.OFF) && videoId.matches(id)

    suspend fun read(id: String, loader: suspend (String) -> Lookup = {
        runInterruptible(Dispatchers.IO) { lookup(it) }
    }): Lookup {
        val result = withTimeoutOrNull(9000) { loader(id) }
        currentCoroutineContext().ensureActive()
        return result?.takeIf { it.video == id && !it.failed } ?: Lookup(id, failed = true)
    }

    fun prefix(id: String) = MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        .take(2).joinToString("") { "%02x".format(it) }

    fun decode(id: String, body: String): List<Segment> = buildList {
        val videos = JSONArray(body)
        for (i in 0 until videos.length()) {
            val video = videos.optJSONObject(i) ?: continue
            if (video.optString("videoID") != id) continue
            val segments = video.optJSONArray("segments") ?: continue
            for (j in 0 until segments.length()) {
                val s = segments.optJSONObject(j) ?: continue
                if (s.optString("category") != "sponsor" || s.optString("actionType") != "skip") continue
                val range = s.optJSONArray("segment") ?: continue
                if (range.length() != 2) continue
                val start = (range.opt(0) as? Number)?.toDouble() ?: continue
                val end = (range.opt(1) as? Number)?.toDouble() ?: continue
                val duration = if (!s.has("videoDuration")) 0.0 else
                    (s.opt("videoDuration") as? Number)?.toDouble() ?: continue
                if (!start.isFinite() || !end.isFinite() || !duration.isFinite() ||
                    start < 0 || end <= start || duration < 0 || (duration > 0 && end > duration + 1) ||
                    maxOf(end, duration) >= Long.MAX_VALUE / 1000.0) continue
                val from = (start * 1000).roundToLong()
                val to = (end * 1000).roundToLong()
                if (to > from) add(Segment(from, to, (duration * 1000).roundToLong()))
            }
        }
    }

    fun lookup(id: String, fetch: (String) -> Pair<Int, String> = ::download): Lookup {
        if (!videoId.matches(id)) return Lookup(id, failed = true)
        return try {
            val (code, json) = fetch("https://sponsor.ajay.app/api/skipSegments/${prefix(id)}?category=sponsor&actionType=skip")
            when (code) {
                200 -> Lookup(id, decode(id, json))
                404 -> Lookup(id)
                else -> Lookup(id, failed = true)
            }
        } catch (_: Exception) { Lookup(id, failed = true) }
    }

    private fun download(url: String): Pair<Int, String> {
        val request = URL(url).openConnection() as HttpURLConnection
        return try {
            request.connectTimeout = 4000
            request.readTimeout = 5000
            request.setRequestProperty("User-Agent", "OprawaTube/0.4")
            val status = request.responseCode
            status to if (status == 200) request.inputStream.bufferedReader().use { reader ->
                val block = CharArray(8192)
                buildString {
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedException()
                        val read = reader.read(block)
                        if (read < 0) break
                        require(length + read <= 2 * 1024 * 1024)
                        append(block, 0, read)
                    }
                }
            } else ""
        } finally { request.disconnect() }
    }
}
