package ru.oprawa.kinozal

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.stream.Description
import java.io.IOException

// NewPipe supplies opaque continuations for each thread and page. Keep them in memory only.
internal class PublicDiscussionCursor(val page: Page) : DiscussionCursor {
    fun matches(other: Page) = page.url == other.url && page.id == other.id &&
        page.ids == other.ids && page.body.contentEquals(other.body)
}

private fun Page?.cursor() = this?.takeIf { Page.isValid(it) }?.let(::PublicDiscussionCursor)

private fun CommentsInfoItem.asRemark(parentId: String?): Remark? {
    val id = commentId?.takeIf { it.isNotBlank() && it != parentId } ?: return null
    val description = commentText
    val raw = description.content()
    val text = if (description.type() == Description.Type.HTML) plainComment(raw)
        else raw.take(20000).trim()
    if (text.isBlank()) return null
    val branch = if (parentId == null) replies.cursor() else null
    val avatar = uploaderAvatars.orEmpty().firstOrNull { it.url.startsWith("https://") }?.url.orEmpty()
    return Remark(id, uploaderName.orEmpty(), text, uploadDate?.instant?.toEpochMilli() ?: 0L,
        avatar, if (branch == null) 0 else replyCount.coerceAtLeast(0), likeCount, branch)
}

internal fun publicDiscussionPage(
    result: InfoItemsPage<CommentsInfoItem>,
    parentId: String?,
    nativeOrder: Boolean,
    requested: PublicDiscussionCursor?
): DiscussionPage {
    val rows = result.items.mapNotNull { it.asRemark(parentId) }.distinctBy { it.id }
    if (rows.isEmpty() && result.errors.isNotEmpty()) throw IOException("Не удалось прочитать комментарии")
    // This service exposes one server order. Keep appended pages and replies stable.
    val ordered = if (parentId == null && !nativeOrder) rows.sortedByDescending { it.date } else rows
    val next = result.nextPage.cursor()?.takeUnless { requested?.matches(it.page) == true }
    return DiscussionPage(ordered, next)
}

// Invoked from loadDiscussion on Dispatchers.IO. Creating the extractor per request avoids
// sharing its mutable state with a cancelled load when the viewer changes threads.
internal suspend fun loadPublicDiscussion(
    videoId: String, thread: Remark?, nativeOrder: Boolean, token: PublicDiscussionCursor?
): DiscussionPage {
    val context = currentCoroutineContext()
    context.ensureActive()
    ensureTube()
    val feed = ServiceList.YouTube.getCommentsExtractor("https://www.youtube.com/watch?v=$videoId")
        ?: throw IOException("Комментарии недоступны")
    val requested = token ?: thread?.let { requireNotNull(it.branch) }
    val result = runInterruptible {
        if (requested == null) {
            feed.fetchPage()
            context.ensureActive()
            val first = feed.initialPage
            if (feed.isCommentsDisabled) throw CommentsClosed()
            if (feed.isLiveChat) throw IOException("Открыт прямой эфир")
            first
        } else feed.getPage(requested.page)
    }
    context.ensureActive()
    return publicDiscussionPage(result, thread?.id, nativeOrder, requested)
}
