package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.IOException
import java.time.Instant

private const val UUID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
private val peerHls = Regex("^https://tilvids[.]com/static/streaming-playlists/hls/($UUID_PATTERN)/")
internal fun discussionPeerId(film: Film) = peerHls.find(film.stream)?.groupValues?.get(1)
private val videoId = Regex("[a-zA-Z0-9_-]{11}")
fun canDiscuss(film: Film) = film.kind == Kind.VIDEO && !film.live && if (film.youtube)
    film.id.matches(videoId)
else discussionPeerId(film) != null

internal class CommentsClosed : IOException()

private suspend fun discussionGet(url: String): String = withContext(Dispatchers.IO) {
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.instanceFollowRedirects = false
        c.connectTimeout = 4000
        c.readTimeout = 5000
        c.setRequestProperty("User-Agent","OprawaTube/0.4")
        val status = c.responseCode
        if (status != 200) {
            val error = c.errorStream?.bufferedReader()?.use { val buf = CharArray(8192); String(buf, 0, it.read(buf).coerceAtLeast(0)) }.orEmpty()
            if (error.contains("commentsDisabled") || error.contains("comments are disabled", true)) throw CommentsClosed()
            throw IOException("HTTP $status")
        }
        c.inputStream.bufferedReader().use { reader ->
            val part = CharArray(4096)
            val text = StringBuilder()
            while (true) {
                ensureActive()
                val n = reader.read(part)
                if (n < 0) break
                if (text.length + n > 1024 * 1024) throw IOException("Ответ слишком большой")
                text.append(part, 0, n)
            }
            text.toString()
        }
    } finally { c.disconnect() }
}

internal suspend fun getTILvids(path: String): String? {
    require(path.matches(Regex("/api/v1/videos/$UUID_PATTERN(?:/storyboards|/description|/comment-threads(?:/[0-9]+|[?][a-zA-Z0-9&=_-]+)?)?")))
    return try { discussionGet("https://tilvids.com$path") }
    catch (e: CommentsClosed) { throw e }
    catch (_: IOException) { null }
}

internal sealed interface DiscussionCursor
internal data class PeerOffset(val start: Int) : DiscussionCursor
internal data class Remark(val id: String, val name: String, val text: String, val date: Long,
    val avatar: String, val replies: Int, val likes: Int = -1, val branch: PublicDiscussionCursor? = null) {
    val canReadReplies get() = replies > 0 || branch != null
}
internal data class DiscussionPage(val rows: List<Remark>, val next: DiscussionCursor? = null)

// Skip overlapping or filtered pages in the same D-pad action. Bound empty runs to
// avoid an automatic request loop if the service returns a cycle of cursors.
internal suspend fun readDiscussionBatch(
    existing: List<Remark>,
    first: DiscussionCursor?,
    load: suspend (DiscussionCursor?) -> DiscussionPage
): DiscussionPage {
    val known = existing.mapTo(hashSetOf()) { it.id }
    var cursor = first
    val visited = ArrayList<DiscussionCursor>(3)
    repeat(3) {
        currentCoroutineContext().ensureActive()
        cursor?.let(visited::add)
        val result = load(cursor)
        currentCoroutineContext().ensureActive()
        val fresh = result.rows.filter { known.add(it.id) }
        val next = result.next?.takeUnless { candidate ->
            visited.any { prior -> prior == candidate || prior is PublicDiscussionCursor &&
                candidate is PublicDiscussionCursor && prior.matches(candidate.page) }
        }
        if (fresh.isNotEmpty() || next == null) return DiscussionPage(fresh, next)
        cursor = next
    }
    if (existing.isEmpty()) throw IOException("Не удалось прочитать комментарии")
    return DiscussionPage(emptyList(), cursor)
}

private val numericEntity = Regex("&#([0-9]{1,7}|[xX][0-9a-fA-F]{1,6});")

internal fun plainComment(raw: String): String = raw.take(20000)
    .replace(Regex("(?is)<(script|style)\\b[^>]*>.*?(?:</\\1\\s*>|$)"), "")
    .replace(Regex("(?i)<(?:br\\s*/?|/p|/div)>"), "\n")
    .replace(Regex("<[^>]+>"), "")
    .replace(numericEntity) { match ->
        val value = match.groupValues[1]
        val cp = if (value.startsWith("x", true)) value.drop(1).toInt(16) else value.toInt()
        if (cp in 1..0x10ffff && cp !in 0xd800..0xdfff) String(Character.toChars(cp)) else ""
    }
    .replace("&apos;", "'").replace("&quot;", "\"").replace("&nbsp;", " ")
    .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
    .replace(Regex("\n{3,}"), "\n\n").trim()

private fun dateMs(value: String) = runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)

internal fun peerComments(body: JSONObject, replies: Boolean, start: Int): DiscussionPage {
    val rows = mutableListOf<Remark>()
    fun add(item: JSONObject) {
        if (item.optBoolean("isDeleted") || item.optBoolean("heldForReview")) return
        val user = item.optJSONObject("account") ?: return
        val text = plainComment(item.optString("text"))
        if (text.isEmpty()) return
        val image = user.optJSONArray("avatars")?.optJSONObject(0)?.optString("fileUrl").orEmpty()
        rows += Remark(item.getStringSafeId(), user.optString("displayName").ifBlank { user.optString("name") },
            text, dateMs(item.optString("createdAt")), image.takeIf { it.startsWith("https://tilvids.com/lazy-static/avatars/") }.orEmpty(),
            if (replies) 0 else item.optInt("totalReplies"))
    }
    fun children(item: JSONObject, depth: Int) {
        if (depth > 40) return
        item.optJSONArray("children")?.objects()?.forEach {
            it.optJSONObject("comment")?.let(::add)
            children(it, depth + 1)
        }
    }
    if (replies) children(body, 0) else body.getJSONArray("data").objects().forEach(::add)
    return DiscussionPage(rows.distinctBy { it.id }, if (!replies && start + 50 < body.optInt("total")) PeerOffset(start + 50) else null)
}

private fun JSONObject.getStringSafeId() = getLong("id").toString()

internal suspend fun loadDiscussion(film: Film, thread: Remark?, alternate: Boolean, token: DiscussionCursor?): DiscussionPage =
    withContext(Dispatchers.IO) {
        require(canDiscuss(film))
        val replies = thread != null
        if (!film.youtube) {
            val base = "/api/v1/videos/${discussionPeerId(film)}"
            val start = (token as PeerOffset?)?.start ?: 0
            val path = if (thread != null) "/${thread.id}" else "?start=$start&count=50&sort=-createdAt"
            val input = getTILvids("$base/comment-threads$path") ?: throw IOException()
            val page = peerComments(JSONObject(input), replies, start)
            if (!replies && page.rows.isEmpty() && start == 0) {
                val info = getTILvids(base)?.let(::JSONObject)
                if (info?.optJSONObject("commentsPolicy")?.optInt("id") == 2) throw CommentsClosed()
            }
            page
        } else {
            loadPublicDiscussion(film.id, thread, alternate, token as PublicDiscussionCursor?)
        }
    }
