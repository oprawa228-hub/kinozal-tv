package ru.oprawa.kinozal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.localization.DateWrapper
import org.schabi.newpipe.extractor.stream.Description
import java.io.IOException
import java.time.Instant

class PublicDiscussionTest {
    private fun item(id: String, date: Long = 1L, branch: Page? = null) =
        CommentsInfoItem(0, "https://example.org/", "Name").apply {
            commentId = id
            uploaderName = "Author"
            commentText = Description.of("<p><a>Text</a><br>here &amp; there</p>", Description.Type.HTML)
            uploadDate = DateWrapper(Instant.ofEpochMilli(date))
            likeCount = 4
            replyCount = 2
            if (branch != null) replies = branch
        }

    private fun page(vararg items: CommentsInfoItem, next: Page? = null) =
        InfoItemsPage<CommentsInfoItem>(items.toList(), next, emptyList())

    @Test fun threadAndPageHaveIndependentOpaqueContinuations() {
        val branch = Page("https://example.org/thread")
        val next = Page("https://example.org/page")
        val raw = page(item("1", 100, branch), item("1"), next = next)
        val result = publicDiscussionPage(raw, null, true, null)
        val row = result.rows.single()
        assertEquals("1", row.id)
        assertEquals("Author", row.name)
        assertEquals("Text\nhere & there", row.text)
        assertEquals(100L, row.date)
        assertEquals(4, row.likes)
        assertEquals(2, row.replies)
        assertTrue(row.canReadReplies)
        assertSame(branch, row.branch?.page)
        assertSame(next, (result.next as PublicDiscussionCursor).page)
    }

    @Test fun noNestedDrillDownOrParentDuplicatesInReplies() {
        val raw = page(item("p"), item("a", 1, Page("https://example.org/a")), item("b", 2), item("a"))
        val result = publicDiscussionPage(raw, "p", false, null)
        assertEquals(listOf("a", "b"), result.rows.map { it.id })
        assertTrue(result.rows.none { it.canReadReplies })
        assertNull(result.next)
    }

    @Test fun orderChoiceKeepsEqualDatesStableAndLeavesServerOrderIntact() {
        val raw = page(item("a", 6), item("b", 8), item("c", 8))
        val dated = publicDiscussionPage(raw, null, false, null)
        val ranked = publicDiscussionPage(raw, null, true, null)
        assertEquals(listOf("b", "c", "a"), dated.rows.map { it.id })
        assertEquals(listOf("a", "b", "c"), ranked.rows.map { it.id })
    }

    @Test fun availableBranchIsRequiredAndUnknownCountIsNeverInvented() {
        val available = item("a", branch = Page("https://example.org/thread")).apply { replyCount = -1 }
        val raw = page(available, item("b"))
        val rows = publicDiscussionPage(raw, null, true, null).rows
        assertTrue(rows.first().canReadReplies)
        assertEquals(0, rows.first().replies)
        assertFalse(rows.last().canReadReplies)
    }

    @Test fun plainTextKeepsComparisonSignsAndSkipsMissingData() {
        val row = item("a").apply { commentText = Description.of("2 < 5 > 3", Description.Type.PLAIN_TEXT) }
        val empty = item("b").apply { commentText = Description.EMPTY_DESCRIPTION }
        val raw = page(item(""), empty, row)
        assertEquals("2 < 5 > 3", publicDiscussionPage(raw, null, true, null).rows.single().text)
    }

    @Test fun repeatedContinuationStopsButDifferentBodyIsKept() {
        val link = "https://example.org/next"
        val current = PublicDiscussionCursor(Page(link, byteArrayOf(1)))
        val duplicate = page(next = Page(link, byteArrayOf(1)))
        val different = page(next = Page(link, byteArrayOf(2)))
        assertNull(publicDiscussionPage(duplicate, null, true, current).next)
        assertNotNull(publicDiscussionPage(different, null, true, current).next)
    }

    @Test fun ordinaryEmptyPageIsDistinctFromParseError() {
        assertTrue(publicDiscussionPage(page(), null, true, null).rows.isEmpty())
        val broken = InfoItemsPage<CommentsInfoItem>(emptyList(), null, listOf(IOException()))
        assertThrows(IOException::class.java) { publicDiscussionPage(broken, null, true, null) }
    }

    @Test fun overlapAcrossPagesRequiresOnlyOneAction() = runBlocking {
        val first = Remark("a","A","A",0,"",0)
        val added = first.copy(id = "b")
        val second = PublicDiscussionCursor(Page("https://example.org/second"))
        val third = PublicDiscussionCursor(Page("https://example.org/third"))
        val result = readDiscussionBatch(listOf(first), second) { cursor ->
            if (cursor === second) DiscussionPage(listOf(first), third)
            else {
                assertSame(third, cursor)
                DiscussionPage(listOf(first, added, added))
            }
        }
        assertEquals(listOf(added), result.rows)
        assertNull(result.next)
    }

    @Test fun boundedWhenSourceReturnsOnlyDuplicates() = runBlocking {
        var requests = 0
        val row = Remark("a","A","A",0,"",0)
        val result = readDiscussionBatch(listOf(row), null) {
            requests++
            DiscussionPage(listOf(row), PeerOffset(requests * 50))
        }
        assertEquals(3, requests)
        assertTrue(result.rows.isEmpty())
    }

    @Test fun cancellationDoesNotAdvanceTheNextPage() {
        var requests = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                readDiscussionBatch(emptyList(), null) {
                    requests++
                    throw CancellationException()
                }
            }
        }
        assertEquals(1, requests)
    }
}
