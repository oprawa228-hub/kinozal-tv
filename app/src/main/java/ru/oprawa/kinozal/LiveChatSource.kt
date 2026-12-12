package ru.oprawa.kinozal

import android.text.Html
import kotlinx.coroutines.*
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsExtractor
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.stream.Description
import java.io.IOException

internal data class LiveMessage(val id: String, val author: String, val avatar: String, val body: String)
internal data class LiveBatch(val rows: List<LiveMessage>, val more: Boolean)

internal enum class ChatProblem(val label: String, val retry: Boolean = false) {
    DISABLED("Чат отключён"),
    MISSING("Чат недоступен для этой трансляции"),
    STOPPED("Обновление чата остановлено", true),
    DENIED("YouTube ограничил доступ к чату"),
    NETWORK("Не удалось загрузить чат", true)
}

internal class ChatFailure(val problem: ChatProblem) : IOException()

internal fun chatMessage(item: CommentsInfoItem): LiveMessage? {
    val id = item.commentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val description = item.commentText
    val content = description.content().orEmpty().take(8000)
    val body = if (description.type() == Description.Type.HTML)
        Html.fromHtml(content, Html.FROM_HTML_MODE_COMPACT).toString() else content
    val text = body.trim().take(2000).ifEmpty { return null }
    val avatar = item.uploaderAvatars.orEmpty().firstOrNull { tubeAddress(it.url) }?.url.orEmpty()
    return LiveMessage(id, item.uploaderName.orEmpty().trim().take(120), avatar, text)
}

internal fun mergeChat(old: List<LiveMessage>, batch: LiveBatch, reading: String?): List<LiveMessage> {
    val unique = linkedMapOf<String, LiveMessage>()
    for (row in old + batch.rows) unique[row.id] = row
    val rows = unique.values.toList()
    if (rows.size <= 240) return rows
    val current = rows.indexOfFirst { it.id == reading }
    if (current < 0 || current >= rows.size - 240) return rows.takeLast(240)
    // Keep a small context window around a reader in a high-volume chat.
    val start = (current - 16).coerceAtLeast(0)
    return rows.subList(start, start + 32) + rows.takeLast(208)
}

internal fun checkLiveChat(video: String, id: String, liveChat: Boolean, disabled: Boolean) {
    // CommentsExtractor also serves ordinary video comments, which must never appear in chat.
    if (video != id) throw ChatFailure(ChatProblem.MISSING)
    if (disabled) throw ChatFailure(ChatProblem.DISABLED)
    if (!liveChat) throw ChatFailure(ChatProblem.MISSING)
}

// One reader per active stream. Continuations stay inside the extractor and the running job.
private class TubeChat(private val video: String, private val token: String) {
    private var extractor: CommentsExtractor? = null
    private var next: Page? = null

    private fun connect(): CommentsExtractor {
        ensureTube()
        val source = ServiceList.YouTube.getCommentsExtractor("https://www.youtube.com/watch?v=$video")
            ?: throw ChatFailure(ChatProblem.MISSING)
        source.setLiveChatContinuation(token)
        source.fetchPage()
        checkLiveChat(video, source.id, source.isLiveChat, source.isCommentsDisabled)
        return source
    }

    suspend fun read(): LiveBatch = runInterruptible(Dispatchers.IO) {
        val source = extractor ?: connect().also { extractor = it }
        val page = next?.let { source.getPage(it) } ?: source.initialPage
        checkLiveChat(video, source.id, source.isLiveChat, source.isCommentsDisabled)
        val rows = page.items.mapNotNull(::chatMessage)
        if (rows.isEmpty() && page.errors.isNotEmpty()) throw ChatFailure(ChatProblem.STOPPED)
        next = page.nextPage.takeIf { page.hasNextPage() }
        LiveBatch(rows, next != null)
    }
}

internal suspend fun watchChat(
    video: String, token: String, receive: (LiveBatch) -> Unit, failure: (ChatProblem) -> Unit,
    read: suspend () -> LiveBatch = TubeChat(video, token)::read,
    waitFor: suspend (Long) -> Unit = { delay(it) }
) {
    if (token.isBlank() || !video.matches(Regex("[a-zA-Z0-9_-]{11}"))) return failure(ChatProblem.MISSING)
    var retries = 0
    while (currentCoroutineContext().isActive) {
        val batch = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            val problem = when (e) {
                is ChatFailure -> e.problem
                is ReCaptchaException, is SignInConfirmNotBotException -> ChatProblem.DENIED
                is ContentNotAvailableException -> ChatProblem.MISSING
                is IOException -> ChatProblem.NETWORK
                else -> ChatProblem.STOPPED
            }
            if (problem != ChatProblem.NETWORK || retries >= 2) return failure(problem)
            retries++
            waitFor(5000L * retries)
            continue
        }
        currentCoroutineContext().ensureActive()
        receive(batch)
        if (!batch.more) return failure(ChatProblem.STOPPED)
        retries = 0
        // NewPipe can return an empty page plus a continuation during a lull.
        waitFor(5000L)
    }
}
