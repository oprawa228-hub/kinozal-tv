package ru.oprawa.kinozal

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PrivateSessionTest {
    @Test fun previousChannelCannotRestoreTextEvenWithSameGuestSlot() {
        val active = SearchOwner(0,true,12L)
        assertEquals(active,SearchOwner(0,true,12L))
        assertNotEquals(active,SearchOwner(0,true,13L))
        assertNotEquals(active,SearchOwner(0,false,12L))
        assertNotEquals(active,SearchOwner(1,true,12L))
    }

    @Test fun clearingSearchResetsAllFieldsAndCancelsPendingRequests() = runBlocking {
        val fields = SearchFields()
        val session = SearchSession()
        val before = listOf(fields.general,fields.pins,fields.within)
        val ready = CompletableDeferred<Unit>()
        var started = 0
        val jobs = before.mapIndexed { i,state ->
            state.submit("query $i",session)
            val request = checkNotNull(state.pending)
            async {
                request.once(this@runBlocking) {
                    if(++started == 3) ready.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        ready.await()
        fields.clear()
        jobs.forEach { assertNull(it.await().matches) }
        listOf(fields.general,fields.pins,fields.within).forEachIndexed { index, state ->
            assertNotSame(before[index],state)
            assertEquals("",state.text)
            assertNull(state.pending)
            assertTrue(state.results.isEmpty())
            assertEquals(SearchFocus.MICROPHONE,state.focus)
        }
    }

    @Test fun clearingViewsKeepsQueriesPinsAndSwitches() {
        val views = setOf("pos/yt/VIDEO/x","len/media/x","history","feed.v3")
        val keep = setOf("record","resume","pins","later","subscriptions","saved","other/history",
            "youtubeSearch","youtubeHistory",HISTORY_KEY,SAVE_KEY)
        val changes = guestHistoryChanges(views+keep)
        assertEquals(views,changes.keys)
        assertTrue(changes.values.all { it == null })
    }

    @Test fun staleAccountCannotReuseConsentOrDisconnectTheNewChannel() = runBlocking {
        val host = ChannelLifetime()
        var enabled = false
        val trace = mutableListOf<String>()
        val revision = host.current
        assertTrue(host.consent(revision) { enabled = true })
        host.lock.withLock {
            host.replace(revision, {
                enabled = false
                trace += "forgot"
                true
            }, {
                assertFalse(host.consent(revision) { enabled = true })
                assertFalse(enabled)
                trace += "stored"
            }, {
                trace += "cancel old work"
                assertEquals(revision,host.current)
            })
        }
        assertFalse(host.consent(revision) { enabled = true })
        assertEquals(revision+1,host.version.value)
        assertThrows(CancellationException::class.java) {
            runBlocking {
                host.replace(revision, { error("Old consent") }, { error("Stale logout") }, {})
            }
        }
        assertFalse(enabled)
        assertTrue(host.consent(host.current) { enabled = true })
        assertEquals(listOf("forgot","stored","cancel old work"),trace)
    }

    @Test fun cancellationOrFailedConsentResetDoesNotPublishANewAccount() {
        val lifetime = ChannelLifetime()
        val initial = lifetime.current
        assertThrows(LoginFailure::class.java) {
            runBlocking { lifetime.replace(initial,{ false },{ error("Storage must not run") },{ error("Invalidated") }) }
        }
        assertEquals(initial,lifetime.version.value)
        assertTrue(lifetime.consent(initial) {})
        assertThrows(CancellationException::class.java) {
            runBlocking {
                lifetime.replace(initial,{ throw CancellationException() },{ error("Storage must not run") },{})
            }
        }
        assertEquals(initial,lifetime.version.value)
        assertTrue(lifetime.consent(initial) {})
    }

    @Test fun aSecondHostCannotStartRefreshDuringCredentialReplacement() = runBlocking {
        val lifetime = ChannelLifetime()
        val initial = lifetime.current
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val replace = launch {
            lifetime.lock.withLock {
                lifetime.replace(initial,{ true },{ entered.complete(Unit); release.await() },{})
            }
        }
        entered.await()
        val refresh = async(start = CoroutineStart.UNDISPATCHED) {
            lifetime.lock.withLock { lifetime.current }
        }
        assertFalse(refresh.isCompleted)
        release.complete(Unit)
        replace.join()
        assertEquals(initial+1,refresh.await())
    }

    @Test fun staleAccountIdentitiesAreDiscardedBeforeFallback() {
        var generation = 9L
        val late: DetailsRequest = { _,_ -> generation++; JSONObject() }
        val forbidden: DetailsRequest = { _,_ -> error("Another account must not be queried") }
        assertThrows(CancellationException::class.java) {
            runBlocking { readChannelDetails({ generation },late,forbidden,::loadAccountProfiles) }
        }
        val offline: DetailsRequest = { _,_ -> generation++; throw IOException() }
        assertThrows(CancellationException::class.java) {
            runBlocking { readChannelDetails({ generation },offline,forbidden,::loadAccountIdentity) }
        }
    }
}
