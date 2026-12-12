package ru.oprawa.kinozal

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class Preview13Test {
    @Test fun neverRetriesAcrossBackgroundOrPause() {
        val probe = VodWatchdog()
        fun sample(t: Long, active: Boolean) = probe.sample(t,active,true,false,true)
        assertEquals(VodAction.WAIT,sample(0,true))
        assertEquals(VodAction.WAIT,sample(30_000,false))
        assertEquals(VodAction.WAIT,sample(90_000,true))
        assertEquals(VodAction.WAIT,sample(109_999,true))
        assertEquals(VodAction.SWITCH,sample(110_000,true))
    }
    @Test fun retriesOnceAndRequiresSustainedPlaybackToReset() {
        val probe = VodWatchdog()
        fun sample(t: Long, stalled: Boolean) = probe.sample(t,true,stalled,!stalled,false)
        sample(0,true)
        assertEquals(VodAction.PREPARE,sample(20_000,true))
        sample(20_100,false)
        sample(20_200,true)
        assertEquals(VodAction.STOP,sample(40_200,true))
        sample(50_000,false)
        sample(80_000,false)
        sample(90_000,true)
        assertEquals(VodAction.PREPARE,sample(110_000,true))
    }
    @Test fun onlyServerSearchesCount() {
        assertEquals(SyncResult.MATCHED,searchSync("Сливки шоу",listOf(" СЛИВКИ ШОУ ")))
        assertEquals(SyncResult.UNKNOWN,searchSync("Сливки шоу",emptyList()))
        assertEquals(SyncResult.NOT_LISTED,searchSync("Космос",listOf("Космос 2")))
        assertEquals(SyncResult.FOUND,searchSync(null,listOf("Сливки шоу")))
        assertEquals(SyncResult.FAILED,AccountPage(emptyList(),"more").syncResult())
        assertEquals(SyncResult.EMPTY,AccountPage(emptyList()).syncResult())
    }
    @Test fun partialFailureAndTimeoutDoNotSuppressOtherChecks() = runBlocking {
        var active = 0
        var max = 0
        val results = mutableMapOf<SyncArea, SyncResult>()
        checkSync({ area ->
            active++
            max = maxOf(max,active)
            try {
                yield()
                when(area) {
                    SyncArea.LATER -> throw AccountSignInRequired()
                    SyncArea.LISTS -> throw LoginFailure(LoginIssue.REVOKED)
                    SyncArea.CHANNELS -> awaitCancellation()
                    else -> SyncResult.FOUND
                }
            } finally { active-- }
        }, 250) { area, value -> results[area] = value }
        assertEquals(2,max)
        assertEquals(SyncResult.FAILED,results[SyncArea.LATER])
        assertEquals(SyncResult.LOGIN,results[SyncArea.LISTS])
        assertEquals(SyncResult.TIMEOUT,results[SyncArea.CHANNELS])
        assertEquals(4,results.values.count { it == SyncResult.FOUND })
    }
    @Test fun leavingCancelsChecksWithoutReportingFailure() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        var count = 0
        val job = launch {
            checkSync({ entered.complete(Unit); awaitCancellation() }) { _,_ -> count++ }
        }
        entered.await()
        job.cancelAndJoin()
        assertEquals(0,count)
    }
}
