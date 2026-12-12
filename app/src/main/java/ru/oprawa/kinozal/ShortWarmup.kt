package ru.oprawa.kinozal

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*

internal data class ShortSourceKey(val id: String, val route: TubeRoute, val cap: Int, val language: String)

// Only a descriptor is resolved ahead. Media3, the decoder and audio focus belong
// exclusively to the currently visible clip. The slot is confined to the UI thread.
internal class ShortWarmup(private val scope: CoroutineScope) {
    private var key: ShortSourceKey? = null
    private var started = 0L
    private var pending: Deferred<TubePlayback?>? = null
    private var artwork: Job? = null

    fun stage(next: ShortSourceKey, now: Long, resolve: suspend () -> TubePlayback?) {
        if (key == next && now-started in 0..MAX_AGE && pending?.isCancelled == false) return
        clear()
        key = next
        started = now
        pending = scope.async {
            try { withTimeoutOrNull(12000) { resolve() } }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { null }
        }
    }

    suspend fun take(request: ShortSourceKey, now: Long): TubePlayback? {
        val work = pending ?: return null
        if(key != request || now-started !in 0..MAX_AGE) {
            clear()
            return null
        }
        pending = null
        key = null
        return try {
            work.await()?.takeIf { it.film.id == request.id && it.film.short && !it.film.live }
        } catch(e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally { work.cancel() }
    }

    fun loadArtwork(next: Film) {
        artwork?.cancel()
        artwork = scope.launch {
            try { prefetchPoster(next) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { }
        }
    }

    fun clear() {
        artwork?.cancel()
        artwork = null
        pending?.cancel()
        pending = null
        key = null
    }

    private companion object { const val MAX_AGE = 60000L }
}

@Composable
internal fun rememberShortWarmup(): ShortWarmup {
    val scope = rememberCoroutineScope()
    val warm = remember(scope) { ShortWarmup(scope) }
    val host = LocalActivity.current as MainActivity
    DisposableEffect(host,warm) {
        val observer = LifecycleEventObserver { _, event ->
            if(event == Lifecycle.Event.ON_PAUSE) warm.clear()
        }
        host.lifecycle.addObserver(observer)
        onDispose { host.lifecycle.removeObserver(observer); warm.clear() }
    }
    return warm
}

internal fun ShortWarmup.prepareNext(next: Film, library: Library) {
    val route = if(library.flag("directVideo",false)) TubeRoute.PREFER_DIRECT else TubeRoute.AUTO
    val preferred = TrackPreferences(library.prefs).defaults().preferredAudio
    val cap = library.qualityCap
    stage(ShortSourceKey(next.id,route,cap,preferred),clockMs()) {
        val resolved = resolveTube(next,route,cap,preferred)
        if(!library.signedIn) report("Shorts prepared id=${next.id}")
        resolved
    }
    // A slow thumbnail must never block a clip whose stream is ready.
    loadArtwork(next)
}
