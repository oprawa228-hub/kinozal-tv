package ru.oprawa.kinozal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex

// Activity recreation can overlap a non-cancellable vault write. The vault is common
// to both hosts, so refreshing a token and replacing it must use the same lock.
internal class ChannelLifetime {
    val lock = Mutex()
    private val changes = MutableStateFlow(0L)
    val version: StateFlow<Long> get() = changes
    val current get() = changes.value
    private var replacing = false

    @Synchronized fun consent(expected: Long, write: () -> Unit): Boolean {
        if(replacing || current != expected) return false
        write()
        return true
    }

    // Call while holding lock. Remove old consent durably before publishing new
    // credentials so that process death cannot opt a different channel in.
    suspend fun replace(expected: Long, forget: suspend () -> Boolean,
                        store: suspend () -> Unit, invalidate: () -> Unit) {
        synchronized(this) {
            if(current != expected || replacing) throw CancellationException()
            replacing = true
        }
        try {
            if(!forget()) throw LoginFailure(LoginIssue.STORAGE)
            store()
            invalidate()
            changes.value = expected + 1
        } finally {
            synchronized(this) { replacing = false }
        }
    }
}

internal val channelLifetime = ChannelLifetime()

internal data class SearchOwner(val profile: Int, val connected: Boolean, val channel: Long)

// The main catalogue, a channel opened over video, and player settings can be
// different HomeState instances backed by the same Library. Forget all their fields.
internal class SearchFields {
    var general by mutableStateOf(SearchState())
    var pins by mutableStateOf(SearchState())
    var within by mutableStateOf(SearchState())

    fun clear() {
        listOf(general,pins,within).forEach { it.pending?.cancel() }
        general = SearchState()
        pins = SearchState()
        within = SearchState()
    }
}

internal fun guestHistoryChanges(keys: Set<String>): Map<String,Any?> =
    keys.filter { it.startsWith("pos/") || it.startsWith("len/") || it == "history" || it == "feed.v3" }
        .associateWith { null }
