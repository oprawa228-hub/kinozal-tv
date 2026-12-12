package ru.oprawa.kinozal

import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SponsorBlockTest {
    private val id = "0e3GPea1Tyg"
    private val segment = Segment(5000, 12000)
    private val marks = listOf(segment)
    private fun session(mode: SkipMode = SkipMode.AUTO) = SkipSession(false, mode)
    private fun item(range: String, kind: String = "sponsor", action: String = "skip") =
        """{"segment":[$range],"actionType":"$action","category":"$kind","videoDuration":1541.241}"""
    private fun response(vararg items: String) =
        """[{"videoID":"different01","segments":[${item("1,2")}]},{"videoID":"$id","segments":[${items.joinToString()}]}]"""

    @Test fun exactMatchConvertsSecondsAndOmitsOtherActions() {
        val result = SponsorBlock.decode(id, response(
            item("861.096,869.757"), item("1,2", "intro"), item("3,4", action = "mute")
        ))
        assertEquals(listOf(Segment(861096,869757,1541241)), result)
        assertTrue(SponsorBlock.decode("lnbauMvIlVE", response(item("1,2"))).isEmpty())
    }

    @Test fun badRangesAndTypesAreIgnored() {
        val items = listOf("-1,2", "10,10", "9,2", "1,3,7", "1", "null,2", "1,1.00001", "1,2000", "\"1\",2")
        assertTrue(SponsorBlock.decode(id, response(*items.map { item(it) }.toTypedArray())).isEmpty())
    }

    @Test fun hashPrefixNeverSendsId() {
        assertEquals("46cb", SponsorBlock.prefix(id))
        assertEquals("4acc", SponsorBlock.prefix("lnbauMvIlVE"))
        val result = SponsorBlock.lookup(id) { url ->
            assertFalse(url.contains(id))
            assertTrue(url.endsWith("/46cb?category=sponsor&actionType=skip"))
            200 to response(item("1,2"))
        }
        assertEquals(1, result.markers.size)
    }

    @Test fun emptyBucketIsNotNetworkFailure() {
        assertEquals(Lookup(id), SponsorBlock.lookup(id) { 404 to "" })
        assertEquals(Lookup(id), SponsorBlock.lookup(id) { 200 to "[]" })
        assertEquals(Lookup(id), SponsorBlock.lookup(id) { 200 to response() })
    }

    @Test fun serviceFailureLeavesNoMarkers() {
        assertTrue(SponsorBlock.lookup(id) { 429 to "" }.failed)
        assertTrue(SponsorBlock.lookup(id) { 200 to "invalid" }.failed)
        assertTrue(SponsorBlock.lookup(id) { throw SocketTimeoutException() }.failed)
        assertTrue(SponsorBlock.lookup("invalid") { fail("unexpected fetch"); 200 to "" }.failed)
    }

    @Test fun disabledLiveAndLocalNeverFetch() {
        assertFalse(SponsorBlock.shouldLoad(id,true,SkipMode.AUTO,true))
        assertFalse(SponsorBlock.shouldLoad(id,false,SkipMode.OFF,false))
        assertFalse(SponsorBlock.shouldLoad("iceland",false,SkipMode.AUTO,true))
        assertTrue(SponsorBlock.shouldLoad(id,false,SkipMode.ASK,false))
        assertTrue(SponsorBlock.shouldLoad(id,false,SkipMode.OFF,true))
    }

    @Test fun foreignAndFailedAnswersAreIgnored() = runBlocking {
        assertTrue(SponsorBlock.read(id) { Lookup("different01", marks) }.markers.isEmpty())
        assertTrue(SponsorBlock.read(id) { Lookup(id, marks, failed = true) }.markers.isEmpty())
    }

    @Test fun switchingVideoCancelsOldPublication() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var published: Lookup? = null
        val old = launch {
            published = SponsorBlock.read(id) {
                started.complete(Unit)
                finish.await()
                Lookup(id, marks)
            }
        }
        started.await()
        old.cancelAndJoin()
        published = SponsorBlock.read("lnbauMvIlVE") { Lookup(it) }
        finish.complete(Unit)
        assertEquals(Lookup("lnbauMvIlVE"), published)
    }

    @Test fun validateDurationAndMergeOverlapsInTimeOrder() {
        assertTrue(normalize(marks,0).isEmpty())
        assertTrue(normalize(marks,11999).isEmpty())
        val raw = listOf(Segment(7000, 13000), segment, Segment(13000, 15000),
            Segment(8000,9000), Segment(-1,500), Segment(12,10), Segment(2,2),
            Segment(1,4,16999), Segment(1,4,-1), Segment(17000,18000,19000))
        // Only boundaries survive normalization. Submitted durations are checked before merging.
        assertEquals(listOf(Segment(5000,15000), Segment(17000,18000)), normalize(raw,18000))
    }

    @Test fun noSeekOnLiveUnseekableOrDisabled() {
        assertNull(SkipSession(true,SkipMode.AUTO).enter(5000, marks, 10, true))
        assertNull(session().enter(5000, marks, 10, false))
        assertNull(session(SkipMode.OFF).enter(5000, marks, 10, true))
        assertNull(session().enter(12000, marks, 10, true))
    }

    @Test fun manualEntryIsSkippedOnceAndOnlyAfterPositionConfirmationCanUndo() {
        val s = session()
        assertEquals(12000L, s.enter(8450, marks, 10, true))
        assertNull(s.undo(11))
        assertNull(s.enter(8452, marks, 12, true))
        assertFalse(s.update(12000, false, 15))
        assertFalse(s.update(9000, true, 16))
        assertTrue(s.update(12020, true, 17))
        assertEquals(5000L, s.undo(18))
        assertNull(s.undo(19))
        for (p in 4999L..12001L step 100) assertNull(s.enter(p, marks, 20, true))
    }

    @Test fun askOnlyWhenInsideAndOnlyOnce() {
        val s = session(SkipMode.ASK)
        assertNull(s.enter(4999, marks, 1, true))
        assertNull(s.offer)
        assertNull(s.enter(5000, marks, 2, true))
        assertEquals(segment, s.offer)
        assertEquals(12000L, s.accept(5050, 3))
        assertTrue(s.update(12000, true, 4))
        assertEquals(5000L, s.undo(6))
        assertNull(s.enter(5001,marks,7,true))
        assertNull(s.offer)
    }

    @Test fun lateAcceptanceOrFailureNeverShowsUndo() {
        val s = session(SkipMode.ASK)
        s.enter(5000, marks, 12, true)
        assertNull(s.accept(12000, 15))
        val failed = session()
        failed.enter(5000, marks, 10, true)
        assertFalse(failed.update(12000, true, 10000))
        assertNull(failed.undo(10001))
    }

    @Test fun endOfFilmAndUndoExpiry() {
        val s = session()
        assertEquals(12000L,s.enter(5000, normalize(marks,12000), 1,true))
        assertTrue(s.update(12000,true,2))
        assertNull(s.undo(6502))
    }

    @Test fun manualEntryCountsOnlyBypassedTimeAndUndoStillReturnsToStart() {
        val s = session()
        val real = Segment(41260,106181)
        assertEquals(106181L,s.enter(54910,listOf(real),1,true))
        assertNull(s.noticeDuration(54910))
        assertTrue(s.update(106195,true,2))
        assertEquals(51271L,s.noticeDuration(106195))
        assertEquals(51271L,s.noticeDuration(108808))
        assertEquals(41260L,s.undo(3))
        assertNull(s.noticeDuration(41260))
    }

    @Test fun lateEntrySkipsSevenSecondsInsteadOfWholeMinute() {
        val s = session()
        val real = Segment(41260,106181)
        s.enter(99356,listOf(real),1,true)
        assertTrue(s.update(106200,true,2))
        assertEquals(6825L,s.noticeDuration(106200))
        s.dismiss()
        assertNull(s.noticeDuration(106201))
    }

    @Test fun askModeUsesPositionAtAcceptanceNotAtPrompt() {
        val s = session(SkipMode.ASK)
        s.enter(5050,marks,1,true)
        assertEquals(6950L,s.noticeDuration(5050))
        assertEquals(4000L,s.noticeDuration(8000))
        s.accept(8750,2)
        assertTrue(s.update(12020,true,3))
        assertEquals(3250L,s.noticeDuration(12020))
    }

    @Test fun dismissalClearsAnyPendingConfirmation() {
        val s = session()
        s.enter(5000, marks, 1, true)
        s.dismiss()
        assertFalse(s.update(12000,true,3))
        assertNull(s.undo(4))
        assertEquals(12000L,session().enter(5000, marks, 5, true))
    }
}
