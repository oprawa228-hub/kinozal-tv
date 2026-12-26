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
    private var lifetime = SHORT_SOURCE_TTL
    private var pending: Deferred<TubePlayback?>? = null
    private var artwork: Job? = null
    private var preload: Job? = null
    private val buffers = ShortBufferSlot<ShortBuffer>()
    private val reverse = ShortBufferSlot<ShortBuffer>()
    private var returnTo: String? = null
    private var reverseJob: Job? = null
    private var consumed: ShortVisit? = null
    private val visits = ShortVisits()

    fun moving(from: String, delta: Int) {
        returnTo = from.takeIf { delta > 0 }
        if (delta < 0) clearNext()
    }

    fun resolved(request: ShortSourceKey, source: TubePlayback, now: Long) {
        val birth = consumed?.takeIf { it.source === source && it.key == request }?.born ?: now
        visits.resolved(request,source,birth)
        consumed = null
    }

    fun discard(id: String) = visits.forget(id)

    private fun request(id: String, library: Library): ShortSourceKey {
        val route = if(library.flag("directVideo",false)) TubeRoute.PREFER_DIRECT else TubeRoute.AUTO
        return ShortSourceKey(id,route,library.qualityCap,TrackPreferences(library.prefs).defaults().preferredAudio)
    }

    // The currently displayed item always owns the only player. Once it
    // has a safe buffer we may prepare the resume point we just left.
    fun displayed(source: TubePlayback) = visits.displayed(source,clockMs())

    fun prepareReturn(library: Library, context: Context, spareBandwidth: () -> Boolean) {
        val id = returnTo ?: return
        val visit = visits.find(request(id,library),clockMs()) ?: return
        if (visit.source.transport.hls == null) return
        reverseJob?.cancel()
        reverseJob = scope.launch {
            if (withTimeoutOrNull(6000) {
                while (!spareBandwidth()) delay(300)
                true
            } != true || visits.find(request(id,library),clockMs()) !== visit) return@launch
            val film = visit.source.film
            val at = library.start(film)
            try {
                reverse.stage(visit.source,at) { ShortBuffer(context.applicationContext,visit.source,at,library) }
                delay((visit.born + visit.lifetime - clockMs()).coerceAtLeast(0L))
                reverse.clear()
            } catch (_: RuntimeException) {
                currentCoroutineContext().ensureActive()
                reverse.clear()
            }
        }
    }

    fun prepareNext(next: Film, library: Library, context: Context, spareBandwidth: () -> Boolean) {
        val request = request(next.id,library)
        stage(request,clockMs()) {
            val resolved = visits.find(request,clockMs())?.source ?:
                resolveTube(next,request.route,request.cap,request.language)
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
        val position = library.start(playback.film)
        reverseJob?.cancel()
        reverseJob = null
        val back = reverse.claim(playback,position)
        if (back != null) {
            buffers.clear()
            if (!library.signedIn) report("Shorts return prepared complete=${back.completed}")
            return back
        }
        return buffers.claim(playback,position)
    }

    fun stage(next: ShortSourceKey, now: Long, resolve: suspend () -> TubePlayback?) {
        if (key == next && now-started in 0 until lifetime && pending?.isCancelled == false) return
        clearNext()
        key = next
        val existing = visits.find(next,now)
        started = existing?.born ?: now
        lifetime = existing?.lifetime ?: SHORT_SOURCE_TTL
        pending = scope.async {
            try { withTimeoutOrNull(12000) { resolve() } }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { null }
        }
    }

    suspend fun take(request: ShortSourceKey, now: Long): TubePlayback? {
        consumed = null
        val work = pending
        if(work == null || key != request || now-started !in 0 until lifetime) {
            clearNext()
            val previous = visits.find(request,now)
            consumed = previous
            if (previous == null) clearReturn()
            return previous?.source
        }
        val born = started
        pending = null
        key = null
        preload?.cancel()
        preload = null
        return try {
            work.await()?.takeIf { it.film.id == request.id && it.film.short && !it.film.live && it.film.scheduledAt == 0L }
                ?.also { consumed = ShortVisit(request,it,born) }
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

    private fun clearNext() {
        preload?.cancel()
        preload = null
        buffers.clear()
        artwork?.cancel()
        artwork = null
        pending?.cancel()
        pending = null
        key = null
    }

    private fun clearReturn() {
        reverseJob?.cancel()
        reverseJob = null
        reverse.clear()
    }

    fun stopPreparing() {
        clearNext()
        clearReturn()
    }

    fun clear() {
        stopPreparing()
        returnTo = null
        consumed = null
        visits.clear()
    }
}

@Composable
internal fun rememberShortWarmup(library: Library): ShortWarmup {
    val scope = rememberCoroutineScope()
    val warm = remember(scope,library) { ShortWarmup(scope) }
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
