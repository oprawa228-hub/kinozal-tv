package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.Description
import java.io.IOException

class LiveChatTest {
    private val video = "4t4AQ15yj1M"
    private val token = "example-continuation"
    private fun row(id: String) = LiveMessage(id, "Author", "", "Message")
    private fun item(id: String, text: String) =
        CommentsInfoItem(0, "https://www.youtube.com/watch?v=$video", "Message").apply {
            commentId = id
            commentText = Description.of(text, Description.Type.PLAIN_TEXT)
            uploaderName = "  Author  "
        }

    @Test fun ordinaryCommentsAndForeignVideoAreNeverChat() {
        checkLiveChat(video, video, true, false)
        assertEquals(ChatProblem.MISSING, assertThrows(ChatFailure::class.java) {
            checkLiveChat(video, video, false, false)
        }.problem)
        assertEquals(ChatProblem.MISSING, assertThrows(ChatFailure::class.java) {
            checkLiveChat(video, "another", true, false)
        }.problem)
    }

    @Test fun explicitlyDisabledIsDistinctFromMissing() {
        assertEquals(ChatProblem.DISABLED, assertThrows(ChatFailure::class.java) {
            checkLiveChat(video, video, false, true)
        }.problem)
    }

    @Test fun plainTextKeepsLiteralMarkupAndEmoji() {
        val text = "Привет <3 🎵"
        assertEquals(LiveMessage("a", "Author", "", text), chatMessage(item("a","  $text  ")))
    }

    @Test fun unusableMessagesAreDroppedAndLargeTextIsBounded() {
        assertNull(chatMessage(item(" ","text")))
        assertNull(chatMessage(item("a","  ")))
        assertEquals(2000, chatMessage(item("a", "x".repeat(5000)))!!.body.length)
    }

    @Test fun avatarsUseTrustedHttpsOnly() {
        val source = item("a","text")
        val ok = "https://yt3.ggpht.com/example"
        source.uploaderAvatars = listOf("http://yt3.ggpht.com/example", "https://ggpht.com.invalid/a", ok)
            .map { Image(it,64,64,Image.ResolutionLevel.LOW) }
        assertEquals(ok, chatMessage(source)!!.avatar)
    }

    @Test fun duplicateAcrossPagesIsUpdatedById() {
        val second = row("b").copy(body = "Updated")
        val merged = mergeChat(listOf(row("a"), row("b")), LiveBatch(listOf(second, row("c")), true), "a")
        assertEquals(listOf(row("a"), second, row("c")), merged)
    }

    @Test fun readerIsRetainedUnderHeavyLoadButMemoryIsBounded() {
        val rows = (1..1000).map { row(it.toString()) }
        val visible = mergeChat(emptyList(), LiveBatch(rows,true), "117")
        assertEquals(240, visible.size)
        assertTrue(visible.any { it.id == "117" })
        assertEquals("1000", visible.last().id)
        assertEquals(visible.distinctBy { it.id }, visible)
        assertEquals(rows.takeLast(240), mergeChat(emptyList(), LiveBatch(rows,true), null))
    }

    @Test fun blankContinuationAndInvalidVideoDoNotRequestAnything() = runBlocking {
        val failures = mutableListOf<ChatProblem>()
        for ((id, key) in listOf(video to " ", "invalid" to token)) {
            watchChat(id, key, { fail() }, { failures.add(it) }, { error("Unexpected network") })
        }
        assertEquals(listOf(ChatProblem.MISSING, ChatProblem.MISSING), failures)
    }

    @Test fun emptyPageWithContinuationKeepsPollingAndFinalRowsAreVisible() = runBlocking {
        val waits = mutableListOf<Long>()
        val pages = ArrayDeque(listOf(
            LiveBatch(listOf(row("1")), true), LiveBatch(emptyList(), true), LiveBatch(listOf(row("2")), false)
        ))
        val results = mutableListOf<LiveBatch>()
        var problem: ChatProblem? = null
        watchChat(video, token, { results.add(it) }, { problem = it }, { pages.removeFirst() }, { waits.add(it) })
        assertEquals(listOf(5000L, 5000L), waits)
        assertEquals(3, results.size)
        assertTrue(results[1].rows.isEmpty())
        assertEquals(row("2"), results.last().rows.single())
        assertEquals(ChatProblem.STOPPED, problem)
    }

    @Test fun noRetryLoopOnDenied() = runBlocking {
        var problem: ChatProblem? = null
        watchChat(video, token, { fail() }, { problem = it },
            { throw ReCaptchaException("Denied","https://www.youtube.com") }, { fail("Unexpected retry") })
        assertEquals(ChatProblem.DENIED, problem)
    }

    @Test fun disabledDoesNotTriggerNetworkRetry() = runBlocking {
        var problem: ChatProblem? = null
        watchChat(video, token, { fail() }, { problem = it },
            { throw ChatFailure(ChatProblem.DISABLED) }, { fail("Unexpected retry") })
        assertEquals(ChatProblem.DISABLED, problem)
    }

    @Test fun networkFailuresStopAfterTwoRetries() = runBlocking {
        var problem: ChatProblem? = null
        val waits = mutableListOf<Long>()
        watchChat(video, token, { fail() }, { problem = it }, { throw IOException() }, { waits.add(it) })
        assertEquals(listOf(5000L, 10000L), waits)
        assertEquals(ChatProblem.NETWORK, problem)
    }

    @Test fun recoveredNetworkRestartsBackoff() = runBlocking {
        val waits = mutableListOf<Long>()
        var calls = 0
        watchChat(video, token, {}, { assertEquals(ChatProblem.STOPPED,it) }, {
            when (++calls) {
                1, 3 -> throw IOException()
                2 -> LiveBatch(emptyList(), true)
                else -> LiveBatch(emptyList(), false)
            }
        }, { waits.add(it) })
        assertEquals(listOf(5000L, 5000L, 5000L), waits)
    }

    @Test fun cancellationDiscardsAnInFlightPage() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var delivered = false
        val task = launch {
            watchChat(video, token, { delivered = true }, { delivered = true }, {
                started.complete(Unit)
                awaitCancellation()
            })
        }
        started.await()
        task.cancelAndJoin()
        assertFalse(delivered)
    }

    @Test fun cancellationDuringPollWaitPreventsAnotherPage() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        var calls = 0
        val task = launch {
            watchChat(video, token, {}, { fail() }, {
                calls++
                LiveBatch(emptyList(), true)
            }, {
                waiting.complete(Unit)
                awaitCancellation()
            })
        }
        waiting.await()
        task.cancelAndJoin()
        assertEquals(1, calls)
    }
}
