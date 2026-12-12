package ru.oprawa.kinozal

import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
fun Playing(film: Film, home: HomeState, library: Library, guide: Boolean, show: (Boolean) -> Unit,
            play: (Film) -> Unit, close: () -> Unit, openChannel: (Film) -> Unit) {
    val related = remember(home,film.key) { RelatedState() }
    val tv = LocalTvAccount.current
    // Warm up only after sustained playback. If the panel opens earlier it joins
    // this same request. Never re-rank visible suggestions on a later response.
    if(film.youtube) {
        val opened by rememberUpdatedState(guide)
        LaunchedEffect(related) {
            snapshotFlow { opened || related.started }.first { it }
            try { related.load(home,film,tv) }
            catch(e: CancellationException) { throw e }
            catch(_: Exception) { related.failed = true }
            finally { related.initial = false }
        }
        if(!guide && related.index == 0) PrefetchCards(home,related.shelf.items,0,0,ACROSS)
    }
    Box(Modifier.fillMaxSize().background(Base)) {
        Box(Modifier.fillMaxSize()) {
            if(film.youtube) {
                val shorts = remember(film.key) {
                    val current = when(home.area) {
                        Area.SEARCH -> home.search.results
                        Area.WITHIN -> home.within.results
                        else -> home.grid()
                    }
                    if(film.short) (current + home.online + film).filter { it.short }.distinctBy { it.id } else emptyList()
                }
                val nextPoster = if (film.short && library.flag("shortAhead") && !guide)
                    shorts.getOrNull(shorts.indexOfFirst { it.key == film.key } + 1) else null
                LaunchedEffect(nextPoster?.key) {
                    if(nextPoster != null) {
                        kotlinx.coroutines.delay(430)
                        prefetchPoster(nextPoster)
                    }
                }
                TubePlayer(film,library,close,{show(true)},guide,openChannel=openChannel,
                    onPlaying={ related.started = true }) { delta ->
                    val index = shorts.indexOfFirst { it.key == film.key }
                    val next = shorts.getOrNull(index + delta)
                    if (next != null) {
                        val search = when(home.area) {
                            Area.SEARCH -> home.search
                            Area.WITHIN -> home.within
                            else -> null
                        }
                        if (search == null) {
                            val grid = home.grid()
                            home.select(grid, grid.indexOfFirst { it.key == next.key })
                        } else {
                            val at = search.results.indexOfFirst { it.key == next.key }
                            if (at >= 0) search.index = at
                        }
                        play(next)
                    }
                    next != null
                }
            }
            else NativePlayer(film,library,close, recommendationsVisible=guide,openChannel=openChannel) { show(true) }
        }
        if(guide) Guide(home,film,related,{ show(false) },play)
    }
}

private const val ACROSS = 4

internal fun moveInSuggestions(index: Int, key: Remote, size: Int): Int? = when {
    key == Remote.BACK || key == Remote.UP && index < ACROSS -> null
    size == 0 -> 0
    key == Remote.RIGHT -> (index+1).coerceAtMost(size-1)
    key == Remote.LEFT -> (index-1).coerceAtLeast(0)
    else -> nextIndex(index,key,size,ACROSS)
}

internal fun forPlayback(current: Film, suggestions: List<Film>): List<Film> =
    suggestions.filter { it.kind == Kind.VIDEO && !it.short && it.key != current.key }
        .distinctBy { it.key }

private class RelatedState {
    var shelf by mutableStateOf(RelatedShelf())
    var index by mutableIntStateOf(0)
    var started by mutableStateOf(false)
    var initial by mutableStateOf(true)
    var failed by mutableStateOf(false)

    suspend fun load(h: HomeState, playing: Film, tv: TvAccount) {
        val before = shelf
        val page = withTimeoutOrNull(12000) {
            withContext(Dispatchers.Default) {
                watchSuggestions(playing,before.cursor,::publicNext,if(h.connected) tv::watchNext else null)
            }
        } ?: throw IOException()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        shelf = before.append(page,h::muted)
        if(!h.connected) report("More videos related=${page.items.size} shown=${shelf.items.size}")
    }
}

@Composable
private fun Guide(h: HomeState, playing: Film, state: RelatedState, back: () -> Unit, play: (Film) -> Unit) {
    val tv = LocalTvAccount.current
    val shelf = state.shelf
    val items = shelf.items
    val index = state.index
    val failed = state.failed
    var retry by remember { mutableIntStateOf(0) }
    val motion = h.lib.flag("motion")
    val reveal = remember { Animatable(if(motion) 0f else 1f) }
    LaunchedEffect(Unit) { if(motion) reveal.animateTo(1f,tween(185)) }
    LaunchedEffect(shelf,retry,state.initial) {
        if(!playing.youtube || state.initial || !shelf.hasMore || state.failed && retry == 0) return@LaunchedEffect
        snapshotFlow { state.index + 2 * ACROSS >= items.size }.first { it }
        state.failed = false
        try {
            state.load(h,playing,tv)
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { state.failed = true }
    }
    UpperKeys { key ->
        when(key) {
            Remote.OK -> if (items.isEmpty() && failed) retry++ else items.getOrNull(state.index)?.let { play(h.detailed(it)) }
            Remote.RIGHT,Remote.LEFT,Remote.DOWN,Remote.UP,Remote.BACK -> {
                val next = moveInSuggestions(state.index,key,items.size)
                if (next == null) back()
                else if (failed && next == state.index && key == Remote.DOWN) retry++
                else state.index = next
            }
            else -> Unit
        }
    }
    val first = index / ACROSS * ACROSS
    PrefetchCards(h,items,first,ACROSS,ACROSS)
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value }
        .background(Brush.verticalGradient(0f to Color.Transparent,.30f to Color.Transparent,
            .56f to Base.copy(.84f),.86f to Base.copy(.98f),1f to Base)),contentAlignment=Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().height(257.dp).graphicsLayer {
            translationY = (1f - reveal.value) * 55.dp.toPx()
        }.padding(horizontal=34.dp)) {
            Row(Modifier.fillMaxWidth().height(46.dp),verticalAlignment=Alignment.CenterVertically) {
                Label("Ещё видео",22,bold=true,modifier=Modifier.weight(1f))
                if(failed && items.isNotEmpty() && first + ACROSS >= items.size)
                    Label("↓ Повторить загрузку",14,Muted,modifier=Modifier.padding(end=18.dp))
                if(items.size>ACROSS) Label("${index+1}  /  ${items.size}",14,Muted)
            }
            if(items.isEmpty()) Label(when {
                failed -> "Не удалось загрузить рекомендации. Нажмите ОК, чтобы повторить"
                playing.youtube && shelf.hasMore -> "Загружаем рекомендации…"
                else -> "Других видео пока нет"
            },16,Muted)
            else Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(14.dp)) {
                repeat(ACROSS) { i ->
                    val f = items.getOrNull(first+i)
                    if(f == null) Spacer(Modifier.weight(1f))
                    else key(f.key) {
                        RichCard(CardDetails(h,f),index==first+i,h.lib,Modifier.weight(1f),overlay=true)
                    }
                }
            }
        }
    }
}
