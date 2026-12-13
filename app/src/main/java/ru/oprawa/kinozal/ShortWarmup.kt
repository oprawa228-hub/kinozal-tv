package ru.oprawa.kinozal

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.*

internal data class ShortSourceKey(val id: String, val route: TubeRoute, val cap: Int, val language: String)

// The slot is confined to the UI thread. Only the visible clip gets a player.
internal class ShortWarmup(private val scope: CoroutineScope) {
    private var key: ShortSourceKey? = null
    private var started = 0L
    private var pending: Deferred<TubePlayback?>? = null
    private var artwork: Job? = null
    private var preload: Job? = null
    private val buffers = ShortBufferSlot<ShortBuffer>()

    fun prepareNext(next: Film, library: Library, context: Context, spareBandwidth: () -> Boolean) {
        val route = if(library.flag("directVideo",false)) TubeRoute.PREFER_DIRECT else TubeRoute.AUTO
        val preferred = TrackPreferences(library.prefs).defaults().preferredAudio
        val cap = library.qualityCap
        val request = ShortSourceKey(next.id,route,cap,preferred)
        stage(request,clockMs()) {
            val resolved = resolveTube(next,route,cap,preferred)
            // A fast key press may already be awaiting the descriptor. Do not
            // initiate a speculative load on the path to the current frame.
            if (key == request && resolved.film.id == next.id && resolved.transport.hls != null) {
                // Allow a slow current clip to fill its buffer without holding
                // up a manual switch that only needs the resolved descriptor.
                preload = scope.launch {
                    if (withTimeoutOrNull(6000) {
                        while (key == request && !spareBandwidth()) delay(300)
                        key == request
                    } != true) return@launch
                    val at = library.start(resolved.film)
                    try {
                        buffers.stage(resolved,at) { ShortBuffer(context.applicationContext,resolved,at,library) }
                    } catch (_: RuntimeException) {
                        // Preloading is optional. Playback can still use the descriptor.
                        currentCoroutineContext().ensureActive()
                        buffers.clear()
                    }
                }
            }
            if(!library.signedIn) report("Shorts prepared id=${next.id}")
            resolved
        }
        loadArtwork(next)
    }

    fun claim(playback: TubePlayback, library: Library): ShortBuffer? {
        if (!library.shortAhead) { clear(); return null }
        return buffers.claim(playback,library.start(playback.film))
    }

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
        preload?.cancel()
        preload = null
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
        preload?.cancel()
        preload = null
        buffers.clear()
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
